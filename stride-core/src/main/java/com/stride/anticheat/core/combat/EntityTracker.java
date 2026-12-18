package com.stride.anticheat.core.combat;

import com.stride.anticheat.core.player.ModuleState;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-player entity tracker storing client-confirmed positions for lag-compensated combat checks
 * and entity proximity cramming detection.
 */
public final class EntityTracker implements ModuleState {
    private final ConcurrentHashMap<Integer, TrackedEntity> entities = new ConcurrentHashMap<>();

    public void spawn(int entityId, boolean crystal, boolean living, boolean pushable, float halfWidth, float height, double x, double y, double z) {
        entities.put(entityId, new TrackedEntity(entityId, crystal, living, pushable, halfWidth, height, x, y, z, System.nanoTime()));
    }

    @Nullable
    public TrackedEntity get(int entityId) {
        return entities.get(entityId);
    }

    public void destroy(int... entityIds) {
        for (int id : entityIds) {
            entities.remove(id);
        }
    }

    public boolean hasPushableEntityNear(double x, double y, double z, double extraRadius) {
        for (TrackedEntity entity : entities.values()) {
            if (!entity.isPushable()) {
                continue;
            }
            double reach = entity.halfWidth() + extraRadius;
            double dx = entity.confirmedX() - x;
            double dy = entity.confirmedY() - y;
            double dz = entity.confirmedZ() - z;
            if (dx * dx + dz * dz <= reach * reach && Math.abs(dy) <= entity.height() + 1.2) {
                return true;
            }
        }
        return false;
    }

    /**
     * Copies AABBs [minX,minY,minZ,maxX,maxY,maxZ] of nearby solid boat/raft entities into a pre-allocated buffer.
     *
     * @return number of boxes written (up to outBoxes.length / 6)
     */
    public int collectSolidPlatformBoxes(double x, double y, double z, double radius, double[] outBoxes) {
        int maxCount = outBoxes.length / 6;
        int count = 0;
        double rSq = radius * radius;
        for (TrackedEntity entity : entities.values()) {
            if (entity.isLiving() || !entity.isPushable() || entity.isCrystal()) {
                continue;
            }
            double ex = entity.confirmedX();
            double ey = entity.confirmedY();
            double ez = entity.confirmedZ();
            double dx = ex - x;
            double dy = ey - y;
            double dz = ez - z;
            if (dx * dx + dy * dy + dz * dz <= rSq) {
                int off = count * 6;
                double hw = entity.halfWidth();
                outBoxes[off] = ex - hw;
                outBoxes[off + 1] = ey;
                outBoxes[off + 2] = ez - hw;
                outBoxes[off + 3] = ex + hw;
                outBoxes[off + 4] = ey + entity.height();
                outBoxes[off + 5] = ez + hw;
                count++;
                if (count >= maxCount) {
                    break;
                }
            }
        }
        return count;
    }

    public void clear() {
        entities.clear();
    }
}
