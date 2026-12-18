package com.stride.anticheat.core.raytrace;

/**
 * Fast zero-allocation 3D Amanatides-Woo DDA voxel raycaster with ping-padded multi-origin visibility checks.
 */
public final class RayTraceEngine {
    private static final double[][] HEAD_SAMPLE_OFFSETS = {
            {0.0, 0.0, 0.0},
            {0.35, 0.0, 0.0},
            {-0.35, 0.0, 0.0},
            {0.0, 0.25, 0.0},
            {0.0, 0.0, 0.35},
            {0.0, 0.0, -0.35}
    };

    private RayTraceEngine() {
    }

    /**
     * Checks whether a straight line from (ox, oy, oz) to (tx, ty, tz) has an unobstructed line of sight
     * (does not pass through any opaque occluder block excluding the target voxel itself).
     */
    public static boolean hasLineOfSight(
            OcclusionWorld world,
            double ox, double oy, double oz,
            double tx, double ty, double tz,
            int ignoreTargetX, int ignoreTargetY, int ignoreTargetZ
    ) {
        double dx = tx - ox;
        double dy = ty - oy;
        double dz = tz - oz;
        double distSq = dx * dx + dy * dy + dz * dz;
        if (distSq < 1e-6) {
            return true;
        }
        double dist = Math.sqrt(distSq);
        double dirX = dx / dist;
        double dirY = dy / dist;
        double dirZ = dz / dist;

        int x = (int) Math.floor(ox);
        int y = (int) Math.floor(oy);
        int z = (int) Math.floor(oz);

        int endX = (int) Math.floor(tx);
        int endY = (int) Math.floor(ty);
        int endZ = (int) Math.floor(tz);

        int stepX = dirX > 0 ? 1 : (dirX < 0 ? -1 : 0);
        int stepY = dirY > 0 ? 1 : (dirY < 0 ? -1 : 0);
        int stepZ = dirZ > 0 ? 1 : (dirZ < 0 ? -1 : 0);

        double tDeltaX = stepX != 0 ? Math.abs(1.0 / dirX) : Double.MAX_VALUE;
        double tDeltaY = stepY != 0 ? Math.abs(1.0 / dirY) : Double.MAX_VALUE;
        double tDeltaZ = stepZ != 0 ? Math.abs(1.0 / dirZ) : Double.MAX_VALUE;

        double tMaxX = stepX > 0 ? (x + 1.0 - ox) * tDeltaX : (stepX < 0 ? (ox - x) * tDeltaX : Double.MAX_VALUE);
        double tMaxY = stepY > 0 ? (y + 1.0 - oy) * tDeltaY : (stepY < 0 ? (oy - y) * tDeltaY : Double.MAX_VALUE);
        double tMaxZ = stepZ > 0 ? (z + 1.0 - oz) * tDeltaZ : (stepZ < 0 ? (oz - z) * tDeltaZ : Double.MAX_VALUE);

        int maxSteps = Math.min(256, (int) Math.ceil(dist * 3.0) + 4);
        for (int i = 0; i < maxSteps; i++) {
            if (x == endX && y == endY && z == endZ) {
                return true;
            }
            if (i > 0 && !(x == ignoreTargetX && y == ignoreTargetY && z == ignoreTargetZ)) {
                if (world.isOpaqueOccluder(x, y, z)) {
                    return false;
                }
            }
            if (tMaxX < tMaxY) {
                if (tMaxX < tMaxZ) {
                    if (tMaxX > dist) return true;
                    x += stepX;
                    tMaxX += tDeltaX;
                } else {
                    if (tMaxZ > dist) return true;
                    z += stepZ;
                    tMaxZ += tDeltaZ;
                }
            } else {
                if (tMaxY < tMaxZ) {
                    if (tMaxY > dist) return true;
                    y += stepY;
                    tMaxY += tDeltaY;
                } else {
                    if (tMaxZ > dist) return true;
                    z += stepZ;
                    tMaxZ += tDeltaZ;
                }
            }
        }
        return true;
    }

    /**
     * Ping-padded visibility test: projects the player's eye forward using velocity + RTT/2
     * and samples multiple head corner offsets so legitimate high-ping players do not see pop-in around corners.
     */
    public static boolean isBlockVisibleWithPingPadding(
            OcclusionWorld world,
            double eyeX, double eyeY, double eyeZ,
            double velX, double velY, double velZ,
            long rttMs,
            int bx, int by, int bz
    ) {
        double leadTicks = Math.min(8.0, Math.max(1.5, rttMs / 100.0 + 1.5));
        double predEyeX = eyeX + velX * leadTicks;
        double predEyeY = eyeY + velY * leadTicks;
        double predEyeZ = eyeZ + velZ * leadTicks;

        double cx = bx + 0.5;
        double cy = by + 0.5;
        double cz = bz + 0.5;

        for (double[] off : HEAD_SAMPLE_OFFSETS) {
            if (hasLineOfSight(world, eyeX + off[0], eyeY + off[1], eyeZ + off[2], cx, cy, cz, bx, by, bz)) {
                return true;
            }
            if (leadTicks > 0.5 && hasLineOfSight(world, predEyeX + off[0], predEyeY + off[1], predEyeZ + off[2], cx, cy, cz, bx, by, bz)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Ping-padded visibility test for an entity AABB (tests center, top, bottom against current & predicted eye).
     */
    public static boolean isEntityVisibleWithPingPadding(
            OcclusionWorld world,
            double eyeX, double eyeY, double eyeZ,
            double velX, double velY, double velZ,
            long rttMs,
            double targetX, double targetY, double targetZ,
            float halfWidth, float height
    ) {
        double leadTicks = Math.min(8.0, Math.max(1.5, rttMs / 100.0 + 1.5));
        double predEyeX = eyeX + velX * leadTicks;
        double predEyeY = eyeY + velY * leadTicks;
        double predEyeZ = eyeZ + velZ * leadTicks;

        double[] ys = {targetY + 0.2, targetY + height * 0.5, targetY + Math.max(0.3, height - 0.15)};
        double[] xs = {targetX, targetX - halfWidth * 0.8, targetX + halfWidth * 0.8};
        double[] zs = {targetZ, targetZ - halfWidth * 0.8, targetZ + halfWidth * 0.8};

        for (double ty : ys) {
            if (hasLineOfSight(world, eyeX, eyeY, eyeZ, targetX, ty, targetZ, Integer.MIN_VALUE, 0, 0)
                    || hasLineOfSight(world, predEyeX, predEyeY, predEyeZ, targetX, ty, targetZ, Integer.MIN_VALUE, 0, 0)) {
                return true;
            }
        }
        // Check left/right/front/back shoulders for corner peeking
        for (double tx : xs) {
            if (hasLineOfSight(world, predEyeX, predEyeY, predEyeZ, tx, targetY + height * 0.7, targetZ, Integer.MIN_VALUE, 0, 0)) {
                return true;
            }
        }
        for (double tz : zs) {
            if (hasLineOfSight(world, predEyeX, predEyeY, predEyeZ, targetX, targetY + height * 0.7, tz, Integer.MIN_VALUE, 0, 0)) {
                return true;
            }
        }
        return false;
    }
}
