package com.stride.anticheat.tests;

import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.api.StrideEventBridge;
import com.stride.anticheat.api.StrideSettingsChangeData;
import com.stride.anticheat.core.player.ModuleState;
import com.stride.anticheat.core.player.PlayerRegistry;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.registry.CheckRegistry;
import com.stride.anticheat.core.settings.ActorContext;
import com.stride.anticheat.core.settings.ModuleDependencyGraph;
import com.stride.anticheat.core.settings.ModuleLifecycleListener;
import com.stride.anticheat.core.settings.SettingsMutation;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.settings.YamlSettingsStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class SettingsServiceTest {
    @TempDir
    Path tempDir;

    private record DummyState(int value) implements ModuleState {
    }

    @Test
    void testSingleSourceOfTruthWorldOverridesDependencyWarningsAndRollback() {
        CheckRegistry registry = new CheckRegistry();
        registry.registerDefaults();
        YamlSettingsStore store = new YamlSettingsStore(tempDir.resolve("config.yml"));

        List<StrideSettingsChangeData> firedEvents = new ArrayList<>();
        StrideEventBridge bridge = new StrideEventBridge() {
            @Override
            public boolean fireFlag(com.stride.anticheat.api.StrideFlagData data) {
                return true;
            }

            @Override
            public boolean firePunish(com.stride.anticheat.api.StridePunishData data) {
                return true;
            }

            @Override
            public void fireSettingsChange(StrideSettingsChangeData data) {
                firedEvents.add(data);
            }
        };

        SettingsService service = new SettingsService(store, new ModuleDependencyGraph(), bridge);
        service.initialize(registry.all());

        // Disable ANTI_ESP -> must warn that ANTI_FREECAM depends on it
        var espOutcome = service.applyMutation(
                new SettingsMutation.SetModuleEnabled(ModuleId.ANTI_ESP, false, null),
                ActorContext.of("Admin", "COMMAND")
        );
        assertTrue(espOutcome.success());
        assertTrue(espOutcome.affectedDependents().contains(ModuleId.ANTI_FREECAM));
        assertFalse(service.snapshot().isModuleEnabled(ModuleId.ANTI_ESP, "world"));

        // Per-world override: turn badpackets.invalid_pitch to alerts in anarchy only
        var worldOutcome = service.applyMutation(
                new SettingsMutation.SetCheckMode("badpackets.invalid_pitch", CheckMode.ALERTS_ONLY, "anarchy"),
                ActorContext.of("Admin", "GUI")
        );
        assertTrue(worldOutcome.success());
        assertEquals(CheckMode.ALERTS_AND_PUNISH, service.snapshot().effectiveCheckMode("badpackets.invalid_pitch", "world"));
        assertEquals(CheckMode.ALERTS_ONLY, service.snapshot().effectiveCheckMode("badpackets.invalid_pitch", "anarchy"));

        // Verify YAML persistence across fresh SettingsService load
        SettingsService reloadedService = new SettingsService(store, new ModuleDependencyGraph(), StrideEventBridge.NO_OP);
        reloadedService.initialize(registry.all());
        assertFalse(reloadedService.snapshot().isModuleEnabled(ModuleId.ANTI_ESP, "world"));
        assertEquals(CheckMode.ALERTS_ONLY, reloadedService.snapshot().effectiveCheckMode("badpackets.invalid_pitch", "anarchy"));

        // Rollback ANTI_ESP change
        var rollback = service.rollbackToRevision(espOutcome.revision(), ActorContext.of("Admin", "PANEL"));
        assertTrue(rollback.success());
        assertTrue(service.snapshot().isModuleEnabled(ModuleId.ANTI_ESP, "world"));
        assertFalse(firedEvents.isEmpty());
    }

    @Test
    void testDisablingModulePurgesPlayerStateAndNotifiesLifecycle() {
        CheckRegistry registry = new CheckRegistry();
        registry.registerDefaults();
        PlayerRegistry players = new PlayerRegistry();
        StridePlayer sp = players.getOrCreate(UUID.randomUUID(), "Tester", 769, "world", null);
        sp.getOrCreateModuleState(ModuleId.BAD_PACKETS, () -> new DummyState(42));
        assertNotNull(sp.getModuleState(ModuleId.BAD_PACKETS));

        SettingsService service = new SettingsService(
                new YamlSettingsStore(tempDir.resolve("config2.yml")),
                new ModuleDependencyGraph(),
                StrideEventBridge.NO_OP
        );
        List<Boolean> activityLog = new ArrayList<>();
        service.addLifecycleListener(new ModuleLifecycleListener() {
            @Override
            public void onModuleActivityChanged(ModuleId module, boolean activeAnywhere) {
                if (module == ModuleId.BAD_PACKETS) {
                    activityLog.add(activeAnywhere);
                    if (!activeAnywhere) {
                        players.purgeModuleState(module);
                    }
                }
            }

            @Override
            public void onSettingsReloaded(StrideSettingsSnapshot snapshot) {
            }
        });
        service.initialize(registry.all());

        service.applyMutation(new SettingsMutation.SetModuleEnabled(ModuleId.BAD_PACKETS, false, null), ActorContext.of("Console", "COMMAND"));
        assertNull(sp.getModuleState(ModuleId.BAD_PACKETS));
        assertEquals(List.of(true, false), activityLog);
        assertEquals(CheckMode.OFF, service.snapshot().effectiveCheckMode("badpackets.invalid_pitch", "world"));
    }
}
