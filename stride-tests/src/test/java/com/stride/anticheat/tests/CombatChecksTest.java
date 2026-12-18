package com.stride.anticheat.tests;

import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.api.StrideEventBridge;
import com.stride.anticheat.api.StrideFlagData;
import com.stride.anticheat.api.StridePunishData;
import com.stride.anticheat.api.StrideSettingsChangeData;
import com.stride.anticheat.core.checks.combat.CombatProcessor;
import com.stride.anticheat.core.combat.CombatState;
import com.stride.anticheat.core.combat.EntityTracker;
import com.stride.anticheat.core.combat.TrackedEntity;
import com.stride.anticheat.core.mitigation.MitigationService;
import com.stride.anticheat.core.physics.BlockShape;
import com.stride.anticheat.core.physics.MovementState;
import com.stride.anticheat.core.player.PlayerRegistry;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.registry.CheckRegistry;
import com.stride.anticheat.core.settings.ActorContext;
import com.stride.anticheat.core.settings.ModuleDependencyGraph;
import com.stride.anticheat.core.settings.SettingsMutation;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.YamlSettingsStore;
import com.stride.anticheat.core.sync.TransactionTracker;
import com.stride.anticheat.core.violations.FlagService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class CombatChecksTest {
    @TempDir
    Path tempDir;

    private SettingsService settings;
    private FlagService flagService;
    private MitigationService mitigationService;
    private CombatProcessor combat;
    private List<StrideFlagData> flags;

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
        flags = new ArrayList<>();
        mitigationService = new MitigationService(settings);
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
                (p, punish) -> {
                }
        );
        combat = new CombatProcessor(settings, flagService, mitigationService);
    }

    private StridePlayer newPlayer(String name) {
        StridePlayer p = new PlayerRegistry().getOrCreate(UUID.randomUUID(), name, 769, "world", null);
        p.exemptions().markJoined(0L);
        return p;
    }

    @Test
    void testLegitLagCompensatedCombatAndVanillaAimGiveZeroFlags() {
        MockCollisionWorld world = new MockCollisionWorld();
        world.fillFloor(-20, 20, 63, -20, 20, BlockShape.SOLID);

        StridePlayer attacker = newPlayer("LegitFighter");
        attacker.updatePosition(0.5, 64.0, 0.5, true);
        // Looking straight along +Z (yaw=0, pitch=0) at target 2.5 blocks away
        attacker.updateRotation(0.0f, 0.0f);

        EntityTracker tracker = new EntityTracker();
        tracker.spawn(101, false, true, true, 0.3f, 1.8f, 0.5, 64.0, 3.0);
        TrackedEntity target = tracker.get(101);
        assertNotNull(target);

        long tN = 5_000_000_000L;
        long tM = 5000L;
        Random rng = new Random(42L);

        // Vanilla sensitivity step (sens=0.5 -> step = 0.5^3 * 1.2 = 0.15)
        float sensStep = 0.15f;
        float yaw = 0.0f;
        float pitch = 0.0f;

        // Establish 20 ticks of aiming at target BEFORE hitting (so TriggerBot doesn't see 0-tick entry)
        for (int i = 0; i < 20; i++) {
            int dyMult = rng.nextInt(5) - 2;
            int dpMult = (i % 2 == 0) ? 1 : -1;
            yaw = dyMult * sensStep;
            pitch = dpMult * sensStep;
            attacker.updateRotation(yaw, pitch);
            combat.onRotationTick(attacker, tracker, yaw, pitch, tM);
            tM += 50L;
            tN += 50_000_000L;
        }

        // Simulate 35 natural jittered clicks (80ms - 180ms) while target moves with 250ms ping lag
        for (int i = 0; i < 35; i++) {
            // Target server pos moves to z=4.5, NOT YET confirmed to client (only client-confirmed z=3.0 in TrackedEntity)
            target.setServerAbsolute(0.5, 64.0, 4.5);

            attacker.updateRotation(0.0f, (i % 2 == 0 ? 1 : -1) * sensStep);
            combat.onRotationTick(attacker, tracker, attacker.yaw(), attacker.pitch(), tM);
            // Alternate 1.8 order (swing -> attack) and 1.9-1.21.11 order (attack -> swing)
            boolean canceled;
            if (i % 2 == 0) {
                combat.onArmSwing(attacker, tM);
                canceled = combat.onAttackEntity(attacker, tracker, world, 101, tN, tM);
            } else {
                canceled = combat.onAttackEntity(attacker, tracker, world, 101, tN, tM);
                combat.onArmSwing(attacker, tM + 1L);
            }
            combat.onClientTickEnd(attacker, tM + 50L);
            assertFalse(canceled, "Legit player must never be mitigated");

            long clickGap = 85L + rng.nextInt(95);
            tM += clickGap;
            tN += clickGap * 1_000_000L;
        }

        // Legit Crystal-PvP (4 CPS, in FOV, no wall)
        CombatState cst = attacker.getOrCreateModuleState(ModuleId.COMBAT, CombatState::new);
        cst.holdingEndCrystal = true;
        for (int i = 0; i < 4; i++) {
            combat.onBlockPlacement(attacker, world, 0, 64, 3, tM);
            tM += 250L;
        }

        // Legit Bow shot (500ms draw)
        cst.holdingBow = true;
        cst.bowDrawStartMillis = tM;
        tM += 500L;
        combat.onBowRelease(attacker, tM);

        assertTrue(flags.isEmpty(), "Expected 0 flags for legit lag-compensated combat, got: " + flags);
    }

    @Test
    void testCombatCheatsDetectionAndMitigation() {
        MockCollisionWorld world = new MockCollisionWorld();
        world.fillFloor(-20, 20, 63, -20, 20, BlockShape.SOLID);
        // Stone wall at z=2 blocking line of sight to target at z=4
        for (int x = -3; x <= 3; x++) {
            for (int y = 64; y <= 67; y++) {
                world.set(x, y, 2, BlockShape.SOLID);
            }
        }

        long tN = 20_000_000_000L;
        long tM = 20_000L;

        // 1. Reach (4.5 blocks away)
        flags.clear();
        StridePlayer reacher = newPlayer("Reacher");
        reacher.updatePosition(0.5, 64.0, 0.5, true);
        reacher.updateRotation(0.0f, 0.0f);
        EntityTracker reachTracker = new EntityTracker();
        reachTracker.spawn(1, false, true, true, 0.3f, 1.8f, 0.5, 64.0, 5.2);
        for (int i = 0; i < 4; i++) {
            combat.onArmSwing(reacher, tM);
            combat.onAttackEntity(reacher, reachTracker, world, 1, tN, tM);
            tM += 100L;
            tN += 100_000_000L;
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("combat.reach")));
        // Mitigation must kick in after repeated combat flags
        assertTrue(mitigationService.getSuspicion(reacher, tM) >= 3.0);
        assertTrue(mitigationService.getDamageMultiplier(reacher, tM) < 1.0);

        // 2. Hitbox (within reach distance 2.2, aiming 40 deg away)
        flags.clear();
        StridePlayer hitboxer = newPlayer("Hitboxer");
        hitboxer.updatePosition(0.5, 64.0, 0.5, true);
        hitboxer.updateRotation(40.0f, 0.0f);
        EntityTracker hbTracker = new EntityTracker();
        hbTracker.spawn(2, false, true, true, 0.3f, 1.8f, 0.5, 64.0, 2.7);
        for (int i = 0; i < 4; i++) {
            combat.onArmSwing(hitboxer, tM);
            combat.onAttackEntity(hitboxer, hbTracker, null, 2, tN, tM);
            tM += 100L;
            tN += 100_000_000L;
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("combat.hitbox")));

        // 3. KillAura (out-of-FOV 130 deg + behind stone wall)
        flags.clear();
        StridePlayer killaura = newPlayer("AuraUser");
        killaura.updatePosition(0.5, 64.0, 0.5, true);
        killaura.updateRotation(130.0f, 0.0f);
        EntityTracker kaTracker = new EntityTracker();
        kaTracker.spawn(3, false, true, true, 0.3f, 1.8f, 0.5, 64.0, 4.0);
        for (int i = 0; i < 4; i++) {
            combat.onArmSwing(killaura, tM);
            combat.onAttackEntity(killaura, kaTracker, world, 3, tN, tM);
            tM += 100L;
            tN += 100_000_000L;
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("combat.killaura")));

        // 4. AutoClicker (robotic 50ms clicks -> 20 CPS with <1ms stddev)
        flags.clear();
        StridePlayer autoclicker = newPlayer("AutoClicker");
        for (int i = 0; i < 36; i++) {
            combat.onArmSwing(autoclicker, tM);
            tM += 50L;
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("combat.autoclicker")));

        // 5. Aim GCD / Linear smoother
        flags.clear();
        StridePlayer aimbot = newPlayer("AimBot");
        aimbot.getOrCreateModuleState(ModuleId.COMBAT, com.stride.anticheat.core.combat.CombatState::new).lastTargetHitMillis = tM;
        for (int i = 0; i < 38; i++) {
            aimbot.updateRotation(i * 2.5f, (i % 2 == 0 ? 0.314159f : -0.173205f));
            combat.onRotationTick(aimbot, null, aimbot.yaw(), aimbot.pitch(), tM);
            tM += 50L;
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("combat.aim")));

        // 6. NoSwing
        flags.clear();
        StridePlayer noSwing = newPlayer("NoSwing");
        for (int i = 0; i < 4; i++) {
            combat.onAttackEntity(noSwing, null, null, 99, tN, tM);
            tM += 200L;
            tN += 200_000_000L;
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("combat.noswing")));

        // 7. Criticals (mini-hop claiming !onGround)
        flags.clear();
        StridePlayer crits = newPlayer("Criticals");
        crits.updatePosition(0.5, 64.05, 0.5, false);
        MovementState crMs = crits.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
        crMs.setPosition(0.5, 64.0, 0.5, 0f, 0f, true);
        crMs.setPosition(0.5, 64.05, 0.5, 0f, 0f, false);
        crMs.airTicks = 1;
        for (int i = 0; i < 4; i++) {
            combat.onArmSwing(crits, tM);
            combat.onAttackEntity(crits, null, null, 99, tN, tM);
            tM += 100L;
            tN += 100_000_000L;
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("combat.criticals")));

        // 8. FastBow
        flags.clear();
        StridePlayer fastBow = newPlayer("FastBow");
        CombatState fbSt = fastBow.getOrCreateModuleState(ModuleId.COMBAT, CombatState::new);
        fbSt.holdingBow = true;
        for (int i = 0; i < 4; i++) {
            fbSt.bowDrawStartMillis = tM;
            tM += 40L;
            combat.onBowRelease(fastBow, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("combat.fastbow")));

        // 9. Backtrack (withholding transactions while hitting stale sample)
        flags.clear();
        StridePlayer backtrack = newPlayer("Backtrack");
        backtrack.updatePosition(0.5, 64.0, 0.5, true);
        backtrack.updateRotation(0.0f, 0.0f);
        for (int i = 0; i < 6; i++) {
            backtrack.transactions().sendTransaction(TransactionTracker.TransactionKind.ENTITY_POSITION, tN - 1_500_000_000L, null);
        }
        EntityTracker btTracker = new EntityTracker();
        btTracker.spawn(4, false, true, true, 0.3f, 1.8f, 0.5, 64.0, 2.5);
        TrackedEntity btEntity = btTracker.get(4);
        assertNotNull(btEntity);
        // Confirmed sample 0 and 1 are now 6 blocks away, while sample 2 is still at 2.5 blocks
        btEntity.confirmPosition(0.5, 64.0, 6.0, tN);
        btEntity.confirmPosition(0.5, 64.0, 6.2, tN + 50_000_000L);
        for (int i = 0; i < 4; i++) {
            combat.onArmSwing(backtrack, tM);
            combat.onAttackEntity(backtrack, btTracker, null, 4, tN, tM);
            tM += 100L;
            tN += 100_000_000L;
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("combat.backtrack")));

        // 10. CrystalAura & AnchorAura
        flags.clear();
        settings.applyMutation(new SettingsMutation.SetCheckMode("combat.crystalaura", CheckMode.ALERTS_ONLY, null), ActorContext.of("Test", "TEST"));
        settings.applyMutation(new SettingsMutation.SetCheckMode("combat.anchoraura", CheckMode.ALERTS_ONLY, null), ActorContext.of("Test", "TEST"));
        StridePlayer crystalCheater = newPlayer("CrystalAura");
        crystalCheater.updatePosition(0.5, 64.0, 0.5, true);
        crystalCheater.updateRotation(150.0f, 0.0f); // Looking completely away!
        CombatState ccSt = crystalCheater.getOrCreateModuleState(ModuleId.COMBAT, CombatState::new);
        ccSt.holdingEndCrystal = true;
        for (int i = 0; i < 5; i++) {
            combat.onBlockPlacement(crystalCheater, null, 0, 64, 3, tM);
            tM += 40L;
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("combat.crystalaura")));

        ccSt.holdingEndCrystal = false;
        for (int i = 0; i < 3; i++) {
            ccSt.holdingRespawnAnchor = true;
            ccSt.holdingGlowstone = false;
            combat.onBlockPlacement(crystalCheater, null, 0, 64, 3, tM);
            tM += 20L;
            ccSt.holdingRespawnAnchor = false;
            ccSt.holdingGlowstone = true;
            combat.onBlockPlacement(crystalCheater, null, 0, 64, 3, tM);
            tM += 20L;
            ccSt.holdingGlowstone = false;
            combat.onBlockPlacement(crystalCheater, null, 0, 64, 3, tM);
            tM += 100L;
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("combat.anchoraura")));
    }
}
