package com.stride.anticheat.paper.world;

import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;

/**
 * 1.21.4 vanilla entity hitbox dimensions and classification for {@link com.stride.anticheat.core.combat.EntityTracker}.
 */
public final class EntityDimensions {
    public record Dim(float halfWidth, float height, boolean crystal, boolean living, boolean pushable) {
    }

    private EntityDimensions() {
    }

    public static Dim forType(EntityType type) {
        if (type == null) {
            return new Dim(0.35f, 1.8f, false, true, false);
        }
        if (type == EntityTypes.PLAYER) {
            return new Dim(0.3f, 1.8f, false, true, true);
        }
        if (type == EntityTypes.END_CRYSTAL) {
            return new Dim(1.0f, 2.0f, true, false, false);
        }
        String key = type.getName().getKey();
        if (key.contains("boat") || key.contains("raft")) {
            return new Dim(0.6875f, 0.5625f, false, false, true);
        }
        if (key.equals("spider") || key.equals("cave_spider")) {
            return new Dim(0.7f, 0.9f, false, true, true);
        }
        if (key.equals("slime") || key.equals("magma_cube")) {
            return new Dim(1.02f, 2.04f, false, true, true);
        }
        if (key.equals("iron_golem") || key.equals("ravager") || key.equals("warden")) {
            return new Dim(0.7f, 2.7f, false, true, true);
        }
        if (key.equals("enderman")) {
            return new Dim(0.3f, 2.9f, false, true, true);
        }
        if (key.equals("horse") || key.equals("donkey") || key.equals("mule") || key.equals("camel")) {
            return new Dim(0.7f, 1.6f, false, true, true);
        }
        if (key.equals("silverfish") || key.equals("endermite") || key.equals("chicken") || key.equals("rabbit")) {
            return new Dim(0.25f, 0.7f, false, true, true);
        }
        if (key.equals("arrow") || key.equals("item") || key.equals("experience_orb") || key.equals("firework_rocket")) {
            return new Dim(0.25f, 0.5f, false, false, false);
        }
        return new Dim(0.35f, 1.95f, false, true, true);
    }
}
