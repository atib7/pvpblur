package dev.pvpblur;

import org.joml.Matrix3f;

/**
 * Tracks camera rotation between frames and produces the two rotation matrices the shader needs.
 *   exposure : current view direction -> view direction at the other end of the virtual shutter
 *   frameRot : current view direction -> view direction in the previous frame
 */
final class MotionState {
    float dt = 0.016f;      // seconds since last frame (clamped)
    float mag;              // blur length in tan-units (multiply by focal length in px to get pixels)
    float strength;         // 0..1, fades out after the camera stops
    final Matrix3f exposure = new Matrix3f();
    final Matrix3f frameRot = new Matrix3f();

    private final Matrix3f cur = new Matrix3f(), prev = new Matrix3f(), ex = new Matrix3f();
    private boolean have;
    private long lastNs;
    private float pYaw, pPitch;
    private float velYaw, velPitch;   // smoothed angular velocity, rad/s

    void reset() {
        have = false;
        strength = 0f;
        mag = 0f;
        velYaw = velPitch = 0f;
        exposure.identity();
        frameRot.identity();
    }

    /** @return true while there is a blur trail to draw */
    boolean update(float yaw, float pitch, float shutter, float bridge, float minSpeed, float decayTau) {
        long now = System.nanoTime();
        if (!have) {
            have = true;
            lastNs = now;
            pYaw = yaw;
            pPitch = pitch;
            basis(yaw, pitch, cur);
            exposure.identity();
            frameRot.identity();
            mag = 0f;
            strength = 0f;
            return false;
        }
        dt = Math.max(1e-4f, Math.min(0.1f, (now - lastNs) * 1e-9f));
        lastNs = now;

        float dYaw = (float) Math.toRadians(wrap(yaw - pYaw));
        float dPitch = (float) Math.toRadians(pitch - pPitch);
        pYaw = yaw;
        pPitch = pitch;

        prev.set(cur);
        basis(yaw, pitch, cur);
        frameRot.set(prev).transpose().mul(cur);

        float vy = dYaw / dt, vp = dPitch / dt;
        float cosP = (float) Math.cos(Math.toRadians(pitch));
        float speed = (float) Math.hypot(vy * cosP, vp);   // on-screen angular speed

        if (speed >= minSpeed) {
            float a = 1f - (float) Math.exp(-dt / 0.012f);   // light smoothing against mouse jitter
            velYaw += (vy - velYaw) * a;
            velPitch += (vp - velPitch) * a;
            strength = 1f;
        } else {
            float k = (float) Math.exp(-dt / Math.max(decayTau, 1e-3f));
            velYaw *= k;
            velPitch *= k;
            strength *= k;
        }

        // trail length in time: the shutter, or most of one frame step when FPS is low
        float t = Math.max(shutter, bridge * dt);
        mag = (float) Math.hypot(velYaw * cosP, velPitch) * t;

        float yawEx = yaw - (float) Math.toDegrees(velYaw * t);
        float pitchEx = Math.max(-90f, Math.min(90f, pitch - (float) Math.toDegrees(velPitch * t)));
        basis(yawEx, pitchEx, ex);
        exposure.set(ex).transpose().mul(cur);

        return strength > 0.03f && mag > 0f;
    }

    private static float wrap(float d) {
        d = ((d + 180f) % 360f + 360f) % 360f - 180f;
        return d;
    }

    /** camera -> world rotation (columns: right, up, back) for Minecraft yaw/pitch in degrees */
    private static void basis(float yawDeg, float pitchDeg, Matrix3f out) {
        double y = Math.toRadians(yawDeg), p = Math.toRadians(pitchDeg);
        float cy = (float) Math.cos(y), sy = (float) Math.sin(y);
        float cp = (float) Math.cos(p), sp = (float) Math.sin(p);
        float fx = -sy * cp, fy = -sp, fz = cy * cp;     // forward
        float rx = -cy, ry = 0f, rz = -sy;               // right
        float bx = -fx, by = -fy, bz = -fz;              // back
        float ux = by * rz - bz * ry;                    // up = back x right
        float uy = bz * rx - bx * rz;
        float uz = bx * ry - by * rx;
        out.set(rx, ry, rz, ux, uy, uz, bx, by, bz);
    }
}
