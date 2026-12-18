package com.stride.anticheat.core.physics;

/**
 * Clean-room vanilla Minecraft 1.21.4 client movement physics simulator (zero allocations).
 */
public final class PhysicsEngine {
    public static final double PLAYER_HALF_WIDTH = 0.3;
    public static final double STANDING_HEIGHT = 1.8;
    public static final double SNEAKING_HEIGHT = 1.5;
    public static final double SWIMMING_HEIGHT = 0.6;
    private static final double DEG_TO_RAD = Math.PI / 180.0;
    private static final double VELOCITY_ZERO_THRESHOLD = 0.003;
    private static final float[] SIN_TABLE = new float[65536];

    static {
        for (int i = 0; i < 65536; i++) {
            SIN_TABLE[i] = (float) Math.sin((double) i * Math.PI * 2.0 / 65536.0);
        }
    }

    private static float vanillaSin(float radians) {
        return SIN_TABLE[(int) (radians * 10430.378F) & 65535];
    }

    private static float vanillaCos(float radians) {
        return SIN_TABLE[(int) (radians * 10430.378F + 16384.0F) & 65535];
    }

    private PhysicsEngine() {
    }

    public static void simulateSingleBranch(
            MovementState state,
            CollisionWorld world,
            int forwardInput,
            int strafeInput,
            boolean jumpInput,
            boolean sprintInput,
            boolean applyPendingVelocity,
            double targetX,
            double targetY,
            double targetZ,
            PredictionResult out
    ) {
        double vx = applyPendingVelocity && state.hasPendingVelocity ? state.pendingVelX : state.velX;
        double vy = applyPendingVelocity && state.hasPendingVelocity ? state.pendingVelY : state.velY;
        double vz = applyPendingVelocity && state.hasPendingVelocity ? state.pendingVelZ : state.velZ;

        // Vanilla threshold zeroing at tick start
        if (Math.abs(vx) < VELOCITY_ZERO_THRESHOLD) vx = 0.0;
        if (Math.abs(vy) < VELOCITY_ZERO_THRESHOLD) vy = 0.0;
        if (Math.abs(vz) < VELOCITY_ZERO_THRESHOLD) vz = 0.0;

        double height = state.gliding || state.wasInWater && sprintInput ? SWIMMING_HEIGHT
                : (state.sneaking ? SNEAKING_HEIGHT : STANDING_HEIGHT);
        state.scratchEntityBox.setPlayerAt(state.lastX, state.lastY, state.lastZ, PLAYER_HALF_WIDTH, height);

        CollisionResult env = state.scratchCollision;
        env.reset();
        world.inspectEnvironment(state.scratchEntityBox, env);

        boolean groundBefore = state.serverOnGround || state.lastClientOnGround;
        boolean inWater = env.inWater;
        boolean inLava = env.inLava;
        boolean inCobweb = env.inCobweb;
        boolean inPowderSnow = env.inPowderSnow;
        boolean onClimbable = env.onClimbable;

        // Jump impulse (shallow water <= 0.4 blocks on ground uses jumpFromGround 0.42f, matching vanilla LivingEntity.aiStep)
        if (jumpInput) {
            boolean deepFluid = (inWater && (!groundBefore || env.waterHeight > 0.4)) || inLava;
            if (deepFluid) {
                vy += 0.04F;
            } else if (groundBefore && !onClimbable) {
                double jumpVel = (Math.abs(state.jumpStrength - 0.42) < 1e-6 ? 0.42f : state.jumpStrength)
                        + 0.1 * state.jumpBoostAmp;
                if (env.supportingBlock == BlockKind.HONEY) {
                    jumpVel *= 0.5;
                }
                vy = jumpVel;
                if (sprintInput && forwardInput > 0) {
                    float yawRad = (float) (state.yaw * 0.017453292F);
                    vx -= vanillaSin(yawRad) * 0.2F;
                    vz += vanillaCos(yawRad) * 0.2F;
                }
            }
        }

        // Riptide trident launch impulse on the first riptide tick
        if (state.riptideTicks == 20) {
            double yawRad = state.yaw * DEG_TO_RAD;
            double pitchRad = state.pitch * DEG_TO_RAD;
            double cosPitch = Math.cos(pitchRad);
            double lx = -Math.sin(yawRad) * cosPitch;
            double ly = -Math.sin(pitchRad);
            double lz = Math.cos(yawRad) * cosPitch;
            double boost = 3.0 * ((1.0 + state.riptideLevel) / 4.0);
            vx += lx * boost;
            vy += ly * boost;
            vz += lz * boost;
        }

        // Input directional vector (strafe, forward) using vanilla float trig table
        double f = forwardInput * 0.98F;
        double s = strafeInput * 0.98F;
        if (state.sneaking) {
            f *= state.sneakingSpeedFactor;
            s *= state.sneakingSpeedFactor;
        }
        if (state.usingItem) {
            f *= 0.2;
            s *= 0.2;
        }

        double magSq = f * f + s * s;
        if (magSq > 1.0) {
            double inv = 1.0 / Math.sqrt(magSq);
            f *= inv;
            s *= inv;
        }

        float yawRad = state.yaw * 0.017453292F;
        float sinYaw = vanillaSin(yawRad);
        float cosYaw = vanillaCos(yawRad);
        double wishX = s * cosYaw - f * sinYaw;
        double wishZ = f * cosYaw + s * sinYaw;

        if (state.gliding && !groundBefore && !inWater && !inLava) {
            simulateElytraStep(state, vx, vy, vz, out, world, targetX, targetY, targetZ, forwardInput, strafeInput, jumpInput, sprintInput, applyPendingVelocity);
            return;
        }

        if (inWater) {
            double waterHorizDrag = sprintInput ? 0.9F : 0.8F;
            double waterAccel = 0.02F;
            if (state.waterMovementEfficiency > 0.0) {
                double eff = groundBefore ? state.waterMovementEfficiency : state.waterMovementEfficiency * 0.5;
                waterHorizDrag += (0.54600006F - waterHorizDrag) * eff;
                waterAccel += (getGroundSpeed(state, sprintInput) - waterAccel) * eff;
            }
            if (state.dolphinsGrace) {
                waterHorizDrag = 0.96F;
            }
            if (env.waterFlowX != 0.0 || env.waterFlowZ != 0.0) {
                double flowLen = Math.hypot(env.waterFlowX, env.waterFlowZ);
                if (flowLen > 1e-6) {
                    vx += (env.waterFlowX / flowLen) * 0.014;
                    vz += (env.waterFlowZ / flowLen) * 0.014;
                }
            }
            vx += wishX * waterAccel;
            vz += wishZ * waterAccel;

            if (env.inBubbleUp) {
                vy = Math.min(0.7, vy + 0.06);
            } else if (env.inBubbleDown) {
                vy = Math.max(-0.3, vy - 0.03);
            } else if (sprintInput && forwardInput > 0) {
                // Swimming follows look pitch via (lookY - vy) * k (0.085 when diving, 0.06 otherwise)
                float pitchRad = state.pitch * 0.017453292F;
                double lookY = -vanillaSin(pitchRad);
                double swimK = lookY < -0.2 ? 0.085 : 0.06;
                if (lookY <= 0.0 || jumpInput || world.getBlock((int) Math.floor(state.lastX), (int) Math.floor(state.lastY + height + 0.1), (int) Math.floor(state.lastZ)).isWater()) {
                    vy += (lookY - vy) * swimK;
                }
            }

            double dx = vx, dy = vy, dz = vz;
            if (inCobweb) {
                dx *= 0.25;
                dy *= 0.05;
                dz *= 0.25;
            }
            world.resolveCollision(
                    state.scratchEntityBox, dx, dy, dz, state.stepHeight, groundBefore,
                    state.scratchSolverBox, state.scratchResolved, env
            );
            vx = env.collidedX ? 0.0 : state.scratchResolved.x;
            vy = env.collidedY ? 0.0 : state.scratchResolved.y;
            vz = env.collidedZ ? 0.0 : state.scratchResolved.z;

            vx *= waterHorizDrag;
            vz *= waterHorizDrag;
            vy *= 0.8;
            boolean underwaterSwim = sprintInput && forwardInput > 0
                    && world.getBlock((int) Math.floor(state.lastX), (int) Math.floor(state.lastY + 1.0), (int) Math.floor(state.lastZ)).isWater();
            if (!env.inBubbleUp && !env.inBubbleDown && !underwaterSwim) {
                double d0 = state.gravity;
                boolean falling = vy <= 0.0;
                if (falling && Math.abs(vy - 0.005) >= 0.003 && Math.abs(vy - d0 / 16.0) < 0.003) {
                    vy = -0.003;
                } else {
                    vy -= d0 / 16.0;
                }
            }
            if (env.horizontalCollision && isFreeForWaterStep(world, state.lastX + state.scratchResolved.x, state.lastY + 0.6, state.lastZ + state.scratchResolved.z, height)) {
                vy = 0.3;
            }
        } else if (inLava) {
            vx += wishX * 0.02;
            vz += wishZ * 0.02;
            world.resolveCollision(
                    state.scratchEntityBox, vx, vy, vz, state.stepHeight, groundBefore,
                    state.scratchSolverBox, state.scratchResolved, env
            );
            vx = env.collidedX ? 0.0 : state.scratchResolved.x;
            vy = env.collidedY ? 0.0 : state.scratchResolved.y;
            vz = env.collidedZ ? 0.0 : state.scratchResolved.z;
            vx *= 0.5;
            vz *= 0.5;
            vy *= 0.8;
            vy -= 0.02;
            if (env.horizontalCollision && isFreeForWaterStep(world, state.lastX + state.scratchResolved.x, state.lastY + 0.6, state.lastZ + state.scratchResolved.z, height)) {
                vy = 0.3;
            }
        } else {
            // Standard ground / air movement
            float blockFriction = groundBefore ? env.groundFriction : 0.91f;
            double accel;
            if (groundBefore) {
                double groundSpeed = getGroundSpeed(state, sprintInput);
                if (env.supportingBlock == BlockKind.SOUL_SAND && state.soulSpeedLevel == 0) {
                    groundSpeed *= 0.4;
                } else if (env.supportingBlock == BlockKind.SOUL_SAND && state.soulSpeedLevel > 0) {
                    groundSpeed *= (1.0 + 0.3 + 0.105 * state.soulSpeedLevel);
                } else if (env.supportingBlock == BlockKind.HONEY) {
                    groundSpeed *= 0.4;
                }
                accel = groundSpeed * (0.21600002F / (blockFriction * blockFriction * blockFriction));
            } else {
                accel = sprintInput ? 0.025999999F : 0.02F;
            }

            vx += wishX * accel;
            vz += wishZ * accel;

            if (onClimbable) {
                vx = clamp(vx, -0.15, 0.15);
                vz = clamp(vz, -0.15, 0.15);
                vy = Math.max(vy, -0.15);
                if (vy < 0.0 && state.sneaking) {
                    vy = 0.0;
                }
                if (jumpInput) {
                    vy = 0.2;
                }
            }

            double moveX = vx;
            double moveY = vy;
            double moveZ = vz;
            if (inCobweb) {
                moveX *= 0.25;
                moveY *= 0.05;
                moveZ *= 0.25;
                vx = 0.0;
                vy = 0.0;
                vz = 0.0;
            } else if (inPowderSnow) {
                moveX *= 0.9;
                moveZ *= 0.9;
                if (state.wearingLeatherBoots && jumpInput) {
                    moveY = 0.2;
                }
            }

            double preImpactVy = moveY;
            world.resolveCollision(
                    state.scratchEntityBox, moveX, moveY, moveZ, state.stepHeight, groundBefore,
                    state.scratchSolverBox, state.scratchResolved, env
            );

            // Climbable wall upward nudge when pushing against horizontal obstacle
            if (onClimbable && env.horizontalCollision && !jumpInput) {
                // Re-resolve with climb vy = 0.2
                vy = 0.2;
                world.resolveCollision(
                        state.scratchEntityBox, moveX, 0.2, moveZ, state.stepHeight, groundBefore,
                        state.scratchSolverBox, state.scratchResolved, env
                );
            }

            if (env.onHoneyWall && moveY < -0.13) {
                state.scratchResolved.y = Math.max(state.scratchResolved.y, -0.05);
                vy = -0.05;
            }

            vx = env.collidedX ? 0.0 : state.scratchResolved.x;
            vy = env.collidedY ? 0.0 : state.scratchResolved.y;
            vz = env.collidedZ ? 0.0 : state.scratchResolved.z;

            if (env.collidedY && preImpactVy < 0.0 && !state.sneaking) {
                if (env.supportingBlock == BlockKind.SLIME) {
                    vy = -preImpactVy;
                } else if (env.supportingBlock == BlockKind.BED) {
                    vy = -preImpactVy * 0.66;
                }
            }

            if (inCobweb) {
                vx = 0.0;
                vy = 0.0;
                vz = 0.0;
            } else {
                // Gravity & drag
                if (state.levitationAmp > 0) {
                    vy += (0.05 * state.levitationAmp - vy) * 0.2;
                } else {
                    double effGravity = (state.slowFalling && vy <= 0.0) ? Math.min(state.gravity, 0.01) : state.gravity;
                    vy -= effGravity;
                }
                vy *= 0.98;

                double drag = groundBefore ? blockFriction * 0.91 : 0.91;
                vx *= drag;
                vz *= drag;
            }
        }

        double predX = state.lastX + state.scratchResolved.x;
        double predY = state.lastY + state.scratchResolved.y;
        double predZ = state.lastZ + state.scratchResolved.z;

        double ex = targetX - predX;
        double ey = targetY - predY;
        double ez = targetZ - predZ;

        out.predictedX = predX;
        out.predictedY = predY;
        out.predictedZ = predZ;
        out.nextVelX = vx;
        out.nextVelY = vy;
        out.nextVelZ = vz;
        out.errorX = ex;
        out.errorY = ey;
        out.errorZ = ez;
        out.errorSq = ex * ex + ey * ey + ez * ez;
        out.chosenForward = forwardInput;
        out.chosenStrafe = strafeInput;
        out.chosenJump = jumpInput;
        out.chosenSprint = sprintInput;
        out.consumedPendingVelocity = applyPendingVelocity && state.hasPendingVelocity;
        out.predictedOnGround = env.onGround;
        out.inWater = inWater;
        out.inLava = inLava;
        out.inCobweb = inCobweb;
        out.onClimbable = onClimbable;
        out.steppedUp = env.steppedUp;
        out.horizontalCollision = env.horizontalCollision;
        out.supportingBlock = env.supportingBlock;
    }

    private static void simulateElytraStep(
            MovementState state,
            double vx, double vy, double vz,
            PredictionResult out,
            CollisionWorld world,
            double targetX, double targetY, double targetZ,
            int forwardInput, int strafeInput, boolean jumpInput, boolean sprintInput, boolean applyPendingVelocity
    ) {
        double yawRad = state.yaw * DEG_TO_RAD;
        double pitchRad = state.pitch * DEG_TO_RAD;
        double cosPitch = Math.cos(pitchRad);
        double lookX = -Math.sin(yawRad) * cosPitch;
        double lookY = -Math.sin(pitchRad);
        double lookZ = Math.cos(yawRad) * cosPitch;

        if (state.fireworkBoostTicks > 0) {
            vx += lookX * 0.1 + (lookX * 1.5 - vx) * 0.5;
            vy += lookY * 0.1 + (lookY * 1.5 - vy) * 0.5;
            vz += lookZ * 0.1 + (lookZ * 1.5 - vz) * 0.5;
        }

        double horizLook = Math.hypot(lookX, lookZ);
        double horizVel = Math.hypot(vx, vz);
        double pitchCosSq = cosPitch * cosPitch;

        vy += state.gravity * (-1.0 + pitchCosSq * 0.75);
        if (vy < 0.0 && horizLook > 0.0) {
            double lift = vy * -0.1 * pitchCosSq;
            vx += lookX * lift / horizLook;
            vy += lift;
            vz += lookZ * lift / horizLook;
        }
        if (pitchRad < 0.0 && horizLook > 0.0) {
            double dive = horizVel * -Math.sin(pitchRad) * 0.04;
            vy += dive * 3.2;
            vx -= lookX * dive / horizLook;
            vz -= lookZ * dive / horizLook;
        }
        if (horizLook > 0.0) {
            vx += (lookX / horizLook * horizVel - vx) * 0.1;
            vz += (lookZ / horizLook * horizVel - vz) * 0.1;
        }

        vx *= 0.99;
        vy *= 0.98;
        vz *= 0.99;

        CollisionResult env = state.scratchCollision;
        world.resolveCollision(
                state.scratchEntityBox, vx, vy, vz, state.stepHeight, false,
                state.scratchSolverBox, state.scratchResolved, env
        );
        vx = env.collidedX ? 0.0 : state.scratchResolved.x;
        vy = env.collidedY ? 0.0 : state.scratchResolved.y;
        vz = env.collidedZ ? 0.0 : state.scratchResolved.z;

        double predX = state.lastX + state.scratchResolved.x;
        double predY = state.lastY + state.scratchResolved.y;
        double predZ = state.lastZ + state.scratchResolved.z;
        double ex = targetX - predX;
        double ey = targetY - predY;
        double ez = targetZ - predZ;

        out.predictedX = predX;
        out.predictedY = predY;
        out.predictedZ = predZ;
        out.nextVelX = vx;
        out.nextVelY = vy;
        out.nextVelZ = vz;
        out.errorX = ex;
        out.errorY = ey;
        out.errorZ = ez;
        out.errorSq = ex * ex + ey * ey + ez * ez;
        out.chosenForward = forwardInput;
        out.chosenStrafe = strafeInput;
        out.chosenJump = jumpInput;
        out.chosenSprint = sprintInput;
        out.consumedPendingVelocity = applyPendingVelocity && state.hasPendingVelocity;
        out.predictedOnGround = env.onGround;
        out.inWater = false;
        out.inLava = false;
        out.inCobweb = false;
        out.onClimbable = false;
        out.steppedUp = env.steppedUp;
        out.horizontalCollision = env.horizontalCollision;
        out.supportingBlock = env.supportingBlock;
    }

    private static double getGroundSpeed(MovementState state, boolean sprint) {
        double base = state.movementSpeed;
        if (state.speedAmp > 0) {
            base *= (1.0 + 0.2 * state.speedAmp);
        }
        if (state.slownessAmp > 0) {
            base *= Math.max(0.0, 1.0 - 0.15 * state.slownessAmp);
        }
        if (sprint) {
            base *= 1.3;
        }
        return base;
    }

    private static boolean isFreeForWaterStep(CollisionWorld world, double x, double y, double z, double height) {
        int minBx = (int) Math.floor(x - PLAYER_HALF_WIDTH + 1e-4);
        int maxBx = (int) Math.floor(x + PLAYER_HALF_WIDTH - 1e-4);
        int minBy = (int) Math.floor(y + 1e-4);
        int maxBy = (int) Math.floor(y + height - 1e-4);
        int minBz = (int) Math.floor(z - PLAYER_HALF_WIDTH + 1e-4);
        int maxBz = (int) Math.floor(z + PLAYER_HALF_WIDTH - 1e-4);
        for (int bx = minBx; bx <= maxBx; bx++) {
            for (int by = minBy; by <= maxBy; by++) {
                for (int bz = minBz; bz <= maxBz; bz++) {
                    BlockShape s = world.getBlock(bx, by, bz);
                    if (s.isSolid() || s.isWater() || s.isLava()) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    private static double clamp(double v, double min, double max) {
        return Math.max(min, Math.min(max, v));
    }
}
