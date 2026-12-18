package com.stride.anticheat.core.physics;

import com.stride.anticheat.core.player.ModuleState;

/**
 * Per-player movement state & pre-allocated scratch buffers (purged when MOVEMENT module is disabled).
 */
public final class MovementState implements ModuleState {
    public enum VehicleKind {
        NONE,
        BOAT,
        HORSE,
        OTHER
    }

    // Position & velocity state (server simulation truth)
    public boolean initialized;
    public double lastX, lastY, lastZ;
    public double currentX, currentY, currentZ;
    public float yaw, pitch;
    public float lastYaw, lastPitch;

    public double velX, velY, velZ;
    public boolean clientOnGround;
    public boolean lastClientOnGround;
    public boolean serverOnGround;
    public boolean wasInWater;
    public boolean wasInLava;
    public boolean wasOnClimbable;

    // Last validated safe position for setbacks
    public boolean hasSafePosition;
    public double safeX, safeY, safeZ;
    public float safeYaw, safePitch;

    // Action flags (volatile where touched by region-thread Bukkit listeners)
    public volatile boolean sprinting;
    public volatile boolean sneaking;
    public volatile boolean gliding;
    public volatile boolean usingItem;
    public int usingItemTicks;
    public volatile int fireworkBoostTicks;
    public volatile int riptideTicks;
    public volatile int riptideLevel = 3;
    public int airTicks;
    public int groundTicks;
    public int fluidExitGraceTicks;
    public int postOmitGraceTicks;
    public int fluidTransitionGraceTicks;
    public boolean lastPacketHadPosition = true;
    public boolean wasExemptLastTick = false;

    // 1.21.4 PlayerInput state
    public boolean hasPlayerInput;
    public boolean inputForward;
    public boolean inputBackward;
    public boolean inputLeft;
    public boolean inputRight;
    public boolean inputJump;
    public boolean inputShift;
    public boolean inputSprint;

    // Attributes (transaction-synced)
    public double movementSpeed = 0.1;
    public double gravity = 0.08;
    public double stepHeight = 0.6;
    public double jumpStrength = 0.42;
    public double sneakingSpeedFactor = 0.3;
    public double waterMovementEfficiency = 0.0;
    public int soulSpeedLevel = 0;
    public boolean wearingLeatherBoots = false;

    // Potion effect amplifiers (0 = inactive, 1 = level I, 2 = level II, ...)
    public int speedAmp;
    public int slownessAmp;
    public int jumpBoostAmp;
    public int levitationAmp;
    public boolean slowFalling;
    public boolean dolphinsGrace;

    // Pending transaction-confirmed velocity/knockback
    public boolean hasPendingVelocity;
    public double pendingVelX, pendingVelY, pendingVelZ;
    public int pendingVelocityTicksRemaining;

    // Vehicle state
    public volatile VehicleKind vehicleKind = VehicleKind.NONE;
    public int vehicleAirTicks;
    public double vehicleVelX, vehicleVelY, vehicleVelZ;
    public double vehicleSpeedAttr = 0.225;
    public double vehicleJumpAttr = 0.7;

    // Timer / Blink / FakeLag tracking
    public long timerBalanceNanos = 0L;
    public long lastFlyingPacketNanos = 0L;
    public long lastMovementPacketMillis = 0L;
    public int consecutiveZeroMoveTicks = 0;

    // Pre-allocated scratch buffers (zero allocation per tick)
    public final Aabb scratchEntityBox = new Aabb();
    public final Aabb scratchSolverBox = new Aabb();
    public final MutableVec3 scratchOutPos = new MutableVec3();
    public final MutableVec3 scratchOutVel = new MutableVec3();
    public final MutableVec3 scratchResolved = new MutableVec3();
    public final CollisionResult scratchCollision = new CollisionResult();
    public final PredictionResult scratchBestPrediction = new PredictionResult();
    public final PredictionResult scratchTrialPrediction = new PredictionResult();

    public void setPosition(double x, double y, double z, float yaw, float pitch, boolean onGround) {
        if (!initialized) {
            this.lastX = x;
            this.lastY = y;
            this.lastZ = z;
            this.currentX = x;
            this.currentY = y;
            this.currentZ = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.lastYaw = yaw;
            this.lastPitch = pitch;
            this.clientOnGround = onGround;
            this.lastClientOnGround = onGround;
            this.serverOnGround = onGround;
            this.safeX = x;
            this.safeY = y;
            this.safeZ = z;
            this.safeYaw = yaw;
            this.safePitch = pitch;
            this.hasSafePosition = true;
            this.initialized = true;
            return;
        }
        this.lastX = this.currentX;
        this.lastY = this.currentY;
        this.lastZ = this.currentZ;
        this.lastYaw = this.yaw;
        this.lastPitch = this.pitch;
        this.lastClientOnGround = this.clientOnGround;

        this.currentX = x;
        this.currentY = y;
        this.currentZ = z;
        this.yaw = yaw;
        this.pitch = pitch;
        this.clientOnGround = onGround;
    }

    public void markSafePosition(double x, double y, double z, float yaw, float pitch) {
        this.safeX = x;
        this.safeY = y;
        this.safeZ = z;
        this.safeYaw = yaw;
        this.safePitch = pitch;
        this.hasSafePosition = true;
    }

    public void queueConfirmedVelocity(double vx, double vy, double vz) {
        this.pendingVelX = vx;
        this.pendingVelY = vy;
        this.pendingVelZ = vz;
        this.hasPendingVelocity = true;
        this.pendingVelocityTicksRemaining = 3;
    }
}
