package com.stride.anticheat.core.physics;

/**
 * Reusable outcome object holding the result of a single candidate physics simulation tick.
 */
public final class PredictionResult {
    public double predictedX;
    public double predictedY;
    public double predictedZ;
    public double nextVelX;
    public double nextVelY;
    public double nextVelZ;
    public double errorSq;
    public double errorX;
    public double errorY;
    public double errorZ;

    public int chosenForward;
    public int chosenStrafe;
    public boolean chosenJump;
    public boolean chosenSprint;
    public boolean consumedPendingVelocity;
    public boolean predictedOnGround;
    public boolean inWater;
    public boolean inLava;
    public boolean inCobweb;
    public boolean onClimbable;
    public boolean steppedUp;
    public boolean horizontalCollision;
    public BlockKind supportingBlock = BlockKind.AIR;

    public void copyFrom(PredictionResult o) {
        this.predictedX = o.predictedX;
        this.predictedY = o.predictedY;
        this.predictedZ = o.predictedZ;
        this.nextVelX = o.nextVelX;
        this.nextVelY = o.nextVelY;
        this.nextVelZ = o.nextVelZ;
        this.errorSq = o.errorSq;
        this.errorX = o.errorX;
        this.errorY = o.errorY;
        this.errorZ = o.errorZ;
        this.chosenForward = o.chosenForward;
        this.chosenStrafe = o.chosenStrafe;
        this.chosenJump = o.chosenJump;
        this.chosenSprint = o.chosenSprint;
        this.consumedPendingVelocity = o.consumedPendingVelocity;
        this.predictedOnGround = o.predictedOnGround;
        this.inWater = o.inWater;
        this.inLava = o.inLava;
        this.inCobweb = o.inCobweb;
        this.onClimbable = o.onClimbable;
        this.steppedUp = o.steppedUp;
        this.horizontalCollision = o.horizontalCollision;
        this.supportingBlock = o.supportingBlock;
    }
}
