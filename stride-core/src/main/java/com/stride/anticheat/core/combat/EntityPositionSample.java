package com.stride.anticheat.core.combat;

/**
 * Snapshot of a tracked entity's position and bounding dimensions at a confirmed transaction/tick.
 */
public record EntityPositionSample(
        long timestampNanos,
        double x,
        double y,
        double z,
        float halfWidth,
        float height
) {
}
