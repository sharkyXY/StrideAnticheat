package com.stride.anticheat.core.ml;

import com.stride.anticheat.core.player.ModuleState;

/**
 * Per-player ML sliding ring buffer and consecutive-window tracking state.
 * Purged immediately whenever ModuleId.ML is disabled.
 */
public final class MlState implements ModuleState {
    public static final int RING_CAPACITY = 32;

    public final CombatSample[] hitRing = new CombatSample[RING_CAPACITY];
    public int hitWriteIdx;
    public int hitCount;

    public float lastDeltaYaw;
    public float lastDeltaPitch;
    public float lastYawAccel;
    public float lastPitchAccel;
    public boolean hasMotionSample;

    public int hitsSinceLastInference;
    public volatile int consecutiveHighWindows;
    public volatile double lastCheatProbability;
    public volatile long lastInferenceMillis;
    public volatile long lastDeterministicCombatFlagMillis;

    public synchronized void updateRotationKinematics(float dy, float dp) {
        if (!hasMotionSample) {
            lastDeltaYaw = dy;
            lastDeltaPitch = dp;
            hasMotionSample = true;
            return;
        }
        float yawAccel = dy - lastDeltaYaw;
        float pitchAccel = dp - lastDeltaPitch;
        lastDeltaYaw = dy;
        lastDeltaPitch = dp;
        lastYawAccel = yawAccel;
        lastPitchAccel = pitchAccel;
    }

    public synchronized CombatSample recordAttack(
            long timestampMs,
            double targetDist,
            double fovDeg,
            boolean rayHit,
            boolean zeroTickEntry,
            long clickIntervalMs,
            int aimLockTicks,
            double estimatedGcd
    ) {
        float dy = lastDeltaYaw;
        float dp = lastDeltaPitch;
        float yawAccel = lastYawAccel;
        float pitchAccel = lastPitchAccel;
        float jerk = (float) Math.hypot(yawAccel, pitchAccel);
        float lockNorm = Math.min(1.0f, aimLockTicks / 15.0f);

        CombatSample sample = new CombatSample(
                timestampMs,
                dy,
                dp,
                yawAccel,
                pitchAccel,
                jerk,
                (float) fovDeg,
                (float) targetDist,
                lockNorm,
                zeroTickEntry ? 1.0f : 0.0f,
                clickIntervalMs > 0L ? (float) clickIntervalMs : 120.0f,
                rayHit,
                estimatedGcd
        );
        hitRing[hitWriteIdx] = sample;
        hitWriteIdx = (hitWriteIdx + 1) % RING_CAPACITY;
        if (hitCount < RING_CAPACITY) {
            hitCount++;
        }
        hitsSinceLastInference++;
        return sample;
    }

    /**
     * Copies up to {@code maxCount} most recent samples in chronological order (oldest -> newest).
     */
    public synchronized int copyWindowChronological(CombatSample[] dst, int maxCount) {
        int n = Math.min(hitCount, Math.min(maxCount, dst.length));
        int start = (hitWriteIdx - n + RING_CAPACITY) % RING_CAPACITY;
        for (int i = 0; i < n; i++) {
            dst[i] = hitRing[(start + i) % RING_CAPACITY];
        }
        return n;
    }
}
