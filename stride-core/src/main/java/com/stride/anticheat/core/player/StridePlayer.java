package com.stride.anticheat.core.player;

import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.core.combat.EntityTracker;
import com.stride.anticheat.core.physics.CollisionWorld;
import com.stride.anticheat.core.sync.TransactionTracker;
import com.stride.anticheat.core.violations.ViolationTracker;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * Thread-safe per-player state container accessed from Netty I/O threads, worker pools, and region threads.
 */
public final class StridePlayer {
    private final UUID uuid;
    private volatile String name;
    private volatile int protocolVersion;
    private volatile String worldName;
    private volatile String clientBrand = "unknown";
    private final Set<String> registeredChannels = ConcurrentHashMap.newKeySet();

    private final AtomicBoolean alertsEnabled = new AtomicBoolean(false);
    private final ExemptionState exemptionState = new ExemptionState();
    private final ViolationTracker violationTracker = new ViolationTracker();
    private final TransactionTracker transactionTracker;
    private final AtomicReferenceArray<ModuleState> moduleStates = new AtomicReferenceArray<>(ModuleId.values().length);

    // Lightweight position & teleport tracking (used by BadPackets & /ac info)
    private volatile double x;
    private volatile double y;
    private volatile double z;
    private volatile float yaw;
    private volatile float pitch;
    private volatile boolean onGround;
    private volatile boolean awaitingTeleportConfirm;
    private volatile int pendingTeleportCount;
    private final ConcurrentLinkedQueue<PendingTeleport> pendingTeleports = new ConcurrentLinkedQueue<>();

    public record PendingTeleport(
            int teleportId,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            byte relativeMask,
            boolean isSetback
    ) {
    }
    private volatile @Nullable CollisionWorld collisionWorld;
    private volatile @Nullable EntityTracker entityTracker;
    private volatile long lastSetbackMillis;
    private volatile long pendingSetbackUntilMillis;

    public StridePlayer(UUID uuid, String name, int protocolVersion, String worldName, @Nullable IntConsumer pingSender) {
        this.uuid = uuid;
        this.name = name;
        this.protocolVersion = protocolVersion;
        this.worldName = worldName;
        this.transactionTracker = new TransactionTracker(pingSender);
        this.exemptionState.markJoined(System.currentTimeMillis());
    }

    public UUID uuid() {
        return uuid;
    }

    public String name() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public int protocolVersion() {
        return protocolVersion;
    }

    public void setProtocolVersion(int protocolVersion) {
        this.protocolVersion = protocolVersion;
    }

    public String worldName() {
        return worldName;
    }

    public void setWorldName(String worldName) {
        this.worldName = worldName;
    }

    public String clientBrand() {
        return clientBrand;
    }

    public void setClientBrand(String clientBrand) {
        if (clientBrand != null && !clientBrand.isBlank()) {
            this.clientBrand = clientBrand;
        }
    }

    public void addChannel(String channel) {
        if (channel != null && !channel.isBlank()) {
            registeredChannels.add(channel);
        }
    }

    public Set<String> registeredChannels() {
        return Collections.unmodifiableSet(registeredChannels);
    }

    public boolean isAlertsEnabled() {
        return alertsEnabled.get();
    }

    public boolean toggleAlerts() {
        while (true) {
            boolean cur = alertsEnabled.get();
            if (alertsEnabled.compareAndSet(cur, !cur)) {
                return !cur;
            }
        }
    }

    public void setAlertsEnabled(boolean enabled) {
        alertsEnabled.set(enabled);
    }

    public ExemptionState exemptions() {
        return exemptionState;
    }

    public ViolationTracker violations() {
        return violationTracker;
    }

    public TransactionTracker transactions() {
        return transactionTracker;
    }

    @SuppressWarnings("unchecked")
    public <T extends ModuleState> T getOrCreateModuleState(ModuleId module, Supplier<T> factory) {
        int idx = module.ordinal();
        ModuleState existing = moduleStates.get(idx);
        if (existing != null) {
            return (T) existing;
        }
        T created = factory.get();
        if (moduleStates.compareAndSet(idx, null, created)) {
            return created;
        }
        return (T) moduleStates.get(idx);
    }

    @Nullable
    public ModuleState getModuleState(ModuleId module) {
        return moduleStates.get(module.ordinal());
    }

    public void clearModuleState(ModuleId module) {
        moduleStates.set(module.ordinal(), null);
    }

    public void updatePosition(double x, double y, double z, boolean onGround) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.onGround = onGround;
    }

    public void updateRotation(float yaw, float pitch) {
        this.yaw = yaw;
        this.pitch = pitch;
    }

    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    public double z() {
        return z;
    }

    public float yaw() {
        return yaw;
    }

    public float pitch() {
        return pitch;
    }

    public boolean onGround() {
        return onGround;
    }

    public boolean isAwaitingTeleportConfirm() {
        return awaitingTeleportConfirm;
    }

    public void setAwaitingTeleportConfirm(boolean awaiting) {
        this.awaitingTeleportConfirm = awaiting;
    }

    public int incrementPendingTeleports() {
        pendingTeleportCount++;
        awaitingTeleportConfirm = true;
        return pendingTeleportCount;
    }

    public void queuePendingTeleport(PendingTeleport tp) {
        pendingTeleports.offer(tp);
        incrementPendingTeleports();
    }

    @Nullable
    public PendingTeleport confirmTeleport(int teleportId) {
        confirmTeleport();
        PendingTeleport head = pendingTeleports.peek();
        if (head == null) {
            return null;
        }
        if (head.teleportId() == teleportId) {
            return pendingTeleports.poll();
        }
        var it = pendingTeleports.iterator();
        while (it.hasNext()) {
            PendingTeleport candidate = it.next();
            if (candidate.teleportId() == teleportId) {
                it.remove();
                return candidate;
            }
        }
        return pendingTeleports.poll();
    }

    public void confirmTeleport() {
        if (pendingTeleportCount > 0) {
            pendingTeleportCount--;
        }
        if (pendingTeleportCount <= 0) {
            pendingTeleportCount = 0;
            awaitingTeleportConfirm = false;
        }
    }

    @Nullable
    public CollisionWorld collisionWorld() {
        return collisionWorld;
    }

    public void setCollisionWorld(@Nullable CollisionWorld collisionWorld) {
        this.collisionWorld = collisionWorld;
    }

    @Nullable
    public EntityTracker entityTracker() {
        return entityTracker;
    }

    public void setEntityTracker(@Nullable EntityTracker entityTracker) {
        this.entityTracker = entityTracker;
    }

    public long lastSetbackMillis() {
        return lastSetbackMillis;
    }

    public void markSetback(long nowMillis) {
        this.lastSetbackMillis = nowMillis;
    }

    public void markSetbackTeleportExpected(long nowMillis) {
        this.pendingSetbackUntilMillis = nowMillis + 1000L;
    }

    public boolean isExpectedSetbackWindow(long nowMillis) {
        return nowMillis <= pendingSetbackUntilMillis;
    }
}
