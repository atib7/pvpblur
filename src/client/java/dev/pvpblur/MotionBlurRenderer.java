package dev.pvpblur;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;

import static org.lwjgl.opengl.GL33C.*;

/**
 * Camera-turn blur + soft frame blending.
 *   - always-on mode (default): every frame is blended with the previous one, so moving players and swings leave a
 *     soft trail even when the camera is still. Costs 1 screen copy + 1 draw + 1 history copy per frame.
 *   - always-on off: does NOTHING (no GL calls) unless the camera is really turning.
 *   - adaptive quality: if the effect makes the game slow it steps down (no always-on, no history, fewer taps).
 */
public final class MotionBlurRenderer {
    public static final MotionBlurRenderer INSTANCE = new MotionBlurRenderer();

    // ---- look ----
    private static final float MAX_SHUTTER = 1f / 30f;  // intensity 100% = 1/30 s virtual shutter (long trails)
    private static final float BRIDGE = 0.85f;          // low-FPS bridging (see MotionState)
    private static final float HIST_TAU = 0.03f;        // s, frame-blend memory (FPS independent)
    private static final float ALWAYS_GATE = 0.6f;      // how much frame blending stays on when the camera is still
    private static final float MIN_BLUR_PX = 1.5f;      // directional trail shorter than this is skipped

    // quality levels: 0 = best (always-on + history) ... 3 = cheapest
    private static final int[] TAPS = {16, 12, 8, 5};
    private static final float[] MAXLEN = {0.16f, 0.14f, 0.12f, 0.10f};
    private static final float[] IDENTITY = {1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f};

    private static final boolean ANDROID = System.getenv("ANDROID_ROOT") != null || System.getenv("POJAV_RENDERER") != null;

    private static final String[] HEADERS = {
        "#version 330 core\n",
        "#version 300 es\nprecision highp float;\nprecision highp int;\nprecision highp sampler2D;\n",
        "#version 150\n"
    };

    /** FOV (degrees) the game really used for the last world render; set by GameRendererMixin. 0 = unknown. */
    public static volatile float renderedFov = 0f;

    private final MotionState motion = new MotionState();
    private final float[] mat = new float[9];
    private final int[] vp = new int[4];

    private int program, vao, sceneTex, histTex, texW, texH;
    private boolean initTried, failed, historyValid;
    private int uSwap, uTan, uRes, uExposure, uFrameRot, uHistWeight, uTaps, uMaxLen, uClarity, uFrame, uPrefilter;

    // adaptive quality
    private float idleDt = 0.016f, blurDt = 0.016f, dtEma = 0.016f, qTimer;
    private int level;
    private long frameCounter;
    private String tier = "not initialised";
    private boolean rotFallback;
    private float sinceStep = 999f, upWait = 5f;   // quality hysteresis / back-off
    private int errorCount, skipFrames, flipVotes;

    // ---- red/blue handling (auto-calibrated) ----
    private boolean swapGuess = ANDROID;
    private boolean calibrated;
    private int calibTries;
    private final java.nio.ByteBuffer px = java.nio.ByteBuffer.allocateDirect(4);

    private MotionBlurRenderer() {}

    private static String fixMode() {
        String m = BlurConfig.colorFix == null ? "auto" : BlurConfig.colorFix.toLowerCase();
        if (m.equals("on") || m.equals("true")) return "on";
        if (m.equals("off") || m.equals("false")) return "off";
        return "auto";
    }

    private boolean colorSwap() {
        String m = fixMode();
        if (m.equals("on")) return true;
        if (m.equals("off")) return false;
        return swapGuess;
    }

    /** red minus blue of one pixel of the currently bound read framebuffer */
    private int readRB(int x, int y) {
        px.clear();
        glReadPixels(x, y, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, px);
        return (px.get(0) & 0xFF) - (px.get(2) & 0xFF);
    }

    public String debug() {
        return String.format("PvP Blur: shader=%s | quality level %d/3 | always-on %s | fps ~%.0f | target %dx%d | colorSwap=%s%s | rotation=%s | failed=%s",
            tier, level, (BlurConfig.alwaysOn && level == 0) ? "ACTIVE" : "off", 1f / Math.max(dtEma, 1e-4f), texW, texH,
            colorSwap(), fixMode().equals("auto") ? (calibrated ? " (auto, checked)" : " (auto, checking)") : " (forced)",
            rotFallback ? "player (fallback)" : "camera", failed);
    }

    // Camera rotation. If a Minecraft version names these differently we fall back to the player's rotation.
    private float yaw(Minecraft mc, Camera cam) {
        if (!rotFallback) {
            try { return cam.yRot(); } catch (LinkageError e) { useFallback(e); }
        }
        return mc.player != null ? mc.player.getYRot() : 0f;
    }

    private float pitch(Minecraft mc, Camera cam) {
        if (!rotFallback) {
            try { return cam.xRot(); } catch (LinkageError e) { useFallback(e); }
        }
        return mc.player != null ? mc.player.getXRot() : 0f;
    }

    private void useFallback(LinkageError e) {
        rotFallback = true;
        PvpBlurClient.LOG.warn("PvP Blur: camera rotation accessor not found on this version, using player rotation ({})", e.toString());
    }

    private void adapt(boolean blurred) {
        float dt = Math.min(motion.dt, 0.05f);   // one hitch (chunk load, GC) must not count as "slow"
        dtEma += (dt - dtEma) * 0.05f;
        if (blurred) blurDt += (dt - blurDt) * 0.08f; else idleDt += (dt - idleDt) * 0.08f;

        int min = BlurConfig.performance ? 2 : 0;
        if (!BlurConfig.autoPerf) { level = min; return; }
        if (level < min) level = min;
        sinceStep += dt;

        boolean slow, cheap;
        if (BlurConfig.alwaysOn) {
            // the pass can run every frame, so there is no "idle" baseline: judge by absolute frame time
            slow = dtEma > 0.021f;      // below ~48 FPS: too heavy here, step down
            cheap = dtEma < 0.0178f;    // above ~56 FPS: healthy (a 60 FPS cap can now recover)
        } else {
            slow = blurDt > idleDt * 1.10f + 0.0006f;
            cheap = blurDt < idleDt * 1.03f + 0.0002f;
        }
        if (slow) {
            qTimer = Math.max(qTimer, 0f) + dt;
            if (qTimer > 1.0f && level < 3) {
                level++; qTimer = 0f; blurDt = idleDt;
                if (sinceStep < 30f) upWait = Math.min(upWait * 2f, 60f);   // stepped up and straight back down: wait longer next time
                sinceStep = 0f;
            }
        } else if (cheap) {
            qTimer = Math.min(qTimer, 0f) - dt;
            if (qTimer < -upWait && level > min) { level--; qTimer = 0f; sinceStep = 0f; }
        } else {
            qTimer = 0f;
        }
    }

    public void render(Minecraft mc, Camera camera) {
        if (failed) return;
        if (skipFrames > 0) { skipFrames--; return; }
        try {
            renderInternal(mc, camera);
        } catch (RuntimeException | LinkageError t) {   // never take the game down
            historyValid = false;
            if (++errorCount >= 3) {      // a one-off GL hiccup pauses the effect briefly; repeated errors switch it off
                failed = true;
                tier = "disabled after error";
                PvpBlurClient.LOG.error("PvP Blur disabled after repeated errors", t);
            } else {
                skipFrames = 120;
                PvpBlurClient.LOG.warn("PvP Blur error {}/3, pausing briefly", errorCount, t);
            }
        }
    }

    /** Frees GL objects. Call from a client-stopping hook if you have one. */
    public void close() {
        if (program != 0) { glDeleteProgram(program); program = 0; }
        if (sceneTex != 0) { glDeleteTextures(sceneTex); sceneTex = 0; }
        if (histTex != 0) { glDeleteTextures(histTex); histTex = 0; }
        if (vao != 0) { glDeleteVertexArrays(vao); vao = 0; }
        initTried = false;
        texW = texH = 0;
        historyValid = false;
    }

    private void renderInternal(Minecraft mc, Camera camera) {
        if (!BlurConfig.enabled || BlurConfig.intensity <= 0 || mc.level == null) {
            motion.reset();
            historyValid = false;
            return;
        }

        float i01 = BlurConfig.intensity / 100f;
        float minSpeed = BlurConfig.threshold / 100f * 2.0f;           // rad/s
        float decayTau = 0.02f + 0.16f * (BlurConfig.fade / 100f);     // 20..180 ms
        boolean moving = motion.update(yaw(mc, camera), pitch(mc, camera), i01 * MAX_SHUTTER, BRIDGE * i01, minSpeed, decayTau);
        adapt(moving);

        RenderTarget fb = mc.getMainRenderTarget();
        final int w = fb.width, h = fb.height;     // real target size => resolution scaling just works
        if (w <= 0 || h <= 0) return;

        // the rendered FOV already includes sprint / speed / bow / underwater changes; fall back to the FOV setting
        float fovDeg = renderedFov > 1f ? renderedFov : mc.options.fov().get();
        float tanHalf = (float) Math.tan(Math.toRadians(fovDeg) * 0.5);
        float focalPx = (h * 0.5f) / tanHalf;

        final int lvl = level;
        final boolean temporal = lvl == 0;                                   // history only at the best level
        final boolean always = BlurConfig.alwaysOn && temporal;
        final boolean doBlur = moving && motion.mag * focalPx >= MIN_BLUR_PX; // directional trail this frame?
        if (!doBlur && !always) {                  // nothing to do: no GL work at all
            historyValid = false;
            return;
        }
        final boolean prefilter = doBlur && lvl <= 1;

        // ---- save only what we touch ----
        final int pProgram = glGetInteger(GL_CURRENT_PROGRAM);
        final int pVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        final int pActive = glGetInteger(GL_ACTIVE_TEXTURE);
        final int pDraw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        final int pRead = glGetInteger(GL_READ_FRAMEBUFFER_BINDING);
        glGetIntegerv(GL_VIEWPORT, vp);
        final boolean eDepth = glIsEnabled(GL_DEPTH_TEST), eBlend = glIsEnabled(GL_BLEND),
                      eCull = glIsEnabled(GL_CULL_FACE), eScissor = glIsEnabled(GL_SCISSOR_TEST);
        int pTex1 = 0, pSmp1 = 0;
        if (temporal) {
            glActiveTexture(GL_TEXTURE1);
            pTex1 = glGetInteger(GL_TEXTURE_BINDING_2D);
            pSmp1 = glGetInteger(GL_SAMPLER_BINDING);
        }
        glActiveTexture(GL_TEXTURE0);
        final int pTex0 = glGetInteger(GL_TEXTURE_BINDING_2D);
        final int pSmp0 = glGetInteger(GL_SAMPLER_BINDING);

        try {
            if (!initGl()) return;
            ensureTextures(w, h);

            if (pRead != pDraw) glBindFramebuffer(GL_READ_FRAMEBUFFER, pDraw);   // copy from what we draw into
            glViewport(0, 0, w, h);
            if (eDepth) glDisable(GL_DEPTH_TEST);
            if (eBlend) glDisable(GL_BLEND);
            if (eCull) glDisable(GL_CULL_FACE);
            if (eScissor) glDisable(GL_SCISSOR_TEST);

            // 1. snapshot the finished 3D frame
            glBindSampler(0, 0);
            glBindTexture(GL_TEXTURE_2D, sceneTex);
            glCopyTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 0, 0, w, h);
            if (prefilter) glGenerateMipmap(GL_TEXTURE_2D);                       // pre-blurred levels for smooth taps

            if (temporal) {
                glActiveTexture(GL_TEXTURE1);
                glBindSampler(1, 0);
                glBindTexture(GL_TEXTURE_2D, histTex);
                glActiveTexture(GL_TEXTURE0);
            }

            // (auto colour calibration: look at one untouched pixel first)
            final boolean calibrating = fixMode().equals("auto") && !calibrated;
            int sx = 0, sy = 0, aD = 0;
            if (calibrating) {
                int k = calibTries % 5;
                sx = k == 1 ? w / 4 : k == 2 ? (3 * w) / 4 : w / 2;
                sy = k == 3 ? h / 4 : k == 4 ? (3 * h) / 4 : h / 2;
                aD = readRB(sx, sy);
            }

            // 2. blur / blend it back into the main target
            glUseProgram(program);
            glUniform2f(uTan, tanHalf * w / (float) h, tanHalf);
            glUniform2f(uRes, w, h);
            if (doBlur) motion.exposure.get(mat);
            glUniformMatrix3fv(uExposure, false, doBlur ? mat : IDENTITY);
            glUniform1i(uTaps, TAPS[lvl]);
            glUniform1i(uSwap, colorSwap() ? 1 : 0);
            glUniform1f(uMaxLen, MAXLEN[lvl]);
            glUniform1f(uClarity, BlurConfig.clarity / 100f);
            glUniform1f(uFrame, (float) ((frameCounter++ * 0.6180339887) % 1.0));   // per-frame dither offset
            glUniform1f(uPrefilter, prefilter ? 0.5f : 0f);
            float histW = 0f;
            if (temporal && historyValid) {
                motion.frameRot.get(mat);
                glUniformMatrix3fv(uFrameRot, false, mat);
                float gate = doBlur ? (always ? Math.max(motion.strength, ALWAYS_GATE) : motion.strength) : ALWAYS_GATE;
                float a = (1f - (float) Math.exp(-motion.dt / HIST_TAU)) * gate * (0.35f + 0.65f * i01);
                histW = Math.min(0.5f, a);
            }
            glUniform1f(uHistWeight, histW);
            glBindVertexArray(vao);
            glDrawArrays(GL_TRIANGLES, 0, 3);

            if (calibrating) {
                calibTries++;
                if (Math.abs(aD) < 60) {                        // grey-ish pixel: tells us nothing, try another spot
                    if (calibTries > 120) {                      // give up quickly: each try costs a blocking readback
                        calibrated = true;
                        PvpBlurClient.LOG.info("PvP Blur colour fix: no clear pixel found, keeping swap = {}", swapGuess);
                    }
                } else {
                    int bD = readRB(sx, sy);
                    if (Math.abs(bD) > 30 && (long) bD * aD < 0) {   // red/blue came out swapped
                        if (++flipVotes >= 2) {                      // two sightings: one strong colour edge must not flip it
                            swapGuess = !swapGuess;
                            glUniform1i(uSwap, swapGuess ? 1 : 0);
                            glDrawArrays(GL_TRIANGLES, 0, 3);        // redraw from the same snapshot
                            calibrated = true;
                            PvpBlurClient.LOG.info("PvP Blur colour fix auto-detected: swap = {}", swapGuess);
                        }
                    } else if (Math.abs(bD) > 30) {                  // same sign: colours are right
                        flipVotes = 0;
                        calibrated = true;
                        PvpBlurClient.LOG.info("PvP Blur colour fix auto-detected: swap = {}", swapGuess);
                    }                                                // else: retry next frame
                }
            }

            // 3. keep the result as next frame's history
            if (temporal) {
                glActiveTexture(GL_TEXTURE1);
                glCopyTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, 0, 0, w, h);
            }
            historyValid = temporal;
        } finally {
            if (eDepth) glEnable(GL_DEPTH_TEST);
            if (eBlend) glEnable(GL_BLEND);
            if (eCull) glEnable(GL_CULL_FACE);
            if (eScissor) glEnable(GL_SCISSOR_TEST);
            glViewport(vp[0], vp[1], vp[2], vp[3]);
            glBindVertexArray(pVao);
            glUseProgram(pProgram);
            if (temporal) {
                glActiveTexture(GL_TEXTURE1);
                glBindTexture(GL_TEXTURE_2D, pTex1);
                glBindSampler(1, pSmp1);
            }
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, pTex0);
            glBindSampler(0, pSmp0);
            glActiveTexture(pActive);
            if (pRead != pDraw) glBindFramebuffer(GL_READ_FRAMEBUFFER, pRead);
        }
    }

    private boolean initGl() {
        if (program != 0) return true;
        if (initTried) return false;
        initTried = true;

        for (String header : HEADERS) {
            int p = build(header + Shaders.VERT, header + Shaders.FRAG);
            if (p != 0) {
                program = p;
                tier = header.substring(0, header.indexOf('\n'));
                PvpBlurClient.LOG.info("PvP Blur shader OK: {}", tier);
                break;
            }
        }
        if (program == 0) {
            failed = true;
            tier = "none (compile failed)";
            PvpBlurClient.LOG.error("PvP Blur: shader did not compile on this GL driver, effect disabled.");
            return false;
        }

        glUseProgram(program);
        glUniform1i(glGetUniformLocation(program, "uScene"), 0);
        glUniform1i(glGetUniformLocation(program, "uHistory"), 1);
        uTan = glGetUniformLocation(program, "uTan");
        uRes = glGetUniformLocation(program, "uRes");
        uExposure = glGetUniformLocation(program, "uExposure");
        uFrameRot = glGetUniformLocation(program, "uFrameRot");
        uHistWeight = glGetUniformLocation(program, "uHistWeight");
        uTaps = glGetUniformLocation(program, "uTaps");
        uSwap = glGetUniformLocation(program, "uSwap");
        uMaxLen = glGetUniformLocation(program, "uMaxLen");
        uClarity = glGetUniformLocation(program, "uClarity");
        uFrame = glGetUniformLocation(program, "uFrame");
        uPrefilter = glGetUniformLocation(program, "uPrefilter");

        vao = glGenVertexArrays();
        sceneTex = glGenTextures();
        histTex = glGenTextures();
        return true;
    }

    private void ensureTextures(int w, int h) {
        if (w == texW && h == texH) return;
        glActiveTexture(GL_TEXTURE0);
        glBindSampler(0, 0);
        for (int i = 0; i < 2; i++) {
            boolean scene = i == 0;
            glBindTexture(GL_TEXTURE_2D, scene ? sceneTex : histTex);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L);
            // the scene texture carries a mip chain (for smooth taps); allocate it once so the texture is always complete
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, scene ? GL_LINEAR_MIPMAP_NEAREST : GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_MIRRORED_REPEAT);   // no streaked edges on big flicks
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_MIRRORED_REPEAT);
            if (scene) glGenerateMipmap(GL_TEXTURE_2D);
        }
        texW = w;
        texH = h;
        historyValid = false;
    }

    private static int build(String vs, String fs) {
        int v = compile(GL_VERTEX_SHADER, vs);
        if (v == 0) return 0;
        int f = compile(GL_FRAGMENT_SHADER, fs);
        if (f == 0) { glDeleteShader(v); return 0; }
        int p = glCreateProgram();
        glAttachShader(p, v);
        glAttachShader(p, f);
        glLinkProgram(p);
        glDeleteShader(v);
        glDeleteShader(f);
        if (glGetProgrami(p, GL_LINK_STATUS) == GL_FALSE) {
            PvpBlurClient.LOG.debug("PvP Blur link failed: {}", glGetProgramInfoLog(p));
            glDeleteProgram(p);
            return 0;
        }
        return p;
    }

    private static int compile(int type, String src) {
        int s = glCreateShader(type);
        glShaderSource(s, src);
        glCompileShader(s);
        if (glGetShaderi(s, GL_COMPILE_STATUS) == GL_FALSE) {
            PvpBlurClient.LOG.debug("PvP Blur compile failed: {}", glGetShaderInfoLog(s));
            glDeleteShader(s);
            return 0;
        }
        return s;
    }
}
