package com.stride.anticheat.core.ml;

/**
 * Compact per-hit / tick telemetry sample used both for dataset recording and ONNX inference windows.
 */
public record CombatSample(
        long timestampMs,
        float deltaYaw,
        float deltaPitch,
        float yawAccel,
        float pitchAccel,
        float jerk,
        float fovDeg,
        float targetDist,
        float aimLockNorm,
        float zeroTickSnap,
        float clickIntervalMs,
        boolean rayHit,
        double estimatedGcd
) {
}
