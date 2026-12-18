package com.stride.anticheat.tests;

import com.stride.anticheat.core.physics.BlockShape;
import com.stride.anticheat.core.physics.CollisionWorld;

import java.util.HashMap;
import java.util.Map;

/**
 * Deterministic in-memory CollisionWorld for physics and check unit tests.
 */
final class MockCollisionWorld implements CollisionWorld {
    private record Key(int x, int y, int z) {
    }

    private final Map<Key, BlockShape> blocks = new HashMap<>();

    public void fillFloor(int minX, int maxX, int y, int minZ, int maxZ, BlockShape shape) {
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                set(x, y, z, shape);
            }
        }
    }

    public void set(int x, int y, int z, BlockShape shape) {
        if (shape == BlockShape.AIR) {
            blocks.remove(new Key(x, y, z));
        } else {
            blocks.put(new Key(x, y, z), shape);
        }
    }

    @Override
    public BlockShape getBlock(int x, int y, int z) {
        return blocks.getOrDefault(new Key(x, y, z), BlockShape.AIR);
    }
}
