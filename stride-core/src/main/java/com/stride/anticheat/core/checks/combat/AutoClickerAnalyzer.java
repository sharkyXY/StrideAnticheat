package com.stride.anticheat.core.checks.combat;

import com.stride.anticheat.core.combat.CombatState;

/**
 * Statistical click-interval analyzer computing stddev, skewness, excess kurtosis,
 * Shannon entropy, outliers, and repeating lag autocorrelation to detect AutoClickers.
 */
public final class AutoClickerAnalyzer {
    public record Stats(
            int sampleCount,
            double cps,
            double meanMs,
            double stdDevMs,
            double skewness,
            double excessKurtosis,
            double shannonEntropyBits,
            double outlierRatio,
            double maxLagAutocorr,
            boolean suspicious,
            String reason
    ) {
    }

    private AutoClickerAnalyzer() {
    }

    public static Stats analyze(CombatState state) {
        int n = state.clickCount;
        if (n < 24) {
            return new Stats(n, 0, 0, 0, 0, 0, 0, 0, 0, false, "");
        }

        double[] vals = new double[n];
        double sum = 0.0;
        for (int i = 0; i < n; i++) {
            int idx = (state.clickIndex - n + i + CombatState.CLICK_HISTORY) % CombatState.CLICK_HISTORY;
            vals[i] = state.clickIntervals[idx];
            sum += vals[i];
        }
        double mean = sum / n;
        double cps = mean > 1.0 ? 1000.0 / mean : 0.0;

        double m2 = 0.0, m3 = 0.0, m4 = 0.0;
        for (double v : vals) {
            double d = v - mean;
            double d2 = d * d;
            m2 += d2;
            m3 += d2 * d;
            m4 += d2 * d2;
        }
        double variance = m2 / n;
        double stdDev = Math.sqrt(variance);
        double skewness = variance > 1e-6 ? (m3 / n) / Math.pow(variance, 1.5) : 0.0;
        double kurtosis = variance > 1e-6 ? (m4 / n) / (variance * variance) - 3.0 : 0.0;

        // Histogram entropy (5ms bins up to 300ms -> 60 bins)
        int[] bins = new int[64];
        int outliers = 0;
        for (double v : vals) {
            int b = Math.max(0, Math.min(63, (int) (v / 5.0)));
            bins[b]++;
            if (stdDev > 1e-6 && Math.abs(v - mean) > 2.5 * stdDev) {
                outliers++;
            }
        }
        double entropy = 0.0;
        for (int c : bins) {
            if (c > 0) {
                double p = c / (double) n;
                entropy -= p * (Math.log(p) / Math.log(2.0));
            }
        }
        double outlierRatio = outliers / (double) n;

        // Repeating motif autocorrelation at lags 1..4
        double maxAuto = 0.0;
        if (variance > 1e-4) {
            for (int lag = 1; lag <= 4; lag++) {
                double cov = 0.0;
                int len = n - lag;
                for (int i = 0; i < len; i++) {
                    cov += (vals[i] - mean) * (vals[i + lag] - mean);
                }
                double corr = (cov / len) / variance;
                if (corr > maxAuto) {
                    maxAuto = corr;
                }
            }
        }

        boolean suspicious = false;
        String reason = "";
        if (cps >= 8.5) {
            if (stdDev < 3.5) {
                suspicious = true;
                reason = String.format("robotic stddev=%.2fms cps=%.1f", stdDev, cps);
            } else if (entropy < 0.75 && stdDev < 7.0) {
                suspicious = true;
                reason = String.format("low entropy=%.2f std=%.2f cps=%.1f", entropy, stdDev, cps);
            } else if (maxAuto > 0.92 && stdDev < 12.0) {
                suspicious = true;
                reason = String.format("repeating pattern autocorr=%.2f cps=%.1f", maxAuto, cps);
            } else if (kurtosis > 12.0 && outlierRatio > 0.08 && stdDev < 10.0) {
                suspicious = true;
                reason = String.format("synthetic kurtosis=%.2f outliers=%.2f", kurtosis, outlierRatio);
            }
        }

        return new Stats(n, cps, mean, stdDev, skewness, kurtosis, entropy, outlierRatio, maxAuto, suspicious, reason);
    }
}
