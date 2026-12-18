package com.stride.anticheat.core.checks.world;

import com.stride.anticheat.core.player.ModuleState;

/**
 * Per-player world interaction & block check state (purged when WORLD module is disabled).
 */
public final class WorldState implements ModuleState {
    // Digging state (FastBreak / Nuker)
    public boolean digging;
    public int digX, digY, digZ;
    public long digStartMillis;
    public float digHardness;
    public int blocksBrokenThisTick;
    public long currentDigTickMillis;

    // Placement tracking (FastPlace / Scaffold / Tower / AirPlace)
    public final long[] placeTimestamps = new long[32];
    public int placeIdx;
    public int placeCount;
    public long lastTowerPlaceMillis;
    public double lastTowerY;
    public int consecutiveTowerPlaces;
    public int lastPlaceX, lastPlaceY, lastPlaceZ;
    public long lastPlaceMillis;

    public void recordPlacement(long nowMillis) {
        placeTimestamps[placeIdx] = nowMillis;
        placeIdx = (placeIdx + 1) % placeTimestamps.length;
        if (placeCount < placeTimestamps.length) {
            placeCount++;
        }
    }

    public int countPlacementsInWindow(long nowMillis, long windowMillis) {
        int c = 0;
        for (int i = 0; i < placeCount; i++) {
            if (nowMillis - placeTimestamps[i] <= windowMillis) {
                c++;
            }
        }
        return c;
    }
}
