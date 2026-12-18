package com.stride.anticheat.tests;

import com.stride.anticheat.api.ActionType;
import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.api.StrideEventBridge;
import com.stride.anticheat.api.StrideFlagData;
import com.stride.anticheat.api.StridePunishData;
import com.stride.anticheat.api.StrideSettingsChangeData;
import com.stride.anticheat.core.player.PlayerRegistry;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.registry.CheckRegistry;
import com.stride.anticheat.core.settings.ActorContext;
import com.stride.anticheat.core.settings.ModuleDependencyGraph;
import com.stride.anticheat.core.settings.SettingsMutation;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.YamlSettingsStore;
import com.stride.anticheat.core.violations.FlagService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class ViolationAndFlagServiceTest {
    @TempDir
    Path tempDir;

    @Test
    void testBufferPreventsSingleTickSpikeAndRespectsCheckModesAndExemptions() {
        CheckRegistry registry = new CheckRegistry();
        registry.registerDefaults();
        SettingsService settings = new SettingsService(
                new YamlSettingsStore(tempDir.resolve("config.yml")),
                new ModuleDependencyGraph(),
                StrideEventBridge.NO_OP
        );
        settings.initialize(registry.all());

        // Set bufferThreshold=2.0, maxVl=3.0 on badpackets.transaction_order, mode=ALERTS_ONLY
        settings.applyMutation(
                new SettingsMutation.SetCheckThresholds("badpackets.transaction_order", 3.0, 2.0, 0.5, 0.0, null),
                ActorContext.of("Test", "TEST")
        );

        List<StrideFlagData> alerts = new ArrayList<>();
        List<StridePunishData> punishments = new ArrayList<>();

        FlagService flagService = new FlagService(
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
                (data, srv) -> alerts.add(data),
                (player, punish) -> punishments.add(punish)
        );

        PlayerRegistry players = new PlayerRegistry();
        StridePlayer sp = players.getOrCreate(UUID.randomUUID(), "LagPlayer", 769, "world", null);
        // Clear join grace so test checks immediately
        sp.exemptions().markJoined(0L);

        // Single tick spike (+1.0 < bufferThreshold 2.0) -> no flag
        assertFalse(flagService.flag(sp, "badpackets.transaction_order", 1.0, 1.0, "spike"));
        assertTrue(alerts.isEmpty());

        // Legit ticks decay buffer -> spike does not accumulate
        flagService.rewardLegitTick(sp, "badpackets.transaction_order");
        flagService.rewardLegitTick(sp, "badpackets.transaction_order");
        assertFalse(flagService.flag(sp, "badpackets.transaction_order", 1.0, 1.0, "spike2"));
        assertTrue(alerts.isEmpty());

        // Sustained violations push buffer >= 2.0 -> alerts only, NO punishment because mode=ALERTS_ONLY
        assertTrue(flagService.flag(sp, "badpackets.transaction_order", 1.5, 3.0, "sustained"));
        assertEquals(1, alerts.size());
        assertTrue(punishments.isEmpty());

        // Switch to ALERTS_AND_PUNISH -> next flag triggers kick escalation
        settings.applyMutation(
                new SettingsMutation.SetCheckMode("badpackets.transaction_order", CheckMode.ALERTS_AND_PUNISH, null),
                ActorContext.of("Test", "TEST")
        );
        assertTrue(flagService.flag(sp, "badpackets.transaction_order", 2.0, 1.0, "sustained2"));
        assertEquals(1, punishments.size());
        assertEquals(ActionType.KICK, punishments.getFirst().actionType());

        // Creative exemption blocks further flags
        sp.exemptions().setCreative(true);
        assertFalse(flagService.flag(sp, "badpackets.transaction_order", 5.0, 5.0, "creative"));
        assertEquals(2, alerts.size());
    }
}
