package com.stride.anticheat.core.occlusion;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Rolling server-wide ore-to-stone ratio baseline per Y-level band (y >> 4).
 */
public final class ServerOreBaseline {
    private static final class BandCounter {
        final LongAdder stone = new LongAdder();
        final LongAdder ores = new LongAdder();
    }

    private final ConcurrentHashMap<Integer, BandCounter> bands = new ConcurrentHashMap<>();

    public void recordStone(int y) {
        bands.computeIfAbsent(y >> 4, ignored -> new BandCounter()).stone.increment();
    }

    public void recordOre(int y) {
        bands.computeIfAbsent(y >> 4, ignored -> new BandCounter()).ores.increment();
    }

    /**
     * Returns server average ore/(stone+ores) ratio for this Y-band, falling back to conservative 0.035
     * if fewer than 200 blocks have been mined globally in this band.
     */
    public double getBaselineOreRatio(int y) {
        BandCounter bc = bands.get(y >> 4);
        if (bc == null) {
            return 0.035;
        }
        long s = bc.stone.sum();
        long o = bc.ores.sum();
        long total = s + o;
        if (total < 200L) {
            return 0.035;
        }
        return Math.max(0.015, o / (double) total);
    }
}
