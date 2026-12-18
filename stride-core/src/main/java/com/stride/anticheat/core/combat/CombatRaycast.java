package com.stride.anticheat.core.combat;

import com.stride.anticheat.core.physics.BlockShape;
import com.stride.anticheat.core.physics.CollisionWorld;
import org.jetbrains.annotations.Nullable;

/**
 * Exact 3D ray-vs-AABB intersection (slab method) and 3D DDA block occlusion raycaster for Reach/Hitbox/Wall checks.
 */
public final class CombatRaycast {
    private static final double DEG_TO_RAD = Math.PI / 180.0;

    private CombatRaycast() {
    }

    public static double[] lookDirection(float yaw, float pitch, double[] out3) {
        double yawRad = yaw * DEG_TO_RAD;
        double pitchRad = pitch * DEG_TO_RAD;
        double cosPitch = Math.cos(pitchRad);
        out3[0] = -Math.sin(yawRad) * cosPitch;
        out3[1] = -Math.sin(pitchRad);
        out3[2] = Math.cos(yawRad) * cosPitch;
        return out3;
    }

    /**
     * Returns minimum Euclidean distance from ray origin to the AABB along the ray direction,
     * or {@link Double#POSITIVE_INFINITY} if the ray misses the AABB.
     * Note: returns 0.0 if the origin lies inside the AABB.
     */
    public static double intersectRayAabb(
            double ox, double oy, double oz,
            double dx, double dy, double dz,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ
    ) {
        double tMin = 0.0;
        double tMax = Double.POSITIVE_INFINITY;

        if (Math.abs(dx) < 1e-12) {
            if (ox < minX || ox > maxX) return Double.POSITIVE_INFINITY;
        } else {
            double invD = 1.0 / dx;
            double t1 = (minX - ox) * invD;
            double t2 = (maxX - ox) * invD;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) return Double.POSITIVE_INFINITY;
        }

        if (Math.abs(dy) < 1e-12) {
            if (oy < minY || oy > maxY) return Double.POSITIVE_INFINITY;
        } else {
            double invD = 1.0 / dy;
            double t1 = (minY - oy) * invD;
            double t2 = (maxY - oy) * invD;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) return Double.POSITIVE_INFINITY;
        }

        if (Math.abs(dz) < 1e-12) {
            if (oz < minZ || oz > maxZ) return Double.POSITIVE_INFINITY;
        } else {
            double invD = 1.0 / dz;
            double t1 = (minZ - oz) * invD;
            double t2 = (maxZ - oz) * invD;
            if (t1 > t2) { double tmp = t1; t1 = t2; t2 = tmp; }
            tMin = Math.max(tMin, t1);
            tMax = Math.min(tMax, t2);
            if (tMin > tMax) return Double.POSITIVE_INFINITY;
        }

        return tMin;
    }

    /**
     * Shortest distance from a point to an AABB (for fallback distance reach validation).
     */
    public static double pointToAabbDistance(
            double px, double py, double pz,
            double minX, double minY, double minZ,
            double maxX, double maxY, double maxZ
    ) {
        double cx = Math.max(minX, Math.min(px, maxX));
        double cy = Math.max(minY, Math.min(py, maxY));
        double cz = Math.max(minZ, Math.min(pz, maxZ));
        double dx = px - cx;
        double dy = py - cy;
        double dz = pz - cz;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /**
     * Angle in degrees between the player's look vector and the vector from eye to target AABB center.
     */
    public static double fovAngleDegrees(
            double eyeX, double eyeY, double eyeZ,
            float yaw, float pitch,
            double targetX, double targetCenterY, double targetZ
    ) {
        double tx = targetX - eyeX;
        double ty = targetCenterY - eyeY;
        double tz = targetZ - eyeZ;
        double len = Math.sqrt(tx * tx + ty * ty + tz * tz);
        if (len < 1e-6) {
            return 0.0;
        }
        double yawRad = yaw * DEG_TO_RAD;
        double pitchRad = pitch * DEG_TO_RAD;
        double cosPitch = Math.cos(pitchRad);
        double lx = -Math.sin(yawRad) * cosPitch;
        double ly = -Math.sin(pitchRad);
        double lz = Math.cos(yawRad) * cosPitch;

        double dot = Math.max(-1.0, Math.min(1.0, (tx * lx + ty * ly + tz * lz) / len));
        return Math.toDegrees(Math.acos(dot));
    }

    /**
     * Returns true if a straight segment from (x1, y1, z1) to (x2, y2, z2) is completely blocked by full solid blocks.
     * Used to detect attacks/interactions through solid walls while avoiding false flags on slabs/fences/corners.
     */
    public static boolean isLineBlockedByFullSolid(@Nullable CollisionWorld world, double x1, double y1, double z1, double x2, double y2, double z2) {
        if (world == null) {
            return false;
        }
        double dx = x2 - x1;
        double dy = y2 - y1;
        double dz = z2 - z1;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 0.25) {
            return false;
        }
        int steps = Math.min(48, (int) Math.ceil(len / 0.15));
        int startBx = (int) Math.floor(x1);
        int startBy = (int) Math.floor(y1);
        int startBz = (int) Math.floor(z1);
        int endBx = (int) Math.floor(x2);
        int endBy = (int) Math.floor(y2);
        int endBz = (int) Math.floor(z2);

        for (int i = 1; i < steps; i++) {
            double t = i / (double) steps;
            int bx = (int) Math.floor(x1 + dx * t);
            int by = (int) Math.floor(y1 + dy * t);
            int bz = (int) Math.floor(z1 + dz * t);
            if ((bx == startBx && by == startBy && bz == startBz) || (bx == endBx && by == endBy && bz == endBz)) {
                continue;
            }
            BlockShape shape = world.getBlock(bx, by, bz);
            if (shape.isSolid() && shape.boxCount() == 1
                    && shape.minX(0) == 0.0 && shape.minY(0) == 0.0 && shape.minZ(0) == 0.0
                    && shape.maxX(0) == 1.0 && shape.maxY(0) == 1.0 && shape.maxZ(0) == 1.0) {
                return true;
            }
        }
        return false;
    }
}
