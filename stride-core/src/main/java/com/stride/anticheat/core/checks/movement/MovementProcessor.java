package com.stride.anticheat.core.checks.movement;

import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.core.physics.BlockKind;
import com.stride.anticheat.core.physics.BlockShape;
import com.stride.anticheat.core.physics.CollisionResult;
import com.stride.anticheat.core.physics.CollisionWorld;
import com.stride.anticheat.core.physics.MovementState;
import com.stride.anticheat.core.physics.PhysicsEngine;
import com.stride.anticheat.core.physics.PredictionResult;
import com.stride.anticheat.core.physics.PredictionSolver;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.settings.CheckConfig;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.violations.FlagService;

/**
 * Prediction-driven movement check orchestrator.
 * Runs vanilla 1.21.4 physics simulation once per tick and classifies unexplainable residuals
 * into specific checks without threshold-based speed heuristics.
 */
public final class MovementProcessor {
    private static final double DEFAULT_EPSILON = 0.0035;
    private static final double POSITION_OMIT_COMPRESSION = 0.03;
    private static final long TICK_NANOS = 50_000_000L;

    private final SettingsService settingsService;
    private final FlagService flagService;

    public MovementProcessor(SettingsService settingsService, FlagService flagService) {
        this.settingsService = settingsService;
        this.flagService = flagService;
    }

    public void processPlayerMove(
            StridePlayer player,
            CollisionWorld world,
            double x, double y, double z,
            float yaw, float pitch,
            boolean onGround,
            boolean hasPosition,
            boolean hasRotation,
            long nowNanos,
            long nowMillis
    ) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.MOVEMENT, player.worldName())) {
            return;
        }
        if (player.exemptions().isExempt(snap.exemptions(), nowMillis)) {
            MovementState st = player.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
            st.setPosition(x, y, z, yaw, pitch, onGround);
            st.velX = st.currentX - st.lastX;
            st.velY = st.currentY - st.lastY;
            st.velZ = st.currentZ - st.lastZ;
            st.serverOnGround = onGround;
            st.wasExemptLastTick = true;
            if (onGround || !st.hasSafePosition) {
                st.markSafePosition(x, y, z, yaw, pitch);
            }
            st.lastFlyingPacketNanos = nowNanos;
            st.lastMovementPacketMillis = nowMillis;
            st.timerBalanceNanos = 0L;
            return;
        }

        MovementState state = player.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);

        // 1. Timer balance & Blink / FakeLag checks
        checkTimerAndLag(player, state, nowNanos, nowMillis);

        if (!state.initialized) {
            state.setPosition(x, y, z, yaw, pitch, onGround);
            state.lastPacketHadPosition = hasPosition;
            return;
        }

        // Wait for teleport confirmation without penalizing pre-teleport buffered packets
        if (player.isAwaitingTeleportConfirm()) {
            state.lastPacketHadPosition = hasPosition;
            return;
        }

        double targetX = hasPosition ? x : state.currentX;
        double targetY = hasPosition ? y : state.currentY;
        double targetZ = hasPosition ? z : state.currentZ;
        float targetYaw = hasRotation ? yaw : state.yaw;
        float targetPitch = hasRotation ? pitch : state.pitch;

        state.setPosition(targetX, targetY, targetZ, targetYaw, targetPitch, onGround);

        // 2. If position was omitted (rotation-only / heartbeat flying packet), decay velocity cleanly and keep state
        if (!hasPosition) {
            double drag = onGround ? 0.546 : 0.91;
            state.velX *= drag;
            state.velZ *= drag;
            if (Math.abs(state.velX) < 0.003) state.velX = 0.0;
            if (Math.abs(state.velZ) < 0.003) state.velZ = 0.0;
            state.velY = onGround ? 0.0 : (state.velY - state.gravity) * 0.98;
            state.lastPacketHadPosition = false;
            state.postOmitGraceTicks = 2;
            state.consecutiveZeroMoveTicks++;
            return;
        }

        double epsilon = resolveEpsilon(snap, player.worldName());
        // If previous tick omitted position, vanilla 0.03 micro-movement compression allows up to 0.03 uncertainty
        double effectiveTol = state.lastPacketHadPosition ? epsilon : Math.max(epsilon, POSITION_OMIT_COMPRESSION + epsilon);
        if (state.postOmitGraceTicks > 0) {
            effectiveTol = Math.max(effectiveTol, 0.025);
            state.postOmitGraceTicks--;
        }
        state.scratchEntityBox.setPlayerAt(targetX, targetY, targetZ, PhysicsEngine.PLAYER_HALF_WIDTH, PhysicsEngine.STANDING_HEIGHT);
        state.scratchCollision.reset();
        world.inspectEnvironment(state.scratchEntityBox, state.scratchCollision);
        if (state.wasInWater != state.scratchCollision.inWater) {
            state.fluidTransitionGraceTicks = 2;
        }
        if (state.scratchCollision.inFlowingWater) {
            effectiveTol = Math.max(effectiveTol, 0.025);
        }
        if (state.fluidTransitionGraceTicks > 0) {
            effectiveTol = Math.max(effectiveTol, 0.035);
            state.fluidTransitionGraceTicks--;
        }
        if (world.hasNearbyEntityPush(targetX - 0.5, targetY, targetZ - 0.5, targetX + 0.5, targetY + 1.8, targetZ + 0.5)) {
            effectiveTol = Math.max(effectiveTol, 0.15);
        }
        if (world.hasNearbyPistonActivity((int) Math.floor(targetX), (int) Math.floor(targetY), (int) Math.floor(targetZ))) {
            effectiveTol = Math.max(effectiveTol, 1.05);
        }

        // 3. Solve best vanilla physics branch
        PredictionResult best = PredictionSolver.solveBestBranch(state, world, targetX, targetY, targetZ, effectiveTol);
        double error = Math.sqrt(best.errorSq);

        // 4. Independent checks that inspect input/ground consistency even when position error is small
        checkOmniSprint(player, state, best);
        checkNoFall(player, state, world);
        checkPhase(player, state, world, targetX, targetY, targetZ);

        // 5. Evaluate prediction mismatch (skip flag on first tick leaving exemption so momentum resyncs cleanly)
        if (state.wasExemptLastTick) {
            state.wasExemptLastTick = false;
            double dx = targetX - state.lastX;
            double dy = targetY - state.lastY;
            double dz = targetZ - state.lastZ;
            state.scratchEntityBox.setPlayerAt(targetX, targetY, targetZ, PhysicsEngine.PLAYER_HALF_WIDTH, PhysicsEngine.STANDING_HEIGHT);
            state.scratchCollision.reset();
            world.inspectEnvironment(state.scratchEntityBox, state.scratchCollision);
            double drag = onGround ? state.scratchCollision.groundFriction * 0.91 : 0.91;
            state.velX = dx * drag;
            state.velY = onGround ? 0.0 : (dy - state.gravity) * 0.98;
            state.velZ = dz * drag;
            state.serverOnGround = onGround;
            state.wasInWater = state.scratchCollision.inWater;
            state.wasInLava = state.scratchCollision.inLava;
            state.wasOnClimbable = state.scratchCollision.onClimbable;
        } else if (error > effectiveTol) {
            classifyAndFlagPredictionMismatch(player, state, best, error, effectiveTol);
            // Resync predicted velocity to observed displacement capped conservatively if alert-only
            state.velX = best.nextVelX;
            state.velY = best.nextVelY;
            state.velZ = best.nextVelZ;
            state.serverOnGround = best.predictedOnGround;
            state.wasInWater = best.inWater;
            state.wasInLava = best.inLava;
            state.wasOnClimbable = best.onClimbable;
            if (!best.predictedOnGround && !state.clientOnGround) {
                state.airTicks++;
                state.groundTicks = 0;
            }
        } else {
            // Legitimate tick: advance velocity from best branch, reward buffers, update safe pos
            state.velX = best.nextVelX;
            state.velY = best.nextVelY;
            state.velZ = best.nextVelZ;
            state.serverOnGround = best.predictedOnGround;
            state.wasInWater = best.inWater;
            state.wasInLava = best.inLava;
            state.wasOnClimbable = best.onClimbable;
            if (best.consumedPendingVelocity) {
                state.hasPendingVelocity = false;
                state.pendingVelocityTicksRemaining = 0;
            }
            if (best.predictedOnGround) {
                state.groundTicks++;
                state.airTicks = 0;
                state.markSafePosition(targetX, targetY, targetZ, targetYaw, targetPitch);
            } else {
                state.airTicks++;
                state.groundTicks = 0;
            }
            rewardMovementChecks(player);
        }

        if (state.hasPendingVelocity) {
            state.pendingVelocityTicksRemaining--;
            if (state.pendingVelocityTicksRemaining <= 0) {
                // Pending knockback was never applied by client -> Velocity / AntiKB!
                flagService.flag(
                        player,
                        "movement.velocity",
                        1.0,
                        1.0,
                        String.format("ignored KB (%.3f, %.3f, %.3f)", state.pendingVelX, state.pendingVelY, state.pendingVelZ)
                );
                state.hasPendingVelocity = false;
            }
        }

        if (state.fireworkBoostTicks > 0) state.fireworkBoostTicks--;
        if (state.riptideTicks > 0) state.riptideTicks--;
        state.lastPacketHadPosition = true;
        state.consecutiveZeroMoveTicks = 0;
    }

    public void processVehicleMove(
            StridePlayer player,
            CollisionWorld world,
            double x, double y, double z,
            float yaw, float pitch,
            boolean onGround,
            long nowMillis
    ) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.MOVEMENT, player.worldName())) {
            return;
        }
        if (player.exemptions().isExempt(snap.exemptions(), nowMillis)) {
            return;
        }
        MovementState state = player.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
        if (!state.initialized) {
            state.setPosition(x, y, z, yaw, pitch, onGround);
            return;
        }

        double dx = x - state.currentX;
        double dy = y - state.currentY;
        double dz = z - state.currentZ;
        double horiz = Math.hypot(dx, dz);

        state.scratchEntityBox.setPlayerAt(x, y, z, 0.7, 0.6);
        CollisionResult env = state.scratchCollision;
        env.reset();
        world.inspectEnvironment(state.scratchEntityBox, env);

        if (state.vehicleKind == MovementState.VehicleKind.BOAT) {
            // Boats cannot hover or climb upward when unsupported and not in water
            BlockShape below = world.getBlock((int) Math.floor(x), (int) Math.floor(y - 0.1), (int) Math.floor(z));
            BlockShape below2 = world.getBlock((int) Math.floor(x), (int) Math.floor(y - 0.55), (int) Math.floor(z));
            boolean supported = env.inWater || env.inLava || below.isSolid() || below.isWater() || below2.isSolid() || below2.isWater();
            if (supported) {
                state.vehicleAirTicks = 0;
                state.markSafePosition(x, y, z, yaw, pitch);
                flagService.rewardLegitTick(player, "movement.boatfly");
            } else {
                state.vehicleAirTicks++;
                if (dy > 0.02) {
                    double severity = dy > 0.15 ? 2.5 : 1.75;
                    flagService.flag(player, "movement.boatfly", severity, severity,
                            String.format("dy=%.4f air boat (airTicks=%d)", dy, state.vehicleAirTicks));
                } else if (state.vehicleAirTicks >= 4 && dy > -0.04 && dy >= state.vehicleVelY - 0.015) {
                    flagService.flag(player, "movement.boatfly", 1.5, 1.5,
                            String.format("hover dy=%.4f prev=%.4f (airTicks=%d)", dy, state.vehicleVelY, state.vehicleAirTicks));
                }
            }
            double maxBoatHoriz = (below.kind() == BlockKind.ICE || below.kind() == BlockKind.BLUE_ICE
                    || below2.kind() == BlockKind.ICE || below2.kind() == BlockKind.BLUE_ICE) ? 1.8 : 0.48;
            if (horiz > maxBoatHoriz) {
                double hSeverity = horiz > maxBoatHoriz * 1.8 ? 2.0 : 1.25;
                flagService.flag(player, "movement.entityspeed", hSeverity, hSeverity, String.format("boat horiz=%.3f > %.3f", horiz, maxBoatHoriz));
            } else {
                flagService.rewardLegitTick(player, "movement.entityspeed");
            }
        } else if (state.vehicleKind != MovementState.VehicleKind.NONE) {
            BlockShape below = world.getBlock((int) Math.floor(x), (int) Math.floor(y - 0.2), (int) Math.floor(z));
            if (!below.isSolid() && !env.inWater && dy > state.vehicleJumpAttr + 0.15 && state.vehicleVelY <= 0.0) {
                flagService.flag(player, "movement.entityfly", 1.0, 1.0, String.format("dy=%.4f entity fly", dy));
            } else {
                flagService.rewardLegitTick(player, "movement.entityfly");
            }
            double maxEntityHoriz = Math.max(0.55, state.vehicleSpeedAttr * 2.6 + 0.15);
            if (horiz > maxEntityHoriz) {
                flagService.flag(player, "movement.entityspeed", 1.0, 1.0, String.format("entity horiz=%.3f > %.3f", horiz, maxEntityHoriz));
            } else {
                flagService.rewardLegitTick(player, "movement.entityspeed");
            }
        }

        state.vehicleVelX = dx;
        state.vehicleVelY = dy;
        state.vehicleVelZ = dz;
        state.setPosition(x, y, z, yaw, pitch, onGround);
    }

    private void checkTimerAndLag(StridePlayer player, MovementState state, long nowNanos, long nowMillis) {
        if (state.lastFlyingPacketNanos > 0L) {
            long delta = nowNanos - state.lastFlyingPacketNanos;
            // Accumulate timer balance: client gains +50ms per real 50ms, loses `delta` per packet.
            // Negative balance beyond -150ms (3+ ticks ahead) flags Timer; generous +1000ms cap absorbs 300ms lag bursts.
            state.timerBalanceNanos = Math.min(1_000_000_000L, state.timerBalanceNanos + delta - TICK_NANOS);
            if (state.timerBalanceNanos < -150_000_000L) {
                double aheadTicks = Math.abs(state.timerBalanceNanos) / (double) TICK_NANOS;
                flagService.flag(player, "movement.timer", 1.0, 0.75, String.format("balance=-%.2f ticks", aheadTicks));
                state.timerBalanceNanos = -50_000_000L;
            } else if (state.timerBalanceNanos >= 0L) {
                flagService.rewardLegitTick(player, "movement.timer");
            }
        }
        state.lastFlyingPacketNanos = nowNanos;

        // Blink: prolonged silence (> 1200ms) followed by burst/teleport jump
        if (state.lastMovementPacketMillis > 0L) {
            long gapMs = nowMillis - state.lastMovementPacketMillis;
            if (gapMs > 1200L && state.initialized) {
                flagService.flag(player, "movement.blink", 1.0, 0.5, "silenceGap=" + gapMs + "ms");
            } else {
                flagService.rewardLegitTick(player, "movement.blink");
            }
        }
        state.lastMovementPacketMillis = nowMillis;

        // FakeLag: player keeps sending movement packets while withholding Transaction Pongs far beyond RTT
        long oldestTxAgeMs = player.transactions().getOldestPendingAgeMs(nowNanos);
        long smoothedRtt = Math.max(100L, player.transactions().getSmoothedRttMs());
        if (player.transactions().getPendingCount() >= 4 && oldestTxAgeMs > Math.max(900L, smoothedRtt * 3L)) {
            flagService.flag(
                    player,
                    "movement.fakelag",
                    1.0,
                    0.5,
                    "pendingTx=" + player.transactions().getPendingCount() + ", oldest=" + oldestTxAgeMs + "ms"
            );
        } else {
            flagService.rewardLegitTick(player, "movement.fakelag");
        }
    }

    private void checkOmniSprint(StridePlayer player, MovementState state, PredictionResult best) {
        if (state.hasPlayerInput) {
            if (state.inputSprint && !state.inputForward && (state.inputBackward || state.inputLeft || state.inputRight)) {
                flagService.flag(player, "movement.omnisprint", 1.0, 1.0, "sprint input without forward key");
            } else {
                flagService.rewardLegitTick(player, "movement.omnisprint");
            }
        } else if (state.sprinting && best.chosenForward <= 0 && (best.chosenStrafe != 0 || best.chosenForward < 0)
                && (best.nextVelX * best.nextVelX + best.nextVelZ * best.nextVelZ) > 0.02) {
            flagService.flag(player, "movement.omnisprint", 1.0, 0.75, "sprinting backward/sideways");
        } else {
            flagService.rewardLegitTick(player, "movement.omnisprint");
        }
    }

    private void checkNoFall(StridePlayer player, MovementState state, CollisionWorld world) {
        if (state.clientOnGround && !state.serverOnGround && state.velY < -0.15) {
            state.scratchEntityBox.setPlayerAt(state.currentX, state.currentY - 0.1, state.currentZ, PhysicsEngine.PLAYER_HALF_WIDTH, 0.2);
            CollisionResult check = state.scratchCollision;
            check.reset();
            world.inspectEnvironment(state.scratchEntityBox, check);
            BlockShape below = world.getBlock((int) Math.floor(state.currentX), (int) Math.floor(state.currentY - 0.25), (int) Math.floor(state.currentZ));
            if (!below.isSolid() && !check.inWater && !check.onClimbable && !check.inCobweb) {
                flagService.flag(player, "movement.nofall", 1.0, 1.0, String.format("spoofed onGround=true at vy=%.3f", state.velY));
                return;
            }
        }
        flagService.rewardLegitTick(player, "movement.nofall");
    }

    private void checkPhase(StridePlayer player, MovementState state, CollisionWorld world, double x, double y, double z) {
        // Sample inner core of player's bounding box (shrunk by 0.05 to avoid slab/corner rounding noise)
        double r = PhysicsEngine.PLAYER_HALF_WIDTH - 0.05;
        int minBx = (int) Math.floor(x - r);
        int maxBx = (int) Math.floor(x + r);
        int minBy = (int) Math.floor(y + 0.05);
        int maxBy = (int) Math.floor(y + (state.sneaking ? 1.4 : 1.7));
        int minBz = (int) Math.floor(z - r);
        int maxBz = (int) Math.floor(z + r);

        for (int bx = minBx; bx <= maxBx; bx++) {
            for (int by = minBy; by <= maxBy; by++) {
                for (int bz = minBz; bz <= maxBz; bz++) {
                    BlockShape shape = world.getBlock(bx, by, bz);
                    if (shape.kind() == BlockKind.SOLID) {
                        flagService.flag(player, "movement.phase", 1.0, 1.0, "inside solid block at " + bx + "," + by + "," + bz);
                        return;
                    }
                }
            }
        }
        flagService.rewardLegitTick(player, "movement.phase");
    }

    private void classifyAndFlagPredictionMismatch(
            StridePlayer player,
            MovementState state,
            PredictionResult best,
            double totalError,
            double tol
    ) {
        double dx = state.currentX - state.lastX;
        double dy = state.currentY - state.lastY;
        double dz = state.currentZ - state.lastZ;
        double horizErr = Math.hypot(best.errorX, best.errorZ);
        double absYErr = Math.abs(best.errorY);

        String checkId;
        if (state.gliding) {
            checkId = "movement.elytrafly";
        } else if (best.inCobweb && (horizErr > tol || absYErr > tol)) {
            checkId = "movement.noweb";
        } else if (best.onClimbable && best.errorY > tol) {
            checkId = "movement.fastladder";
        } else if (state.usingItem && horizErr > tol && absYErr <= tol) {
            checkId = "movement.noslow";
        } else if ((best.inWater || best.inLava || state.wasInWater || state.wasInLava) && best.errorY > tol && Math.abs(dy) < 0.03 && !state.sneaking) {
            checkId = "movement.jesus";
        } else if (best.errorY > tol) {
            if (!state.serverOnGround && !state.lastClientOnGround && dy > 0.0) {
                if (best.horizontalCollision) {
                    checkId = "movement.spider";
                } else if (state.airTicks >= 2) {
                    checkId = "movement.fly";
                } else {
                    checkId = "movement.airjump";
                }
            } else if (dy > state.stepHeight && best.predictedOnGround && Math.abs(best.nextVelY) < 0.1) {
                checkId = "movement.step";
            } else if (dy > 0.43) {
                checkId = "movement.highjump";
            } else {
                checkId = "movement.fly";
            }
        } else if (absYErr > tol) {
            checkId = "movement.fly";
        } else if (horizErr > tol) {
            if (!state.serverOnGround && dy > 0.05 && Math.hypot(dx, dz) > 0.35) {
                checkId = "movement.longjump";
            } else if (!state.serverOnGround && best.errorX * best.nextVelX + best.errorZ * best.nextVelZ < -0.005) {
                checkId = "movement.strafe";
            } else {
                checkId = "movement.speed";
            }
        } else {
            checkId = "movement.speed";
        }

        double severity = totalError > 0.35 ? 2.5 : (totalError > 0.12 ? 1.75 : (totalError > 0.025 ? 1.0 : 0.5));
        String details = String.format(
                "err=%.4f (dx=%.4f, dy=%.4f, dz=%.4f) tol=%.4f [srvG=%s cliG=%s mv=(%.3f,%.3f,%.3f) vel=(%.3f,%.3f,%.3f) in=(%d,%d,j=%s,sp=%s)]",
                totalError, best.errorX, best.errorY, best.errorZ, tol,
                state.serverOnGround, state.lastClientOnGround,
                dx, dy, dz, state.velX, state.velY, state.velZ,
                best.chosenForward, best.chosenStrafe, best.chosenJump, best.chosenSprint
        );
        flagService.flag(player, checkId, severity, severity, details);
    }

    private void rewardMovementChecks(StridePlayer player) {
        flagService.rewardLegitTick(player, "movement.fly");
        flagService.rewardLegitTick(player, "movement.elytrafly");
        flagService.rewardLegitTick(player, "movement.speed");
        flagService.rewardLegitTick(player, "movement.strafe");
        flagService.rewardLegitTick(player, "movement.highjump");
        flagService.rewardLegitTick(player, "movement.longjump");
        flagService.rewardLegitTick(player, "movement.airjump");
        flagService.rewardLegitTick(player, "movement.spider");
        flagService.rewardLegitTick(player, "movement.step");
        flagService.rewardLegitTick(player, "movement.jesus");
        flagService.rewardLegitTick(player, "movement.noslow");
        flagService.rewardLegitTick(player, "movement.noweb");
        flagService.rewardLegitTick(player, "movement.fastladder");
    }

    private static double resolveEpsilon(StrideSettingsSnapshot snap, String worldName) {
        CheckConfig flyCfg = snap.effectiveCheck("movement.fly", worldName);
        return flyCfg != null ? flyCfg.getDoubleParam("prediction-epsilon", DEFAULT_EPSILON) : DEFAULT_EPSILON;
    }
}
