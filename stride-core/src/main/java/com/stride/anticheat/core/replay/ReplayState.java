package com.stride.anticheat.core.replay;

import com.stride.anticheat.core.player.ModuleState;

import java.util.ArrayList;
import java.util.List;

/**
 * Per-player in-memory ring buffer storing the last {@code N} seconds of frames (default 30s).
 * Purged immediately when ModuleId.REPLAY is disabled.
 */
public final class ReplayState implements ModuleState {
    public static final int MAX_FRAMES = 900; // up to 45s at 20 TPS

    private final ReplayFrame[] ring = new ReplayFrame[MAX_FRAMES];
    private int writeIdx;
    private int count;
    public volatile long lastSavedMillis;

    public synchronized void append(ReplayFrame frame) {
        ring[writeIdx] = frame;
        writeIdx = (writeIdx + 1) % MAX_FRAMES;
        if (count < MAX_FRAMES) {
            count++;
        }
    }

    public synchronized List<ReplayFrame> snapshotWindow(long windowMillis, long nowMillis) {
        long minTs = nowMillis - Math.max(1000L, windowMillis);
        int start = (writeIdx - count + MAX_FRAMES) % MAX_FRAMES;
        List<ReplayFrame> out = new ArrayList<>(Math.min(count, 640));
        for (int i = 0; i < count; i++) {
            ReplayFrame f = ring[(start + i) % MAX_FRAMES];
            if (f != null && f.timestampMs() >= minTs) {
                out.add(f);
            }
        }
        return out;
    }

    public synchronized int size() {
        return count;
    }
}
