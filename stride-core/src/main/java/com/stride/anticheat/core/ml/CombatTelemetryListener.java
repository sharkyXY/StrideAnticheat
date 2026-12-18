package com.stride.anticheat.core.ml;

import com.stride.anticheat.core.player.StridePlayer;

/**
 * Non-blocking telemetry sink invoked by CombatProcessor for ML recording and inference.
 */
public interface CombatTelemetryListener {
    void onRotationTick(
            StridePlayer player,
            float deltaYaw,
            float deltaPitch,
            double estimatedGcd,
            int aimLockTicks,
            long nowMillis
    );

    void onAttack(
            StridePlayer player,
            double targetDist,
            double fovDeg,
            boolean rayHit,
            boolean zeroTickEntry,
            long clickIntervalMs,
            int aimLockTicks,
            double estimatedGcd,
            long nowMillis
    );

    default void onDeterministicCombatFlag(StridePlayer player, long nowMillis) {
    }
}
