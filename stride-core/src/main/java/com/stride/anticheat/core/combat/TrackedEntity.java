package com.stride.anticheat.core.combat;

import java.util.Arrays;

/**
 * Per-entity position tracker with a fixed-size ring buffer of lag-compensated historical positions.
 * All mutations are applied strictly on Transaction Pong confirmation so the server sees what the client saw.
 */
public final class TrackedEntity {
    public static final int HISTORY_CAPACITY = 20;

    private final int entityId;
    private final boolean crystal;
    private final boolean living;
    private final boolean pushable;
    private float halfWidth;
    private float height;

    // Server-side latest sent position (accumulated for relative move packets before Pong)
    private double serverX, serverY, serverZ;

    // Client-confirmed (Pong) position + ring buffer of recent positions (3-tick interpolation window + backtrack window)
    private double confirmedX, confirmedY, confirmedZ;
    private final EntityPositionSample[] history = new EntityPositionSample[HISTORY_CAPACITY];
    private int writeIndex = 0;
    private int count = 0;

    public TrackedEntity(
            int entityId,
            boolean crystal,
            boolean living,
            boolean pushable,
            float halfWidth,
            float height,
            double x, double y, double z,
            long nowNanos
    ) {
        this.entityId = entityId;
        this.crystal = crystal;
        this.living = living;
        this.pushable = pushable;
        this.halfWidth = halfWidth;
        this.height = height;
        this.serverX = x;
        this.serverY = y;
        this.serverZ = z;
        this.confirmedX = x;
        this.confirmedY = y;
        this.confirmedZ = z;
        recordConfirmedSample(x, y, z, nowNanos);
    }

    public int entityId() {
        return entityId;
    }

    public boolean isCrystal() {
        return crystal;
    }

    public boolean isLiving() {
        return living;
    }

    public boolean isPushable() {
        return pushable;
    }

    public float halfWidth() {
        return halfWidth;
    }

    public float height() {
        return height;
    }

    public double serverX() {
        return serverX;
    }

    public double serverY() {
        return serverY;
    }

    public double serverZ() {
        return serverZ;
    }

    public void addServerDelta(double dx, double dy, double dz) {
        this.serverX += dx;
        this.serverY += dy;
        this.serverZ += dz;
    }

    public void setServerAbsolute(double x, double y, double z) {
        this.serverX = x;
        this.serverY = y;
        this.serverZ = z;
    }

    public synchronized void confirmPosition(double x, double y, double z, long nowNanos) {
        this.confirmedX = x;
        this.confirmedY = y;
        this.confirmedZ = z;
        recordConfirmedSample(x, y, z, nowNanos);
    }

    private void recordConfirmedSample(double x, double y, double z, long nowNanos) {
        history[writeIndex] = new EntityPositionSample(nowNanos, x, y, z, halfWidth, height);
        writeIndex = (writeIndex + 1) % HISTORY_CAPACITY;
        if (count < HISTORY_CAPACITY) {
            count++;
        }
    }

    public synchronized double confirmedX() {
        return confirmedX;
    }

    public synchronized double confirmedY() {
        return confirmedY;
    }

    public synchronized double confirmedZ() {
        return confirmedZ;
    }

    /**
     * Copies up to {@code out.length} most recent confirmed position samples into {@code out} (newest first)
     * and returns the number of samples copied.
     */
    public synchronized int copyRecentSamples(EntityPositionSample[] out) {
        int n = Math.min(count, out.length);
        for (int i = 0; i < n; i++) {
            int idx = (writeIndex - 1 - i + HISTORY_CAPACITY) % HISTORY_CAPACITY;
            out[i] = history[idx];
        }
        return n;
    }

    public synchronized void resetHistory() {
        Arrays.fill(history, null);
        writeIndex = 0;
        count = 0;
    }
}
