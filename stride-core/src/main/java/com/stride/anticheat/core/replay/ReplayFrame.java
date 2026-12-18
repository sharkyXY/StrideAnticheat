package com.stride.anticheat.core.replay;

/**
 * Compact single tick/frame snapshot stored in the per-player 30s ring buffer and JSON replay files.
 */
public record ReplayFrame(
        long timestampMs,
        double x,
        double y,
        double z,
        float yaw,
        float pitch,
        boolean sneaking,
        boolean sprinting,
        boolean onGround,
        boolean swimming,
        boolean gliding,
        int actionFlag
) {
    public static final int ACTION_NONE = 0;
    public static final int ACTION_SWING = 1;
    public static final int ACTION_ATTACK = 2;
    public static final int ACTION_BLOCK_PLACE = 3;
}
