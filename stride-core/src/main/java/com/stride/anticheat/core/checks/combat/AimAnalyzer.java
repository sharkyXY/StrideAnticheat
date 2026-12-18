package com.stride.anticheat.core.checks.combat;

import com.stride.anticheat.core.combat.CombatState;

/**
 * Rotation analysis helpers: GCD mouse sensitivity divisor verification, snap/smoothness heuristics.
 */
public final class AimAnalyzer {
    private static final double EXPANDED_GCD_SCALE = 100_000.0;

    private AimAnalyzer() {
    }

    /**
     * Evaluates recent pitch deltas in {@link CombatState} for GCD consistency.
     * In vanilla Minecraft, mouse movement quantizes pitch deltas to integer multiples of {@code (sens * 0.6 + 0.2)^3 * 1.2}.
     *
     * @return estimated GCD in degrees, or -1.0 if insufficient non-zero pitch samples exist.
     */
    public static double estimatePitchGcd(CombatState state, int window) {
        int count = Math.min(window, state.rotCount);
        if (count < 10) {
            return -1.0;
        }

        long runningGcd = 0L;
        int validSamples = 0;
        for (int i = 0; i < count; i++) {
            int idx = (state.rotIndex - 1 - i + CombatState.ROT_HISTORY) % CombatState.ROT_HISTORY;
            double dp = Math.abs(state.deltaPitches[idx]);
            if (dp < 0.05 || dp > 25.0) {
                continue;
            }
            long scaled = Math.round(dp * EXPANDED_GCD_SCALE);
            if (scaled <= 0L) {
                continue;
            }
            runningGcd = (runningGcd == 0L) ? scaled : gcdLong(runningGcd, scaled);
            validSamples++;
        }
        if (validSamples < 8) {
            return -1.0;
        }
        return runningGcd >= 150L ? (runningGcd / EXPANDED_GCD_SCALE) : -1.0;
    }

    /**
     * Checks whether recent yaw+pitch deltas show unnatural constant-step smoothness (linear/bezier aim assist).
     */
    public static boolean hasUnnaturalConstantSmoothness(CombatState state, int window) {
        int count = Math.min(window, state.rotCount);
        if (count < 12) {
            return false;
        }
        int smoothSteps = 0;
        double prevDy = 0.0, prevDp = 0.0;
        for (int i = 0; i < count; i++) {
            int idx = (state.rotIndex - 1 - i + CombatState.ROT_HISTORY) % CombatState.ROT_HISTORY;
            double dy = Math.abs(state.deltaYaws[idx]);
            double dp = Math.abs(state.deltaPitches[idx]);
            if (dy > 1.0 && dp > 0.1) {
                if (i > 0 && Math.abs(dy - prevDy) < 0.02 && Math.abs(dp - prevDp) < 0.02) {
                    smoothSteps++;
                }
                prevDy = dy;
                prevDp = dp;
            }
        }
        return smoothSteps >= 8;
    }

    private static long gcdLong(long a, long b) {
        while (b > 150L) {
            long tmp = a % b;
            if (tmp < 150L) {
                return b;
            }
            a = b;
            b = tmp;
        }
        return a;
    }
}
