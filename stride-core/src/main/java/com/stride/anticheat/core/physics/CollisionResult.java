package com.stride.anticheat.core.physics;

/**
 * Mutable collision outcome flags populated by {@link CollisionWorld}.
 */
public final class CollisionResult {
    public boolean collidedX;
    public boolean collidedY;
    public boolean collidedZ;
    public boolean onGround;
    public boolean horizontalCollision;
    public boolean steppedUp;
    public boolean inWater;
    public double waterHeight;
    public boolean inFlowingWater;
    public double waterFlowX;
    public double waterFlowZ;
    public boolean inLava;
    public boolean inBubbleUp;
    public boolean inBubbleDown;
    public boolean inCobweb;
    public boolean inPowderSnow;
    public boolean onClimbable;
    public boolean onHoneyWall;
    public boolean insideSolidBlock;
    public BlockKind supportingBlock = BlockKind.AIR;
    public float groundFriction = 0.6f;

    public void reset() {
        collidedX = false;
        collidedY = false;
        collidedZ = false;
        onGround = false;
        horizontalCollision = false;
        steppedUp = false;
        inWater = false;
        waterHeight = 0.0;
        inFlowingWater = false;
        waterFlowX = 0.0;
        waterFlowZ = 0.0;
        inLava = false;
        inBubbleUp = false;
        inBubbleDown = false;
        inCobweb = false;
        inPowderSnow = false;
        onClimbable = false;
        onHoneyWall = false;
        insideSolidBlock = false;
        supportingBlock = BlockKind.AIR;
        groundFriction = 0.6f;
    }
}
