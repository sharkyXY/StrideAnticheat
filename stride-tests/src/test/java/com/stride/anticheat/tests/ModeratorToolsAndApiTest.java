package com.stride.anticheat.tests;

import com.stride.anticheat.api.ActionType;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.api.StrideEventBridge;
import com.stride.anticheat.api.StrideFlagData;
import com.stride.anticheat.api.StridePunishData;
import com.stride.anticheat.api.StrideSettingsChangeData;
import com.stride.anticheat.core.player.PlayerRegistry;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.registry.CheckRegistry;
import com.stride.anticheat.core.replay.ReplayFrame;
import com.stride.anticheat.core.replay.ReplayRecording;
import com.stride.anticheat.core.replay.ReplayService;
import com.stride.anticheat.core.settings.ActorContext;
import com.stride.anticheat.core.settings.ModuleDependencyGraph;
import com.stride.anticheat.core.settings.SettingsMutation;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.settings.YamlSettingsStore;
import com.stride.anticheat.core.storage.SqlStorageService;
import com.stride.anticheat.core.violations.BanWaveEntry;
import com.stride.anticheat.core.violations.BanWaveService;
import com.stride.anticheat.core.violations.FlagService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

final class ModeratorToolsAndApiTest {
    @TempDir
    Path tempDir;

    private SettingsService settings;
    private CheckRegistry registry;
    private PlayerRegistry players;
    private SqlStorageService storage;
    private ReplayService replayService;

    @BeforeEach
    void setUp() {
        registry = new CheckRegistry();
        registry.registerDefaults();
        players = new PlayerRegistry();
        settings = new SettingsService(
                new YamlSettingsStore(tempDir.resolve("config.yml")),
                new ModuleDependencyGraph(),
                StrideEventBridge.NO_OP
        );
        settings.initialize(registry.all());
        settings.addLifecycleListener(new com.stride.anticheat.core.settings.ModuleLifecycleListener() {
            @Override
            public void onModuleActivityChanged(ModuleId module, boolean activeAnywhere) {
                if (!activeAnywhere) {
                    players.purgeModuleState(module);
                }
            }

            @Override
            public void onSettingsReloaded(StrideSettingsSnapshot snapshot) {
            }
        });
        StrideSettingsSnapshot snap = settings.snapshot();
        storage = new SqlStorageService(tempDir, snap.database());
        replayService = new ReplayService(settings, tempDir);
    }

    @AfterEach
    void tearDown() {
        replayService.close();
        storage.close();
    }

    @Test
    void replayServiceMaintains30sWindowSavesJsonAndPurgesWhenModuleDisabled() throws Exception {
        settings.applyMutation(new SettingsMutation.SetModuleEnabled(ModuleId.REPLAY, true, null), ActorContext.of("CONSOLE", "test"));
        StridePlayer p = players.getOrCreate(UUID.randomUUID(), "ReplayTarget", 769, "world", null);

        long now = System.currentTimeMillis();
        // Record 40 frames spanning 39 seconds (first 10 are older than 30s window)
        for (int i = 0; i < 40; i++) {
            long ts = now - (39_000L - i * 1000L);
            int action = (i == 35) ? ReplayFrame.ACTION_ATTACK : ReplayFrame.ACTION_NONE;
            replayService.recordFrame(p, 100.0 + i, 64.0, 200.0, i * 3.0f, 0f, false, true, true, false, false, action, ts);
        }

        String replayId = replayService.captureOnFlag(p, "combat.reach", now);
        assertNotNull(replayId);

        long deadline = System.currentTimeMillis() + 2_000L;
        ReplayRecording loaded = null;
        while (System.currentTimeMillis() < deadline) {
            loaded = replayService.loadReplay(replayId);
            if (loaded != null) break;
            Thread.sleep(20L);
        }
        assertNotNull(loaded, "Expected saved replay JSON on disk");
        assertEquals("ReplayTarget", loaded.playerName());
        assertEquals("combat.reach", loaded.triggerCheckId());
        // Only frames within last 30s should remain (~31 frames out of 40)
        assertTrue(loaded.frames().size() >= 29 && loaded.frames().size() <= 32,
                "Expected ~30s window frames, got " + loaded.frames().size());
        assertTrue(loaded.frames().stream().anyMatch(f -> f.actionFlag() == ReplayFrame.ACTION_ATTACK));

        // Disabling REPLAY module purges player state immediately
        settings.applyMutation(new SettingsMutation.SetModuleEnabled(ModuleId.REPLAY, false, null), ActorContext.of("CONSOLE", "test"));
        assertNull(p.getModuleState(ModuleId.REPLAY));
        replayService.recordFrame(p, 0, 64, 0, 0, 0, false, false, true, false, false, 0, now + 1000);
        assertNull(p.getModuleState(ModuleId.REPLAY));
    }

    @Test
    void banWaveServicePersistsAllowsCancellationAndHonorsCancellablePunishEvent() {
        settings.applyMutation(new SettingsMutation.SetModuleEnabled(ModuleId.BAN_WAVES, true, null), ActorContext.of("CONSOLE", "test"));

        List<String> executedBans = new CopyOnWriteArrayList<>();
        UUID cancelledByApiUuid = UUID.randomUUID();
        StrideEventBridge bridge = new StrideEventBridge() {
            @Override
            public boolean fireFlag(StrideFlagData data) {
                return true;
            }

            @Override
            public boolean firePunish(StridePunishData data) {
                // External plugin cancels punishment for cancelledByApiUuid
                return !data.playerId().equals(cancelledByApiUuid);
            }

            @Override
            public void fireSettingsChange(StrideSettingsChangeData data) {
            }
        };

        BanWaveService waveService = new BanWaveService(settings, storage, bridge, executedBans::add);

        StridePlayer cheater = players.getOrCreate(UUID.randomUUID(), "CheaterWave", 769, "world", null);
        StridePlayer forgiven = players.getOrCreate(UUID.randomUUID(), "MistakeWave", 769, "world", null);
        StridePlayer apiBlocked = players.getOrCreate(cancelledByApiUuid, "ApiSaved", 769, "world", null);

        waveService.enqueue(cheater, new StridePunishData(cheater.uuid(), cheater.name(), "world", ModuleId.COMBAT, "combat.killaura", ActionType.BAN_WAVE, 12.0, "ban CheaterWave KillAura", "KillAura"));
        waveService.enqueue(forgiven, new StridePunishData(forgiven.uuid(), forgiven.name(), "world", ModuleId.MOVEMENT, "movement.fly", ActionType.BAN_WAVE, 12.0, "ban MistakeWave Fly", "Fly"));
        waveService.enqueue(apiBlocked, new StridePunishData(apiBlocked.uuid(), apiBlocked.name(), "world", ModuleId.COMBAT, "combat.reach", ActionType.BAN_WAVE, 10.0, "ban ApiSaved Reach", "Reach"));

        assertEquals(3, waveService.listPending().size());
        assertTrue(waveService.cancelByPlayerName("MistakeWave"));
        assertEquals(2, waveService.listPending().size());

        // Verify persistence reload from SQLite across service restarts
        BanWaveService reloaded = new BanWaveService(settings, storage, bridge, executedBans::add);
        List<BanWaveEntry> pending = reloaded.listPending();
        assertEquals(2, pending.size());

        int count = reloaded.executeWave();
        assertEquals(1, count, "Expected 1 executed ban (1 cancelled by mod, 1 vetoed by StridePunishEvent)");
        assertEquals(List.of("ban CheaterWave KillAura"), executedBans);
        assertTrue(reloaded.listPending().isEmpty());
    }

    @Test
    void apiCancellableFlagEventSuppressesAlertsAndPunishments() {
        AtomicBoolean cancelAllFlags = new AtomicBoolean(true);
        List<StrideFlagData> alerts = new CopyOnWriteArrayList<>();
        List<StridePunishData> punishes = new CopyOnWriteArrayList<>();

        FlagService fs = new FlagService(
                settings,
                registry,
                new StrideEventBridge() {
                    @Override
                    public boolean fireFlag(StrideFlagData data) {
                        return !cancelAllFlags.get();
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
                (d, s) -> alerts.add(d),
                (p, d) -> punishes.add(d)
        );

        StridePlayer sp = players.getOrCreate(UUID.randomUUID(), "ApiPlayer", 769, "world", null);
        sp.exemptions().markJoined(0L);

        assertFalse(fs.flag(sp, "badpackets.invalid_pitch", 2.0, 5.0, "pitch=95"));
        assertTrue(alerts.isEmpty());
        assertTrue(punishes.isEmpty());

        cancelAllFlags.set(false);
        assertTrue(fs.flag(sp, "badpackets.invalid_pitch", 2.0, 5.0, "pitch=95"));
        assertEquals(1, alerts.size());
        assertFalse(punishes.isEmpty());
    }
}
