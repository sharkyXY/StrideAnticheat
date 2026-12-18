package com.stride.anticheat.core.physics;

/**
 * Lightweight immutable block physics descriptor with flat [minX,minY,minZ,maxX,maxY,maxZ,...] local collision boxes.
 */
public final class BlockShape {
    private static final double[] EMPTY_BOXES = new double[0];
    private static final double[] FULL_BOX = {0.0, 0.0, 0.0, 1.0, 1.0, 1.0};
    private static final double[] SLAB_BOTTOM_BOX = {0.0, 0.0, 0.0, 1.0, 0.5, 1.0};
    private static final double[] SLAB_TOP_BOX = {0.0, 0.5, 0.0, 1.0, 1.0, 1.0};
    private static final double[] FENCE_BOX = {0.25, 0.0, 0.25, 0.75, 1.5, 0.75};
    private static final double[] HONEY_BOX = {0.0625, 0.0, 0.0625, 0.9375, 0.9375, 0.9375};
    private static final double[] SOUL_SAND_BOX = {0.0, 0.0, 0.0, 1.0, 0.875, 1.0};
    private static final double[] BED_BOX = {0.0, 0.0, 0.0, 1.0, 0.5625, 1.0};

    public static final BlockShape AIR = new BlockShape(BlockKind.AIR, 0.6f, false, false, false, EMPTY_BOXES);
    public static final BlockShape SOLID = new BlockShape(BlockKind.SOLID, 0.6f, true, false, false, FULL_BOX);
    public static final BlockShape WATER = new BlockShape(BlockKind.WATER, 0.6f, false, true, false, EMPTY_BOXES, 8.0 / 9.0);
    public static final BlockShape LAVA = new BlockShape(BlockKind.LAVA, 0.6f, false, false, true, EMPTY_BOXES, 8.0 / 9.0);
    public static final BlockShape BUBBLE_UP = new BlockShape(BlockKind.BUBBLE_UP, 0.6f, false, true, false, EMPTY_BOXES, 1.0);
    public static final BlockShape BUBBLE_DOWN = new BlockShape(BlockKind.BUBBLE_DOWN, 0.6f, false, true, false, EMPTY_BOXES, 1.0);
    public static final BlockShape CLIMBABLE = new BlockShape(BlockKind.CLIMBABLE, 0.6f, false, false, false, EMPTY_BOXES);
    public static final BlockShape SCAFFOLDING = new BlockShape(BlockKind.SCAFFOLDING, 0.6f, true, false, false, FULL_BOX);
    public static final BlockShape COBWEB = new BlockShape(BlockKind.COBWEB, 0.6f, false, false, false, EMPTY_BOXES);
    public static final BlockShape SLIME = new BlockShape(BlockKind.SLIME, 0.8f, true, false, false, FULL_BOX);
    public static final BlockShape HONEY = new BlockShape(BlockKind.HONEY, 0.8f, true, false, false, HONEY_BOX);
    public static final BlockShape ICE = new BlockShape(BlockKind.ICE, 0.98f, true, false, false, FULL_BOX);
    public static final BlockShape BLUE_ICE = new BlockShape(BlockKind.BLUE_ICE, 0.989f, true, false, false, FULL_BOX);
    public static final BlockShape SOUL_SAND = new BlockShape(BlockKind.SOUL_SAND, 0.6f, true, false, false, SOUL_SAND_BOX);
    public static final BlockShape SOUL_SOIL = new BlockShape(BlockKind.SOUL_SOIL, 0.6f, true, false, false, FULL_BOX);
    public static final BlockShape POWDER_SNOW = new BlockShape(BlockKind.POWDER_SNOW, 0.6f, false, false, false, EMPTY_BOXES);
    public static final BlockShape SLAB_BOTTOM = new BlockShape(BlockKind.SLAB_BOTTOM, 0.6f, true, false, false, SLAB_BOTTOM_BOX);
    public static final BlockShape SLAB_TOP = new BlockShape(BlockKind.SLAB_TOP, 0.6f, true, false, false, SLAB_TOP_BOX);
    public static final BlockShape FENCE_WALL = new BlockShape(BlockKind.FENCE_WALL, 0.6f, true, false, false, FENCE_BOX);
    public static final BlockShape BED = new BlockShape(BlockKind.BED, 0.6f, true, false, false, BED_BOX);
    public static final BlockShape STAIR_BOTTOM_STEP = new BlockShape(
            BlockKind.STAIR, 0.6f, true, false, false,
            new double[]{
                    0.0, 0.0, 0.0, 1.0, 0.5, 1.0,
                    0.0, 0.5, 0.5, 1.0, 1.0, 1.0
            }
    );

    private final BlockKind kind;
    private final float friction;
    private final boolean solid;
    private final boolean water;
    private final boolean lava;
    private final double[] boxes;
    private final double fluidHeight;

    public BlockShape(BlockKind kind, float friction, boolean solid, boolean water, boolean lava, double[] boxes) {
        this(kind, friction, solid, water, lava, boxes, (water || lava) ? 8.0 / 9.0 : 0.0);
    }

    public BlockShape(BlockKind kind, float friction, boolean solid, boolean water, boolean lava, double[] boxes, double fluidHeight) {
        this.kind = kind;
        this.friction = friction;
        this.solid = solid;
        this.water = water;
        this.lava = lava;
        this.boxes = boxes;
        this.fluidHeight = fluidHeight;
    }

    public double fluidHeight() {
        return fluidHeight;
    }

    public BlockKind kind() {
        return kind;
    }

    public float friction() {
        return friction;
    }

    public boolean isSolid() {
        return solid;
    }

    public boolean isWater() {
        return water;
    }

    public boolean isLava() {
        return lava;
    }

    public boolean isClimbable() {
        return kind == BlockKind.CLIMBABLE || kind == BlockKind.SCAFFOLDING;
    }

    public int boxCount() {
        return boxes.length / 6;
    }

    public double minX(int idx) {
        return boxes[idx * 6];
    }

    public double minY(int idx) {
        return boxes[idx * 6 + 1];
    }

    public double minZ(int idx) {
        return boxes[idx * 6 + 2];
    }

    public double maxX(int idx) {
        return boxes[idx * 6 + 3];
    }

    public double maxY(int idx) {
        return boxes[idx * 6 + 4];
    }

    public double maxZ(int idx) {
        return boxes[idx * 6 + 5];
    }
}
