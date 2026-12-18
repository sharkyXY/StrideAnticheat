package com.stride.anticheat.core.occlusion;

import com.stride.anticheat.core.player.ModuleState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Per-player Anti-Xray occlusion cache, decoy honeypots, and mining heuristic report state.
 */
public final class XrayState implements ModuleState {
    public record BlockPos(int x, int y, int z) {
    }

    public record SuspiciousSpot(int x, int y, int z, String blockName, String reason, long timestampMillis) {
    }

    // Hidden valuable blocks: packed BlockPos -> original global block state ID
    public final ConcurrentHashMap<Long, Integer> hiddenBlocks = new ConcurrentHashMap<>();
    // Decoy honeypot blocks sent only to this client: packed BlockPos -> decoy global state ID
    public final ConcurrentHashMap<Long, Integer> activeHoneypots = new ConcurrentHashMap<>();
    public final AtomicBoolean raytraceScheduled = new AtomicBoolean(false);

    // Mining statistics per Y-band (y >> 4)
    public final Map<Integer, long[]> minedByYBand = new ConcurrentHashMap<>(); // [0]=stone, [1]=ores
    public final Deque<BlockPos> recentTrail = new ArrayDeque<>(64);
    public final List<SuspiciousSpot> suspiciousSpots = new ArrayList<>();

    public int totalStoneMined;
    public int totalOresMined;
    public int blindOreBreaks;
    public int honeypotHits;

    // Tunnel direction tracking for abrupt turn-into-ore detection
    public boolean hasLastDig;
    public int lastDigX, lastDigY, lastDigZ;
    public int tunnelStepX, tunnelStepZ;
    public int straightTunnelLen;

    public synchronized void recordTrail(int x, int y, int z) {
        if (recentTrail.size() >= 64) {
            recentTrail.removeFirst();
        }
        recentTrail.addLast(new BlockPos(x, y, z));
    }

    public synchronized void addSuspiciousSpot(int x, int y, int z, String blockName, String reason, long nowMillis) {
        if (suspiciousSpots.size() >= 32) {
            suspiciousSpots.removeFirst();
        }
        suspiciousSpots.add(new SuspiciousSpot(x, y, z, blockName, reason, nowMillis));
    }

    public synchronized List<SuspiciousSpot> snapshotSpots() {
        return List.copyOf(suspiciousSpots);
    }

    public synchronized List<BlockPos> snapshotTrail() {
        return List.copyOf(recentTrail);
    }

    public static long pack(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
    }

    public static int unpackX(long packed) {
        return (int) (packed >> 38);
    }

    public static int unpackZ(long packed) {
        return (int) ((packed << 26) >> 38);
    }

    public static int unpackY(long packed) {
        return (int) ((packed << 52) >> 52);
    }
}
