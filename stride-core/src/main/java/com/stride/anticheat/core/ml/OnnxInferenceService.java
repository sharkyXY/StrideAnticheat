package com.stride.anticheat.core.ml;

import ai.onnxruntime.OnnxMap;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import com.google.gson.Gson;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.core.mitigation.MitigationService;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.violations.FlagService;
import org.jetbrains.annotations.Nullable;

import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * Non-blocking ONNX Runtime combat inference service.
 * Never executes standalone bans: generates ALERTS_ONLY flags, elevates mitigation suspicion,
 * and correlates sustained multi-window predictions with deterministic combat flags.
 */
public final class OnnxInferenceService implements CombatTelemetryListener, Closeable {
    private final SettingsService settingsService;
    private final FlagService flagService;
    private final MitigationService mitigationService;
    private final Logger logger;
    private final ExecutorService mlPool;
    private final Gson gson = new Gson();

    private volatile @Nullable OrtEnvironment env;
    private volatile @Nullable OrtSession session;
    private volatile MlModelMetadata metadata = MlModelMetadata.defaultMetadata();
    private volatile boolean modelLoaded;

    private final AtomicLong totalInferences = new AtomicLong();
    private final AtomicLong totalInferenceNanos = new AtomicLong();

    public OnnxInferenceService(
            SettingsService settingsService,
            FlagService flagService,
            MitigationService mitigationService,
            Logger logger
    ) {
        this.settingsService = settingsService;
        this.flagService = flagService;
        this.mitigationService = mitigationService;
        this.logger = logger;
        this.mlPool = new ThreadPoolExecutor(
                2,
                2,
                60L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(512),
                r -> {
                    Thread t = new Thread(r, "Stride-ML-Inference");
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.DiscardOldestPolicy()
        );
    }

    public synchronized boolean loadModel(Path onnxPath, @Nullable Path metadataPath) {
        closeSession();
        if (!Files.exists(onnxPath)) {
            logger.warning("[Stride ML] Model file not found: " + onnxPath + ". ML inference remains dormant until trained model is installed.");
            this.modelLoaded = false;
            return false;
        }
        try {
            MlModelMetadata parsedMeta = MlModelMetadata.defaultMetadata();
            if (metadataPath != null && Files.exists(metadataPath)) {
                String json = Files.readString(metadataPath, StandardCharsets.UTF_8);
                MlModelMetadata loaded = gson.fromJson(json, MlModelMetadata.class);
                if (loaded != null) {
                    parsedMeta = loaded;
                }
            }
            OrtEnvironment environment = OrtEnvironment.getEnvironment();
            OrtSession.SessionOptions options = new OrtSession.SessionOptions();
            options.setIntraOpNumThreads(1);
            options.setInterOpNumThreads(1);
            OrtSession ortSession = environment.createSession(onnxPath.toString(), options);

            this.env = environment;
            this.session = ortSession;
            this.metadata = parsedMeta;
            this.modelLoaded = true;
            logger.info(String.format(
                    "[Stride ML] Loaded ONNX model '%s' (mode=%s, AUC=%.4f, FP/hr=%.2f)",
                    parsedMeta.modelName(), parsedMeta.inputMode(), parsedMeta.rocAuc(), parsedMeta.fpPerHour()
            ));
            return true;
        } catch (Throwable t) {
            logger.warning("[Stride ML] Failed to load ONNX model: " + t.getMessage());
            this.modelLoaded = false;
            return false;
        }
    }

    public boolean isModelLoaded() {
        return modelLoaded && session != null;
    }

    public MlModelMetadata metadata() {
        return metadata;
    }

    public long totalInferences() {
        return totalInferences.get();
    }

    public double avgInferenceMicros() {
        long count = totalInferences.get();
        return count == 0 ? 0.0 : (totalInferenceNanos.get() / 1000.0) / count;
    }

    @Override
    public void onRotationTick(
            StridePlayer player,
            float deltaYaw,
            float deltaPitch,
            double estimatedGcd,
            int aimLockTicks,
            long nowMillis
    ) {
        if (!isEnabledFor(player)) {
            return;
        }
        MlState st = player.getOrCreateModuleState(ModuleId.ML, MlState::new);
        st.updateRotationKinematics(deltaYaw, deltaPitch);
    }

    @Override
    public void onAttack(
            StridePlayer player,
            double targetDist,
            double fovDeg,
            boolean rayHit,
            boolean zeroTickEntry,
            long clickIntervalMs,
            int aimLockTicks,
            double estimatedGcd,
            long nowMillis
    ) {
        if (!isEnabledFor(player)) {
            return;
        }
        MlState st = player.getOrCreateModuleState(ModuleId.ML, MlState::new);
        st.recordAttack(nowMillis, targetDist, fovDeg, rayHit, zeroTickEntry, clickIntervalMs, aimLockTicks, estimatedGcd);

        if (!isModelLoaded()) {
            return;
        }

        int winSize = Math.max(8, Math.min(MlState.RING_CAPACITY, metadata.windowSize()));
        if (st.hitCount < winSize || st.hitsSinceLastInference < 4) {
            return;
        }
        st.hitsSinceLastInference = 0;

        CombatSample[] windowSnapshot = new CombatSample[winSize];
        int copied = st.copyWindowChronological(windowSnapshot, winSize);
        mlPool.execute(() -> evaluateWindowAsync(player, st, windowSnapshot, copied, nowMillis));
    }

    public void notifyDeterministicCombatFlag(StridePlayer player, long nowMillis) {
        if (player.getModuleState(ModuleId.ML) instanceof MlState st) {
            st.lastDeterministicCombatFlagMillis = nowMillis;
        }
    }

    @Override
    public void onDeterministicCombatFlag(StridePlayer player, long nowMillis) {
        notifyDeterministicCombatFlag(player, nowMillis);
    }

    private void evaluateWindowAsync(
            StridePlayer player,
            MlState st,
            CombatSample[] samples,
            int count,
            long nowMillis
    ) {
        try {
            double cheatProb = inferProbability(samples, count);
            st.lastCheatProbability = cheatProb;
            st.lastInferenceMillis = nowMillis;

            double threshold = metadata.alertThreshold() > 0.0 ? metadata.alertThreshold() : 0.78;
            int reqWindows = Math.max(1, metadata.consecutiveWindowsRequired());
            boolean recentDet = (nowMillis - st.lastDeterministicCombatFlagMillis) <= 10_000L;

            if (cheatProb >= threshold) {
                int streak = ++st.consecutiveHighWindows;
                // Elevate suspicion & combat mitigation priority without auto-banning
                mitigationService.addSuspicion(player, (cheatProb - threshold + 0.25) * 3.0, nowMillis);

                if (streak >= reqWindows || (recentDet && cheatProb >= threshold)) {
                    String tag = recentDet ? "ml+det" : "sustained";
                    flagService.flag(
                            player,
                            "ml.combat_assist",
                            1.0,
                            recentDet ? 1.5 : 0.8,
                            String.format("model=%s p=%.3f win=%d/%d (%s)", metadata.modelName(), cheatProb, streak, reqWindows, tag)
                    );
                }
            } else {
                st.consecutiveHighWindows = 0;
                flagService.rewardLegitTick(player, "ml.combat_assist");
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Synchronous inference entrypoint for offline evaluation & unit tests.
     */
    public double inferProbability(CombatSample[] samples, int count) throws IOException {
        OrtEnvironment environment = this.env;
        OrtSession ortSession = this.session;
        MlModelMetadata meta = this.metadata;
        if (environment == null || ortSession == null) {
            throw new IllegalStateException("ONNX session is not loaded");
        }

        try {
            long startNs = System.nanoTime();
            String inputName = meta.inputName();
            if (!ortSession.getInputNames().contains(inputName) && !ortSession.getInputNames().isEmpty()) {
                inputName = ortSession.getInputNames().iterator().next();
            }

            OnnxTensor inputTensor;
            if (meta.isSequenceMode()) {
                float[][][] batchSeq = new float[1][MlFeatureExtractor.WINDOW_SIZE][MlFeatureExtractor.SEQUENCE_FEATURE_COUNT];
                MlFeatureExtractor.extractSequenceFeatures(samples, count, batchSeq[0]);
                inputTensor = OnnxTensor.createTensor(environment, batchSeq);
            } else {
                float[] features = new float[MlFeatureExtractor.WINDOW_FEATURE_COUNT];
                MlFeatureExtractor.extractWindowFeatures(samples, count, features);
                inputTensor = OnnxTensor.createTensor(environment, new float[][]{features});
            }

            try (inputTensor; OrtSession.Result result = ortSession.run(Map.of(inputName, inputTensor))) {
                double prob = extractPositiveProbability(result, meta.outputName());
                totalInferences.incrementAndGet();
                totalInferenceNanos.addAndGet(System.nanoTime() - startNs);
                return prob;
            }
        } catch (OrtException e) {
            throw new IOException("ONNX inference failed: " + e.getMessage(), e);
        }
    }

    private static double extractPositiveProbability(OrtSession.Result result, String preferredOutput) throws OrtException {
        Optional<OnnxValue> preferred = result.get(preferredOutput);
        if (preferred.isPresent()) {
            return parseOnnxValueProbability(preferred.get());
        }
        // Scan outputs in reverse (LightGBM/skl2onnx put label at [0] and probabilities at [1])
        for (int i = result.size() - 1; i >= 0; i--) {
            OnnxValue val = result.get(i);
            double parsed = parseOnnxValueProbability(val);
            if (!Double.isNaN(parsed)) {
                return parsed;
            }
        }
        return 0.0;
    }

    @SuppressWarnings("unchecked")
    private static double parseOnnxValueProbability(OnnxValue val) throws OrtException {
        if (val instanceof OnnxTensor tensor) {
            Object raw = tensor.getValue();
            if (raw instanceof float[][] mat && mat.length > 0) {
                float[] row = mat[0];
                if (row.length >= 2) return clamp01(row[1]);
                if (row.length == 1) return clamp01(row[0]);
            } else if (raw instanceof float[] vec) {
                if (vec.length >= 2) return clamp01(vec[1]);
                if (vec.length == 1) return clamp01(vec[0]);
            } else if (raw instanceof double[][] dmat && dmat.length > 0) {
                double[] row = dmat[0];
                if (row.length >= 2) return clamp01(row[1]);
                if (row.length == 1) return clamp01(row[0]);
            }
        } else if (val instanceof OnnxMap map) {
            Object inner = map.getValue();
            if (inner instanceof Map<?, ?> m) {
                return extractClassOneFromMap(m);
            }
        } else {
            Object raw = val.getValue();
            if (raw instanceof List<?> list && !list.isEmpty()) {
                Object first = list.get(0);
                if (first instanceof OnnxMap om) {
                    return extractClassOneFromMap(om.getValue());
                } else if (first instanceof Map<?, ?> m) {
                    return extractClassOneFromMap(m);
                }
            }
        }
        return Double.NaN;
    }

    private static double extractClassOneFromMap(Map<?, ?> map) {
        Object v = map.get(1L);
        if (v == null) v = map.get(1);
        if (v == null) v = map.get("1");
        if (v instanceof Number n) {
            return clamp01(n.doubleValue());
        }
        return Double.NaN;
    }

    private static double clamp01(double v) {
        if (!Double.isFinite(v)) return 0.0;
        return Math.max(0.0, Math.min(1.0, v));
    }

    private boolean isEnabledFor(StridePlayer player) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        return snap.isModuleEnabled(ModuleId.ML, player.worldName())
                && !player.exemptions().isExempt(snap.exemptions(), System.currentTimeMillis());
    }

    private synchronized void closeSession() {
        modelLoaded = false;
        if (session != null) {
            try {
                session.close();
            } catch (Exception ignored) {
            }
            session = null;
        }
    }

    @Override
    public void close() {
        mlPool.shutdown();
        try {
            mlPool.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        closeSession();
    }
}
