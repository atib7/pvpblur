package dev.pvpblur;

/** GLSL kept as strings so there is no resource-loading step. Version header is prepended at compile time. */
final class Shaders {
    static final String VERT = """
        out vec2 vUv;
        void main() {
            vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
            vUv = p;
            gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
        }
        """;

    static final String FRAG = """
        in vec2 vUv;
        out vec4 fragColor;

        uniform sampler2D uScene;
        uniform sampler2D uHistory;
        uniform mat3  uExposure;   // current view dir -> view dir at the other end of the exposure
        uniform mat3  uFrameRot;   // current view dir -> view dir in the previous frame
        uniform vec2  uTan;        // (tanHalfFov * aspect, tanHalfFov)
        uniform vec2  uRes;
        uniform int   uTaps;
        uniform int   uSwap;
        uniform float uMaxLen;
        uniform float uClarity;
        uniform float uFrame;
        uniform float uHistWeight; // 0 = no frame blending this frame
        uniform float uPrefilter;  // 0 = off, 0.5 = each tap reads a pre-blurred mip level (smoother, no grain)

        vec3 swz(vec3 c) { return uSwap != 0 ? c.bgr : c; }

        vec2 reproject(vec2 uv, mat3 R) {
            vec3 p = R * vec3((uv * 2.0 - 1.0) * uTan, -1.0);
            if (p.z > -1e-4) return vec2(-10.0);
            return (p.xy / -p.z) / uTan * 0.5 + 0.5;
        }

        void main() {
            vec2 uv = vUv;
            vec2 tgt = reproject(uv, uExposure);
            vec2 off = tgt.x < -5.0 ? vec2(0.0) : tgt - uv;   // target behind the camera: no blur (was a random direction)
            float len = length(off);
            if (len > uMaxLen) off *= uMaxLen / len;
            if (len < 1e-6) off = vec2(0.0);

            float r = length((uv - 0.5) * vec2(uTan.x / uTan.y, 1.0));
            float clar = mix(1.0, smoothstep(0.0, 0.4, r), uClarity);   // 1 = full effect, 0 = protected centre
            off *= clar;

            vec3 col;
            vec3 mn = vec3(1e3), mx = vec3(-1e3);
            float lenPx = length(off * uRes);

            if (lenPx < 0.75) {
                // nothing to smear here (camera still, or a pixel near the protected centre): one fetch
                col = swz(textureLod(uScene, uv, 0.0).rgb);
                mn = col;
                mx = col;
            } else {
                // ~1 tap per 5 px, capped by the quality level
                float n = clamp(ceil(lenPx / 5.0), 2.0, float(uTaps));
                // each tap reads a slightly pre-blurred mip level, so the trail is smooth instead of grainy
                float lod = clamp(uPrefilter * log2(max(lenPx / n, 1.0)), 0.0, 2.5);
                // dither that changes every frame: whatever noise is left averages out over time
                float jitter = fract(fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715)))) + uFrame);

                vec3 acc = vec3(0.0);
                float wsum = 0.0;
                for (int i = 0; i < 16; i++) {
                    if (float(i) >= n) break;
                    float t = (float(i) + jitter) / n - 0.15;   // trail behind the motion, leading edge stays crisp
                    vec3 c = swz(textureLod(uScene, uv + off * t, lod).rgb);
                    float w = exp(-2.5 * t * t);
                    acc += c * w;
                    wsum += w;
                    mn = min(mn, c);
                    mx = max(mx, c);
                }
                col = acc / wsum;
            }

            // frame blending: the previous result, reprojected by the camera turn. Things that moved on their
            // own (players, swings) leave a soft trail. The soft clamp keeps ghosts from turning into wrong colours.
            if (uHistWeight > 0.0) {
                vec2 h = reproject(uv, uFrameRot);
                if (h.x >= 0.0 && h.y >= 0.0 && h.x <= 1.0 && h.y <= 1.0) {
                    vec3 hist = swz(textureLod(uHistory, h, 0.0).rgb);
                    hist = clamp(hist, mn - 0.22, mx + 0.22);
                    col = mix(col, hist, uHistWeight * clar);   // clarity also keeps the centre free of ghosting
                }
            }
            fragColor = vec4(col, 1.0);
        }
        """;

    private Shaders() {}
}
