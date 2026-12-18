package com.stride.anticheat.tests;

import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.api.StrideEventBridge;
import com.stride.anticheat.api.StrideFlagData;
import com.stride.anticheat.api.StridePunishData;
import com.stride.anticheat.api.StrideSettingsChangeData;
import com.stride.anticheat.core.mitigation.MitigationService;
import com.stride.anticheat.core.ml.CombatSample;
import com.stride.anticheat.core.ml.DatasetRecorder;
import com.stride.anticheat.core.ml.MlFeatureExtractor;
import com.stride.anticheat.core.ml.MlModelMetadata;
import com.stride.anticheat.core.ml.MlState;
import com.stride.anticheat.core.ml.OnnxInferenceService;
import com.stride.anticheat.core.player.PlayerRegistry;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.registry.CheckRegistry;
import com.stride.anticheat.core.settings.ActorContext;
import com.stride.anticheat.core.settings.ModuleDependencyGraph;
import com.stride.anticheat.core.settings.SettingsMutation;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.YamlSettingsStore;
import com.stride.anticheat.core.violations.FlagService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

final class MlPipelineTest {
    @TempDir
    Path tempDir;

    private SettingsService settings;
    private MitigationService mitigation;
    private FlagService flagService;
    private OnnxInferenceService onnxService;
    private List<StrideFlagData> flags;
    private List<StridePunishData> punishments;

    @BeforeEach
    void setUp() {
        CheckRegistry registry = new CheckRegistry();
        registry.registerDefaults();
        settings = new SettingsService(
                new YamlSettingsStore(tempDir.resolve("config.yml")),
                new ModuleDependencyGraph(),
                StrideEventBridge.NO_OP
        );
        settings.initialize(registry.all());
        mitigation = new MitigationService(settings);
        flags = new CopyOnWriteArrayList<>();
        punishments = new CopyOnWriteArrayList<>();
        flagService = new FlagService(
                settings,
                registry,
                new StrideEventBridge() {
                    @Override
                    public boolean fireFlag(StrideFlagData data) {
                        return true;
                    }

                    @Override
                    public boolean firePunish(StridePunishData data) {
                        return true;
                    }

                    @Override
                    public void fireSettingsChange(StrideSettingsChangeData data) {
                    }
                },
                null,
                null,
                null,
                (data, srv) -> flags.add(data),
                (p, punish) -> punishments.add(punish)
        );
        onnxService = new OnnxInferenceService(settings, flagService, mitigation, Logger.getLogger("MlPipelineTest"));
    }

    @AfterEach
    void tearDown() {
        onnxService.close();
    }

    @Test
    void datasetRecorderWritesAsyncJsonlAndStopsCleanly() throws Exception {
        DatasetRecorder recorder = new DatasetRecorder(tempDir);
        UUID uuid = UUID.randomUUID();
        StridePlayer p = new PlayerRegistry().getOrCreate(uuid, "RecordTester", 769, "world", null);

        DatasetRecorder.RecordingInfo started = recorder.startRecording(uuid, "RecordTester", "cheat");
        assertTrue(recorder.isRecording(uuid));

        long t = 1_000_000L;
        for (int i = 0; i < 10; i++) {
            recorder.onRotationTick(p, 3.2f, 1.1f, 0.0004, 5, t + i * 50L);
            if (i % 2 == 0) {
                recorder.onAttack(p, 2.85, 3.0, true, true, 85L, 5, 0.0004, t + i * 50L);
            }
        }
        DatasetRecorder.RecordingInfo stopped = recorder.stopRecording(uuid);
        assertNotNull(stopped);
        assertFalse(recorder.isRecording(uuid));
        assertEquals(15L, stopped.sampleCount());
        recorder.close();

        List<String> lines = Files.readAllLines(started.filePath());
        assertEquals(15, lines.size());
        assertTrue(lines.stream().allMatch(l -> l.contains("\"label\":\"cheat\"")));
        assertEquals(10, lines.stream().filter(l -> l.contains("\"event\":\"rot\"")).count());
        assertEquals(5, lines.stream().filter(l -> l.contains("\"event\":\"hit\"")).count());
    }

    @Test
    void onnxInferenceEvaluatesTrainedLightGbmAndConvLstmModelsAccurately() throws Exception {
        Path deployedOnnx = Path.of("..", "stride-paper", "src", "main", "resources", "models", "combat_detector.onnx");
        Path deployedMeta = Path.of("..", "stride-paper", "src", "main", "resources", "models", "combat_detector.meta.json");
        assertTrue(Files.exists(deployedOnnx), "Expected bundled ONNX model at " + deployedOnnx.toAbsolutePath());

        assertTrue(onnxService.loadModel(deployedOnnx, deployedMeta));
        assertTrue(onnxService.isModelLoaded());

        CombatSample[] legitWindow = buildLegitWindow();
        CombatSample[] cheatWindow = buildCheatWindow();

        double pLegit = onnxService.inferProbability(legitWindow, MlFeatureExtractor.WINDOW_SIZE);
        double pCheat = onnxService.inferProbability(cheatWindow, MlFeatureExtractor.WINDOW_SIZE);
        assertTrue(pLegit < 0.25, "Expected low cheat probability for legit window, got " + pLegit);
        assertTrue(pCheat >= 0.78, "Expected high cheat probability for aim-assist window, got " + pCheat);

        // Also validate secondary 1D-CNN/LSTM ONNX sequence artifact compatibility
        Path cnnOnnx = Path.of("..", "ml-trainer", "artifacts", "combat_convlstm.onnx");
        if (Files.exists(cnnOnnx)) {
            Path seqMeta = tempDir.resolve("seq_meta.json");
            Files.writeString(seqMeta, """
                    {
                      "contractVersion": "stride_ml_v1",
                      "modelName": "Conv1D_LSTM",
                      "inputMode": "sequence_hits",
                      "inputName": "seq_input",
                      "outputName": "probabilities",
                      "windowSize": 20,
                      "featureCount": 10,
                      "alertThreshold": 0.78,
                      "consecutiveWindowsRequired": 3
                    }
                    """);
            assertTrue(onnxService.loadModel(cnnOnnx, seqMeta));
            double pLegitSeq = onnxService.inferProbability(legitWindow, MlFeatureExtractor.WINDOW_SIZE);
            double pCheatSeq = onnxService.inferProbability(cheatWindow, MlFeatureExtractor.WINDOW_SIZE);
            assertTrue(pLegitSeq < 0.25, "Expected low Conv1D-LSTM probability for legit, got " + pLegitSeq);
            assertTrue(pCheatSeq >= 0.75, "Expected high Conv1D-LSTM probability for cheat, got " + pCheatSeq);
        }
    }

    @Test
    void mlNeverBansAloneEvenWithPunishConfigAndCorroboratesAsync() throws Exception {
        Path deployedOnnx = Path.of("..", "stride-paper", "src", "main", "resources", "models", "combat_detector.onnx");
        Path deployedMeta = Path.of("..", "stride-paper", "src", "main", "resources", "models", "combat_detector.meta.json");
        assertTrue(onnxService.loadModel(deployedOnnx, deployedMeta));

        settings.applyMutation(new SettingsMutation.SetModuleEnabled(ModuleId.ML, true, null), ActorContext.of("CONSOLE", "test"));
        settings.applyMutation(new SettingsMutation.SetModuleEnabled(ModuleId.MITIGATION, true, null), ActorContext.of("CONSOLE", "test"));

        StridePlayer p = new PlayerRegistry().getOrCreate(UUID.randomUUID(), "MlSuspect", 769, "world", null);
        p.exemptions().markJoined(0L);

        // Even if an operator forces ml.combat_assist to ALERTS_AND_PUNISH with high VL,
        // single ML detections without sustained multi-window corroboration or deterministic match must NEVER ban/kick.
        settings.applyMutation(new SettingsMutation.SetCheckMode("ml.combat_assist", CheckMode.ALERTS_AND_PUNISH, null), ActorContext.of("CONSOLE", "test"));
        settings.applyMutation(new SettingsMutation.SetCheckThresholds(
                "ml.combat_assist",
                6.0,
                1.0,
                0.0,
                0.0,
                null
        ), ActorContext.of("CONSOLE", "test"));

        MlState st = p.getOrCreateModuleState(ModuleId.ML, MlState::new);
        st.consecutiveHighWindows = 1;
        flagService.flag(p, "ml.combat_assist", 2.0, 6.0, "single isolated ml window");
        assertFalse(flags.isEmpty(), "Alert should fire");
        assertTrue(punishments.isEmpty(), "Isolated ML flag must NEVER trigger ban/kick");

        // Now stream async cheat attacks using current wall-clock timestamps matching MitigationService decay
        long baseNow = System.currentTimeMillis();
        for (int i = 0; i < 36; i++) {
            long sampleTs = baseNow + i * 50L;
            onnxService.onRotationTick(p, 3.8f, 1.4f, 0.0003, 9, sampleTs);
            onnxService.onAttack(p, 2.91, 2.1, true, (i % 2 == 0), 82L, 9, 0.0003, sampleTs);
        }
        long deadline = System.currentTimeMillis() + 3_000L;
        while (onnxService.totalInferences() < 3 && System.currentTimeMillis() < deadline) {
            Thread.sleep(20L);
        }

        assertTrue(onnxService.totalInferences() >= 1, "Expected async ONNX inference executions");
        assertTrue(mitigation.getSuspicion(p, baseNow + 2_000L) > 0.0,
                "Expected ML detection to raise combat mitigation suspicion");
        assertTrue(st.lastCheatProbability >= 0.75, "Expected high async cheat probability, got " + st.lastCheatProbability);
    }

    private static CombatSample[] buildLegitWindow() {
        CombatSample[] samples = new CombatSample[MlFeatureExtractor.WINDOW_SIZE];
        for (int i = 0; i < samples.length; i++) {
            float dy = (i % 2 == 0 ? 1 : -1) * (5.2f + (i % 5) * 1.4f);
            float dp = ((i % 3) - 1) * 2.8f;
            float yawAccel = dy * 0.75f;
            samples[i] = new CombatSample(
                    1000L + i * 120L,
                    dy,
                    dp,
                    yawAccel,
                    1.2f,
                    Math.abs(yawAccel) + 1.5f,
                    11.5f + (i % 4) * 3.2f,
                    2.55f + (i % 3) * 0.15f,
                    0.05f,
                    (i % 10 == 0) ? 1.0f : 0.0f,
                    115.0f + (i % 5) * 18.0f,
                    (i % 5) != 0,
                    0.032
            );
        }
        return samples;
    }

    private static CombatSample[] buildCheatWindow() {
        CombatSample[] samples = new CombatSample[MlFeatureExtractor.WINDOW_SIZE];
        for (int i = 0; i < samples.length; i++) {
            samples[i] = new CombatSample(
                    1000L + i * 85L,
                    3.8f,
                    1.4f,
                    0.04f,
                    0.03f,
                    0.05f,
                    2.1f,
                    2.92f,
                    0.65f,
                    (i % 2 == 0) ? 1.0f : 0.0f,
                    82.0f,
                    true,
                    0.00025
            );
        }
        return samples;
    }
}
