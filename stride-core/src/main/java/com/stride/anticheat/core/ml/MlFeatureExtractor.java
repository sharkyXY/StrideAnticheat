package com.stride.anticheat.core.ml;

/**
 * Shared feature engineering contract (stride_ml_v1) matching Python ml-trainer exactly.
 */
public final class MlFeatureExtractor {
    public static final String CONTRACT_VERSION = "stride_ml_v1";
    public static final int WINDOW_SIZE = 20;
    public static final int WINDOW_FEATURE_COUNT = 18;
    public static final int SEQUENCE_FEATURE_COUNT = 10;

    public static final String[] WINDOW_FEATURE_NAMES = {
            "mean_abs_dyaw",
            "std_abs_dyaw",
            "max_abs_dyaw",
            "mean_abs_dpitch",
            "std_abs_dpitch",
            "mean_yaw_accel",
            "mean_jerk",
            "low_gcd_ratio",
            "smooth_const_ratio",
            "mean_fov_deg",
            "std_fov_deg",
            "aim_lock_ratio",
            "zero_tick_snap_ratio",
            "mean_click_ms",
            "std_click_ms",
            "click_outlier_ratio",
            "hit_accuracy",
            "mean_target_dist"
    };

    private MlFeatureExtractor() {
    }

    /**
     * Extracts 18 aggregated features across {@code count} samples into {@code out18}.
     */
    public static void extractWindowFeatures(CombatSample[] samples, int count, float[] out18) {
        if (count <= 0) {
            for (int i = 0; i < WINDOW_FEATURE_COUNT; i++) {
                out18[i] = 0.0f;
            }
            return;
        }

        double sumAbsDy = 0.0, maxAbsDy = 0.0, sumAbsDp = 0.0;
        double sumAbsYawAccel = 0.0, sumJerk = 0.0;
        double lowGcd = 0.0, smoothConst = 0.0;
        double sumFov = 0.0, sumLock = 0.0, sumZeroTick = 0.0;
        double sumClick = 0.0, sumHit = 0.0, sumDist = 0.0;

        for (int i = 0; i < count; i++) {
            CombatSample s = samples[i];
            double ady = Math.abs(s.deltaYaw());
            double adp = Math.abs(s.deltaPitch());
            sumAbsDy += ady;
            if (ady > maxAbsDy) maxAbsDy = ady;
            sumAbsDp += adp;
            sumAbsYawAccel += Math.abs(s.yawAccel());
            sumJerk += Math.abs(s.jerk());
            if (s.estimatedGcd() >= 0.0 && s.estimatedGcd() < 0.002) {
                lowGcd += 1.0;
            }
            if (Math.abs(s.yawAccel()) < 0.15 && ady > 1.0) {
                smoothConst += 1.0;
            }
            sumFov += s.fovDeg();
            sumLock += s.aimLockNorm();
            sumZeroTick += s.zeroTickSnap();
            sumClick += s.clickIntervalMs();
            if (s.rayHit()) sumHit += 1.0;
            sumDist += s.targetDist();
        }

        double inv = 1.0 / count;
        double meanDy = sumAbsDy * inv;
        double meanDp = sumAbsDp * inv;
        double meanFov = sumFov * inv;
        double meanClick = sumClick * inv;

        double varDy = 0.0, varDp = 0.0, varFov = 0.0, varClick = 0.0;
        double clickOutliers = 0.0;
        for (int i = 0; i < count; i++) {
            CombatSample s = samples[i];
            double ddy = Math.abs(s.deltaYaw()) - meanDy;
            double ddp = Math.abs(s.deltaPitch()) - meanDp;
            double dfov = s.fovDeg() - meanFov;
            double dclk = s.clickIntervalMs() - meanClick;
            varDy += ddy * ddy;
            varDp += ddp * ddp;
            varFov += dfov * dfov;
            varClick += dclk * dclk;
            if (s.clickIntervalMs() < 40.0f || Math.abs(dclk) < 3.0) {
                clickOutliers += 1.0;
            }
        }

        out18[0] = (float) meanDy;
        out18[1] = (float) Math.sqrt(varDy * inv);
        out18[2] = (float) maxAbsDy;
        out18[3] = (float) meanDp;
        out18[4] = (float) Math.sqrt(varDp * inv);
        out18[5] = (float) (sumAbsYawAccel * inv);
        out18[6] = (float) (sumJerk * inv);
        out18[7] = (float) (lowGcd * inv);
        out18[8] = (float) (smoothConst * inv);
        out18[9] = (float) meanFov;
        out18[10] = (float) Math.sqrt(varFov * inv);
        out18[11] = (float) (sumLock * inv);
        out18[12] = (float) (sumZeroTick * inv);
        out18[13] = (float) meanClick;
        out18[14] = (float) Math.sqrt(varClick * inv);
        out18[15] = (float) (clickOutliers * inv);
        out18[16] = (float) (sumHit * inv);
        out18[17] = (float) (sumDist * inv);
    }

    /**
     * Fills a fixed {@code [WINDOW_SIZE][SEQUENCE_FEATURE_COUNT]} sequence tensor slice for 1D-CNN/LSTM models.
     */
    public static void extractSequenceFeatures(CombatSample[] samples, int count, float[][] outSeq) {
        int pad = Math.max(0, WINDOW_SIZE - count);
        for (int t = 0; t < WINDOW_SIZE; t++) {
            if (t < pad || (t - pad) >= count) {
                for (int f = 0; f < SEQUENCE_FEATURE_COUNT; f++) {
                    outSeq[t][f] = 0.0f;
                }
                continue;
            }
            CombatSample s = samples[t - pad];
            outSeq[t][0] = Math.abs(s.deltaYaw());
            outSeq[t][1] = Math.abs(s.deltaPitch());
            outSeq[t][2] = Math.abs(s.yawAccel());
            outSeq[t][3] = Math.abs(s.jerk());
            outSeq[t][4] = s.fovDeg();
            outSeq[t][5] = s.targetDist();
            outSeq[t][6] = s.aimLockNorm();
            outSeq[t][7] = s.zeroTickSnap();
            outSeq[t][8] = s.clickIntervalMs() / 100.0f;
            outSeq[t][9] = (s.estimatedGcd() >= 0.0 && s.estimatedGcd() < 0.002) ? 1.0f : 0.0f;
        }
    }
}
