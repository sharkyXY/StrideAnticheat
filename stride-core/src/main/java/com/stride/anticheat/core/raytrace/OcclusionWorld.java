package com.stride.anticheat.core.raytrace;

/**
 * Thread-safe world view queried by the async {@link RayTraceEngine}.
 */
public interface OcclusionWorld {
    /**
     * @return true if the block at (x, y, z) is a full opaque occluder (stone, deepslate, planks, etc.).
     * Glass, slabs, stairs, water, leaves, air, and ores are NOT treated as opaque occluders for safety.
     */
    boolean isOpaqueOccluder(int x, int y, int z);
}
