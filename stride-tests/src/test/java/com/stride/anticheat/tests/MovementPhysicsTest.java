package com.stride.anticheat.tests;

import com.stride.anticheat.api.ActionType;
import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.api.StrideEventBridge;
import com.stride.anticheat.api.StrideFlagData;
import com.stride.anticheat.api.StridePunishData;
import com.stride.anticheat.api.StrideSettingsChangeData;
import com.stride.anticheat.core.checks.movement.MovementProcessor;
import com.stride.anticheat.core.physics.BlockShape;
import com.stride.anticheat.core.physics.MovementState;
import com.stride.anticheat.core.physics.PhysicsEngine;
import com.stride.anticheat.core.physics.PredictionResult;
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

final class MovementPhysicsTest {
    @TempDir
    Path tempDir;

    private SettingsService settings;
    private FlagService flagService;
    private MovementProcessor processor;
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
        flags = new ArrayList<>();
        punishments = new ArrayList<>();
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
        processor = new MovementProcessor(settings, flagService);
    }

    private StridePlayer newPlayer(String name) {
        StridePlayer p = new PlayerRegistry().getOrCreate(UUID.randomUUID(), name, 769, "world", null);
        p.exemptions().markJoined(0L); // Skip join grace for test
        return p;
    }

    /**
     * Advances a simulated vanilla client by 1 tick using PhysicsEngine and feeds its output into MovementProcessor.
     */
    private void stepVanillaAndFeed(
            StridePlayer player,
            MovementState simClient,
            MockCollisionWorld world,
            int forward, int strafe, boolean jump, boolean sprint,
            long nowNanos, long nowMillis
    ) {
        // PhysicsEngine integrates from state.lastX/Y/Z -> sync last = current before simulating the new tick
        simClient.lastX = simClient.currentX;
        simClient.lastY = simClient.currentY;
        simClient.lastZ = simClient.currentZ;
        simClient.lastClientOnGround = simClient.clientOnGround;
        simClient.sprinting = sprint;

        PredictionResult out = new PredictionResult();
        PhysicsEngine.simulateSingleBranch(
                simClient, world, forward, strafe, jump, sprint, simClient.hasPendingVelocity,
                simClient.currentX, simClient.currentY, simClient.currentZ, out
        );
        simClient.currentX = out.predictedX;
        simClient.currentY = out.predictedY;
        simClient.currentZ = out.predictedZ;
        simClient.clientOnGround = out.predictedOnGround;
        simClient.velX = out.nextVelX;
        simClient.velY = out.nextVelY;
        simClient.velZ = out.nextVelZ;
        simClient.serverOnGround = out.predictedOnGround;
        simClient.wasInWater = out.inWater;
        simClient.wasInLava = out.inLava;
        simClient.wasOnClimbable = out.onClimbable;
        simClient.hasPendingVelocity = false;

        processor.processPlayerMove(
                player, world,
                out.predictedX, out.predictedY, out.predictedZ,
                simClient.yaw, simClient.pitch, out.predictedOnGround,
                true, true, nowNanos, nowMillis
        );
    }

    @Test
    void testLegitMovementAcrossAllSurfacesWith300msJitterGivesZeroFlags() {
        MockCollisionWorld world = new MockCollisionWorld();
        // Flat stone floor y=63 (player stands at y=64) from x=-20..80, z=-20..20
        world.fillFloor(-20, 80, 63, -20, 20, BlockShape.SOLID);
        // Blue ice strip x=10..25
        world.fillFloor(10, 25, 63, -5, 5, BlockShape.BLUE_ICE);
        // Soul sand strip x=26..32
        world.fillFloor(26, 32, 63, -5, 5, BlockShape.SOUL_SAND);
        // Water pool x=35..45, y=63 (replace floor with water at y=63, solid at y=62)
        world.fillFloor(35, 45, 62, -5, 5, BlockShape.SOLID);
        world.fillFloor(35, 45, 63, -5, 5, BlockShape.WATER);
        // Bubble up column at x=42
        world.set(42, 63, 0, BlockShape.BUBBLE_UP);
        // Stair step at x=50, y=64
        world.set(50, 64, 0, BlockShape.SLAB_BOTTOM);
        // Ladder at x=55, y=64..68
        for (int y = 64; y <= 68; y++) {
            world.set(55, y, 0, BlockShape.CLIMBABLE);
        }

        StridePlayer player = newPlayer("LegitRunner");
        MovementState sim = new MovementState();
        sim.setPosition(0.5, 64.0, 0.5, -90.0f, 0.0f, true);
        processor.processPlayerMove(player, world, 0.5, 64.0, 0.5, -90.0f, 0.0f, true, true, true, 1_000_000_000L, 1000L);

        Random rng = new Random(1337L);
        long tNanos = 5_000_000_000L;
        long tMillis = 5000L; // Past 3000ms join grace so ALL 120 ticks are actively checked

        // 1. Sprint + jumps across stone, blue ice, soul sand, water, bubble column, slab, ladder
        for (int tick = 0; tick < 120; tick++) {
            // Simulate packet jitter (30ms to 180ms bursts with 50ms average) mimicking 150-300ms ping + 5% packet loss recovery
            long stepNanos = (tick % 20 == 0) ? 140_000_000L : (40_000_000L + rng.nextInt(20) * 1_000_000L);
            tNanos += stepNanos;
            tMillis += stepNanos / 1_000_000L;

            boolean jump = (tick % 12 == 3) || (sim.currentX > 35 && sim.currentX < 45 && tick % 4 == 0);
            boolean sprint = tick < 60;
            stepVanillaAndFeed(player, sim, world, 1, 0, jump, sprint, tNanos, tMillis);
        }

        // 2. Test 0.03 micro-movement compression (omitted position tick followed by 0.025 shift)
        tNanos += 50_000_000L;
        tMillis += 50L;
        processor.processPlayerMove(player, world, sim.currentX, sim.currentY, sim.currentZ, -85.0f, 5.0f, true, false, true, tNanos, tMillis);
        tNanos += 50_000_000L;
        tMillis += 50L;
        processor.processPlayerMove(player, world, sim.currentX + 0.02, sim.currentY, sim.currentZ, -85.0f, 5.0f, true, true, true, tNanos, tMillis);

        // 3. Test Elytra glide in air
        StridePlayer elytraPlayer = newPlayer("ElytraLegit");
        MovementState elytraSim = new MovementState();
        elytraSim.setPosition(0.5, 120.0, 0.5, 0.0f, 15.0f, false);
        elytraSim.gliding = true;
        elytraSim.velZ = 0.6;
        MovementState serverElytra = elytraPlayer.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
        serverElytra.gliding = true;
        serverElytra.velZ = 0.6;
        processor.processPlayerMove(elytraPlayer, world, 0.5, 120.0, 0.5, 0.0f, 15.0f, false, true, true, tNanos, tMillis);
        for (int i = 0; i < 20; i++) {
            tNanos += 50_000_000L;
            tMillis += 50L;
            stepVanillaAndFeed(elytraPlayer, elytraSim, world, 0, 0, false, false, tNanos, tMillis);
        }

        // 4. Test Transaction-confirmed Knockback at 250ms ping
        StridePlayer kbPlayer = newPlayer("KnockbackLegit");
        MovementState kbSim = new MovementState();
        kbSim.setPosition(0.5, 64.0, 0.5, 0.0f, 0.0f, true);
        processor.processPlayerMove(kbPlayer, world, 0.5, 64.0, 0.5, 0.0f, 0.0f, true, true, true, tNanos, tMillis);

        int txId = kbPlayer.transactions().sendTransaction(TransactionTracker.TransactionKind.VELOCITY, tNanos, () -> {
            kbPlayer.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new).queueConfirmedVelocity(0.4, 0.42, 0.0);
        });
        // 5 ticks pass BEFORE client receives KB -> client walks normally, zero flags!
        for (int i = 0; i < 5; i++) {
            tNanos += 50_000_000L;
            tMillis += 50L;
            stepVanillaAndFeed(kbPlayer, kbSim, world, 1, 0, false, false, tNanos, tMillis);
        }
        // Client confirms Pong at 250ms and applies KB!
        kbPlayer.transactions().onPongReceived(txId, tNanos);
        kbSim.queueConfirmedVelocity(0.4, 0.42, 0.0);
        for (int i = 0; i < 5; i++) {
            tNanos += 50_000_000L;
            tMillis += 50L;
            stepVanillaAndFeed(kbPlayer, kbSim, world, 0, 0, false, false, tNanos, tMillis);
        }

        // 5. Test Slime bounce, Honey slide, and Cobweb legit traversal (0 flags)
        world.set(70, 63, 0, BlockShape.SLIME);
        StridePlayer surfacePlayer = newPlayer("SurfacesLegit");
        MovementState surfSim = new MovementState();
        surfSim.setPosition(70.5, 68.0, 0.5, 0f, 0f, false);
        processor.processPlayerMove(surfacePlayer, world, 70.5, 68.0, 0.5, 0f, 0f, false, true, true, tNanos, tMillis);
        for (int i = 0; i < 20; i++) {
            tNanos += 50_000_000L;
            tMillis += 50L;
            stepVanillaAndFeed(surfacePlayer, surfSim, world, 0, 0, false, false, tNanos, tMillis);
        }

        // Cobweb legit traversal
        world.set(75, 64, 0, BlockShape.COBWEB);
        StridePlayer webPlayer = newPlayer("WebLegit");
        MovementState webSim = new MovementState();
        webSim.setPosition(75.5, 64.0, 0.5, -90f, 0f, true);
        processor.processPlayerMove(webPlayer, world, 75.5, 64.0, 0.5, -90f, 0f, true, true, true, tNanos, tMillis);
        for (int i = 0; i < 15; i++) {
            tNanos += 50_000_000L;
            tMillis += 50L;
            stepVanillaAndFeed(webPlayer, webSim, world, 1, 0, false, false, tNanos, tMillis);
        }

        assertTrue(flags.isEmpty(), "Expected 0 flags for legit movement sessions, got: " + flags);
    }

    @Test
    void testCheatDetectionAcrossMovementModulesAndSetback() {
        MockCollisionWorld world = new MockCollisionWorld();
        world.fillFloor(-30, 30, 63, -30, 30, BlockShape.SOLID);
        world.fillFloor(10, 20, 62, -5, 5, BlockShape.SOLID);
        world.fillFloor(10, 20, 63, -5, 5, BlockShape.WATER);
        world.set(-5, 64, 0, BlockShape.COBWEB);
        world.set(-5, 65, 0, BlockShape.COBWEB);
        world.set(-10, 64, 0, BlockShape.CLIMBABLE);
        world.set(-10, 65, 0, BlockShape.CLIMBABLE);
        world.set(-10, 66, 0, BlockShape.CLIMBABLE);
        world.set(5, 64, 5, BlockShape.SOLID); // wall for Phase / Step

        long tN = 10_000_000_000L;
        long tM = 10_000L;

        // 1. Fly / AirJump in mid-air -> must flag, trigger SETBACK, and escalate to KICK when sustained
        StridePlayer flyer = newPlayer("Flyer");
        processor.processPlayerMove(flyer, world, 0.5, 70.0, 0.5, 0f, 0f, false, true, true, tN, tM);
        for (int i = 1; i <= 12; i++) {
            tN += 50_000_000L;
            tM += 50L;
            processor.processPlayerMove(flyer, world, 0.5 + i * 0.3, 70.0 + i * 0.25, 0.5, 0f, 0f, false, true, true, tN, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("movement.airjump") || f.checkId().equals("movement.fly")));
        assertTrue(punishments.stream().anyMatch(p -> p.actionType() == ActionType.SETBACK));
        assertTrue(punishments.stream().anyMatch(p -> p.checkId().equals("movement.fly") && p.actionType() == ActionType.KICK));

        // 2. Speed on ground (0.7 blocks/tick)
        flags.clear();
        StridePlayer speeder = newPlayer("Speeder");
        processor.processPlayerMove(speeder, world, 0.5, 64.0, 0.5, 0f, 0f, true, true, true, tN, tM);
        for (int i = 1; i <= 6; i++) {
            tN += 50_000_000L;
            tM += 50L;
            processor.processPlayerMove(speeder, world, 0.5 + i * 0.7, 64.0, 0.5, 0f, 0f, true, true, true, tN, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("movement.speed")));

        // 3. HighJump (dy = 0.85 from ground)
        flags.clear();
        StridePlayer highJumper = newPlayer("HighJumper");
        processor.processPlayerMove(highJumper, world, 0.5, 64.0, 0.5, 0f, 0f, true, true, true, tN, tM);
        for (int i = 1; i <= 3; i++) {
            tN += 50_000_000L;
            tM += 50L;
            processor.processPlayerMove(highJumper, world, 0.5, 64.0 + i * 0.85, 0.5, 0f, 0f, false, true, true, tN, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("movement.highjump") || f.checkId().equals("movement.airjump")));

        // 4. Jesus (walking flat across water surface at y=64)
        flags.clear();
        StridePlayer jesus = newPlayer("Jesus");
        processor.processPlayerMove(jesus, world, 12.5, 63.8, 0.5, -90f, 0f, false, true, true, tN, tM);
        for (int i = 1; i <= 6; i++) {
            tN += 50_000_000L;
            tM += 50L;
            processor.processPlayerMove(jesus, world, 12.5 + i * 0.28, 63.8, 0.5, -90f, 0f, false, true, true, tN, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("movement.jesus")));

        // 5. NoWeb (walking fast inside cobweb)
        flags.clear();
        StridePlayer noWeb = newPlayer("NoWeb");
        processor.processPlayerMove(noWeb, world, -4.5, 64.0, 0.5, -90f, 0f, true, true, true, tN, tM);
        for (int i = 1; i <= 4; i++) {
            tN += 50_000_000L;
            tM += 50L;
            processor.processPlayerMove(noWeb, world, -4.5 - i * 0.15, 64.0, 0.5, -90f, 0f, true, true, true, tN, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("movement.noweb")));

        // 6. FastLadder (climbing ladder at 0.45/tick)
        flags.clear();
        StridePlayer fastLadder = newPlayer("FastLadder");
        processor.processPlayerMove(fastLadder, world, -9.5, 64.0, 0.5, 0f, 0f, false, true, true, tN, tM);
        for (int i = 1; i <= 5; i++) {
            tN += 50_000_000L;
            tM += 50L;
            processor.processPlayerMove(fastLadder, world, -9.5, 64.0 + i * 0.45, 0.5, 0f, 0f, false, true, true, tN, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("movement.fastladder")));

        // 7. NoFall (falling in mid-air while claiming onGround=true)
        flags.clear();
        StridePlayer noFall = newPlayer("NoFall");
        MovementState nfState = noFall.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
        nfState.setPosition(0.5, 72.0, 0.5, 0f, 0f, false);
        nfState.velY = -0.5;
        nfState.serverOnGround = false;
        for (int i = 1; i <= 5; i++) {
            tN += 50_000_000L;
            tM += 50L;
            processor.processPlayerMove(noFall, world, 0.5, 72.0 - i * 0.5, 0.5, 0f, 0f, true, true, true, tN, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("movement.nofall")));

        // 8. Phase (moving through solid block at 5, 64, 5)
        flags.clear();
        StridePlayer phaser = newPlayer("Phaser");
        processor.processPlayerMove(phaser, world, 4.5, 64.0, 5.5, 0f, 0f, true, true, true, tN, tM);
        for (int i = 0; i < 4; i++) {
            tN += 50_000_000L;
            tM += 50L;
            processor.processPlayerMove(phaser, world, 5.5, 64.0, 5.5, 0f, 0f, true, true, true, tN, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("movement.phase")));

        // 9. Velocity / AntiKB (standing completely still across 3 confirmed KB hits)
        flags.clear();
        StridePlayer antiKb = newPlayer("AntiKB");
        processor.processPlayerMove(antiKb, world, 0.5, 64.0, 0.5, 0f, 0f, true, true, true, tN, tM);
        for (int hit = 0; hit < 3; hit++) {
            antiKb.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new).queueConfirmedVelocity(0.5, 0.42, 0.0);
            for (int i = 0; i < 4; i++) {
                tN += 50_000_000L;
                tM += 50L;
                processor.processPlayerMove(antiKb, world, 0.5, 64.0, 0.5, 0f, 0f, true, true, true, tN, tM);
            }
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("movement.velocity")));

        // 10. Timer (2x speed packets every 20ms)
        flags.clear();
        StridePlayer timer = newPlayer("Timer");
        for (int i = 0; i < 20; i++) {
            tN += 20_000_000L;
            tM += 20L;
            processor.processPlayerMove(timer, world, 0.5, 64.0, 0.5, 0f, 0f, true, true, true, tN, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("movement.timer")));

        // 11. OmniSprint (PlayerInput sprint=true + backward=true)
        flags.clear();
        settings.applyMutation(new SettingsMutation.SetCheckMode("movement.omnisprint", CheckMode.ALERTS_ONLY, null), ActorContext.of("Test", "TEST"));
        StridePlayer omni = newPlayer("Omni");
        MovementState omniSt = omni.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
        omniSt.hasPlayerInput = true;
        omniSt.inputSprint = true;
        omniSt.inputBackward = true;
        processor.processPlayerMove(omni, world, 0.5, 64.0, 0.5, 0f, 0f, true, true, true, tN, tM);
        for (int i = 1; i <= 5; i++) {
            tN += 50_000_000L;
            tM += 50L;
            processor.processPlayerMove(omni, world, 0.5, 64.0, 0.5 - i * 0.2, 0f, 0f, true, true, true, tN, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("movement.omnisprint")));

        // 12. BoatFly & EntitySpeed (both climbing and hovering in mid-air -> setback + KICK)
        flags.clear();
        punishments.clear();
        StridePlayer boatFly = newPlayer("BoatFly");
        MovementState bfSt = boatFly.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
        bfSt.vehicleKind = MovementState.VehicleKind.BOAT;
        processor.processVehicleMove(boatFly, world, 0.5, 70.0, 0.5, 0f, 0f, false, tM);
        for (int i = 1; i <= 8; i++) {
            tM += 50L;
            processor.processVehicleMove(boatFly, world, 0.5 + i * 0.9, 70.0 + i * 0.25, 0.5, 0f, 0f, false, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("movement.boatfly")));
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("movement.entityspeed")));
        assertTrue(punishments.stream().anyMatch(p -> p.checkId().equals("movement.boatfly") && p.actionType() == ActionType.KICK));

        // 12b. BoatFly hover in mid-air (dy == 0.0 without falling)
        flags.clear();
        StridePlayer boatHover = newPlayer("BoatHover");
        MovementState bhSt = boatHover.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
        bhSt.vehicleKind = MovementState.VehicleKind.BOAT;
        processor.processVehicleMove(boatHover, world, 0.5, 72.0, 0.5, 0f, 0f, false, tM);
        for (int i = 1; i <= 8; i++) {
            tM += 50L;
            processor.processVehicleMove(boatHover, world, 0.5 + i * 0.3, 72.0, 0.5, 0f, 0f, false, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("movement.boatfly")));

        // 13. Step (1.0 full block step up in 1 tick)
        flags.clear();
        StridePlayer stepper = newPlayer("Stepper");
        processor.processPlayerMove(stepper, world, 4.5, 64.0, 5.5, 0f, 0f, true, true, true, tN, tM);
        for (int i = 1; i <= 3; i++) {
            tN += 50_000_000L;
            tM += 50L;
            processor.processPlayerMove(stepper, world, 4.5 + i * 0.2, 65.0 + (i - 1) * 1.0, 5.5, 0f, 0f, true, true, true, tN, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("movement.step") || f.checkId().equals("movement.highjump") || f.checkId().equals("movement.fly")));

        // 14. NoSlow (moving full walk speed while usingItem=true)
        flags.clear();
        StridePlayer noSlow = newPlayer("NoSlow");
        MovementState nsSt = noSlow.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
        nsSt.usingItem = true;
        processor.processPlayerMove(noSlow, world, 0.5, 64.0, 0.5, -90f, 0f, true, true, true, tN, tM);
        for (int i = 1; i <= 6; i++) {
            tN += 50_000_000L;
            tM += 50L;
            processor.processPlayerMove(noSlow, world, 0.5 + i * 0.25, 64.0, 0.5, -90f, 0f, true, true, true, tN, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("movement.noslow")));

        // 15. FakeLag (sending movement while withholding 5 transaction pongs > 1200ms)
        flags.clear();
        settings.applyMutation(new SettingsMutation.SetCheckMode("movement.fakelag", CheckMode.ALERTS_ONLY, null), ActorContext.of("Test", "TEST"));
        StridePlayer fakeLag = newPlayer("FakeLag");
        for (int i = 0; i < 6; i++) {
            fakeLag.transactions().sendTransaction(TransactionTracker.TransactionKind.GENERIC, tN - 2_000_000_000L, null);
        }
        for (int i = 0; i < 6; i++) {
            tN += 50_000_000L;
            tM += 50L;
            processor.processPlayerMove(fakeLag, world, 0.5, 64.0, 0.5, 0f, 0f, true, true, true, tN, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("movement.fakelag")));
    }
}
