package com.stride.anticheat.core.occlusion;

import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.core.physics.MovementState;
import com.stride.anticheat.core.player.ModuleState;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.raytrace.OcclusionWorld;
import com.stride.anticheat.core.raytrace.RayTraceEngine;
import com.stride.anticheat.core.raytrace.RayTracePool;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Asynchronous ping-padded entity visibility culling engine (Anti-ESP).
 * Prevents ESP and Tracers from seeing players or mobs behind opaque walls without corner pop-in.
 */
public final class AntiEspService {
    public static final class EspEntityEntry {
        public final int entityId;
        public final @Nullable UUID uuid;
        public final int rawEntityTypeId;
        public final float halfWidth;
        public final float height;
        public volatile double x, y, z;
        public volatile float yaw, pitch, headYaw;
        public volatile int data;
        public volatile boolean hidden;

        public EspEntityEntry(int entityId, @Nullable UUID uuid, int rawEntityTypeId, float halfWidth, float height,
                              double x, double y, double z, float yaw, float pitch, float headYaw, int data) {
            this.entityId = entityId;
            this.uuid = uuid;
            this.rawEntityTypeId = rawEntityTypeId;
            this.halfWidth = halfWidth;
            this.height = height;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
            this.headYaw = headYaw;
            this.data = data;
        }
    }

    public static final class AntiEspState implements ModuleState {
        public final ConcurrentHashMap<Integer, EspEntityEntry> trackedEntities = new ConcurrentHashMap<>();
        public final AtomicBoolean raytraceScheduled = new AtomicBoolean(false);
    }

    public interface EntityVisibilitySink {
        void hideEntity(StridePlayer observer, int entityId);

        void showEntity(StridePlayer observer, EspEntityEntry entry);
    }

    private final SettingsService settingsService;
    private final RayTracePool rayTracePool;
    private final EntityVisibilitySink visibilitySink;

    public AntiEspService(SettingsService settingsService, RayTracePool rayTracePool, EntityVisibilitySink visibilitySink) {
        this.settingsService = settingsService;
        this.rayTracePool = rayTracePool;
        this.visibilitySink = visibilitySink;
    }

    public void trackSpawn(
            StridePlayer observer,
            int entityId,
            @Nullable UUID uuid,
            int rawEntityTypeId,
            float halfWidth,
            float height,
            double x, double y, double z,
            float yaw, float pitch, float headYaw,
            int data
    ) {
        if (!settingsService.snapshot().isModuleEnabled(ModuleId.ANTI_ESP, observer.worldName())) {
            return;
        }
        AntiEspState st = observer.getOrCreateModuleState(ModuleId.ANTI_ESP, AntiEspState::new);
        st.trackedEntities.put(entityId, new EspEntityEntry(entityId, uuid, rawEntityTypeId, halfWidth, height, x, y, z, yaw, pitch, headYaw, data));
    }

    public void updatePositionDelta(StridePlayer observer, int entityId, double dx, double dy, double dz) {
        if (observer.getModuleState(ModuleId.ANTI_ESP) instanceof AntiEspState st) {
            EspEntityEntry entry = st.trackedEntities.get(entityId);
            if (entry != null) {
                entry.x += dx;
                entry.y += dy;
                entry.z += dz;
            }
        }
    }

    public void updatePositionAbsolute(StridePlayer observer, int entityId, double x, double y, double z, float yaw, float pitch) {
        if (observer.getModuleState(ModuleId.ANTI_ESP) instanceof AntiEspState st) {
            EspEntityEntry entry = st.trackedEntities.get(entityId);
            if (entry != null) {
                entry.x = x;
                entry.y = y;
                entry.z = z;
                entry.yaw = yaw;
                entry.pitch = pitch;
            }
        }
    }

    public void untrack(StridePlayer observer, int... entityIds) {
        if (observer.getModuleState(ModuleId.ANTI_ESP) instanceof AntiEspState st) {
            for (int id : entityIds) {
                st.trackedEntities.remove(id);
            }
        }
    }

    public boolean isEntityHidden(StridePlayer observer, int entityId) {
        if (observer.getModuleState(ModuleId.ANTI_ESP) instanceof AntiEspState st) {
            EspEntityEntry entry = st.trackedEntities.get(entityId);
            return entry != null && entry.hidden;
        }
        return false;
    }

    public void scheduleVisibilityUpdate(StridePlayer observer, @Nullable OcclusionWorld world, double maxVisibleDistance) {
        if (world == null) return;
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.ANTI_ESP, observer.worldName())) {
            return;
        }
        if (!(observer.getModuleState(ModuleId.ANTI_ESP) instanceof AntiEspState st) || st.trackedEntities.isEmpty()) {
            return;
        }
        if (!st.raytraceScheduled.compareAndSet(false, true)) {
            return;
        }

        double eyeX = observer.x();
        double eyeY = observer.y() + 1.62;
        double eyeZ = observer.z();
        double vx = 0, vy = 0, vz = 0;
        if (observer.getModuleState(ModuleId.MOVEMENT) instanceof MovementState ms) {
            vx = ms.velX;
            vy = ms.velY;
            vz = ms.velZ;
        }
        final double fvx = vx, fvy = vy, fvz = vz;
        final long rttMs = observer.transactions().getSmoothedRttMs();
        final double maxDistSq = maxVisibleDistance * maxVisibleDistance;

        rayTracePool.submit(() -> {
            try {
                for (EspEntityEntry entry : st.trackedEntities.values()) {
                    double dx = entry.x - eyeX;
                    double dy = entry.y - eyeY;
                    double dz = entry.z - eyeZ;
                    double dSq = dx * dx + dy * dy + dz * dz;

                    boolean visible = dSq <= maxDistSq
                            && (dSq <= 16.0 || RayTraceEngine.isEntityVisibleWithPingPadding(
                            world, eyeX, eyeY, eyeZ, fvx, fvy, fvz, rttMs,
                            entry.x, entry.y, entry.z, entry.halfWidth, entry.height
                    ));

                    if (!visible && !entry.hidden) {
                        entry.hidden = true;
                        visibilitySink.hideEntity(observer, entry.entityId);
                    } else if (visible && entry.hidden) {
                        entry.hidden = false;
                        visibilitySink.showEntity(observer, entry);
                    }
                }
            } finally {
                st.raytraceScheduled.set(false);
            }
        });
    }
}
