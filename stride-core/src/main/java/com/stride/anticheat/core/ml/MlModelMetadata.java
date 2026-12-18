package com.stride.anticheat.core.ml;

/**
 * Metadata exported alongside {@code combat_detector.onnx} by the Python trainer.
 */
public record MlModelMetadata(
        String contractVersion,
        String modelName,
        String inputMode,
        String inputName,
        String outputName,
        int windowSize,
        int featureCount,
        double alertThreshold,
        int consecutiveWindowsRequired,
        double precision,
        double recall,
        double rocAuc,
        double fpPerHour
) {
    public boolean isSequenceMode() {
        return "sequence_hits".equalsIgnoreCase(inputMode);
    }

    public static MlModelMetadata defaultMetadata() {
        return new MlModelMetadata(
                MlFeatureExtractor.CONTRACT_VERSION,
                "unloaded",
                "window_features",
                "float_input",
                "probabilities",
                MlFeatureExtractor.WINDOW_SIZE,
                MlFeatureExtractor.WINDOW_FEATURE_COUNT,
                0.78,
                3,
                0.0,
                0.0,
                0.0,
                0.0
        );
    }
}
