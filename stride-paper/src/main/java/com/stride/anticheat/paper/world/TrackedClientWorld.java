package com.stride.anticheat.paper.world;

import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.chunk.Column;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.stride.anticheat.core.occlusion.AntiFreecamService;
import com.stride.anticheat.core.physics.BlockShape;
import com.stride.anticheat.core.physics.CollisionWorld;
import com.stride.anticheat.core.raytrace.OcclusionWorld;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-player client-perspective chunk cache populated from ChunkData/BlockChange packets.
 * Zero Bukkit API access; 100% safe for Netty threads, RayTracePool, and Folia.
 */
public final class TrackedClientWorld implements CollisionWorld, OcclusionWorld, AntiFreecamService.BlockLookup {
    private static final class ChunkColumnData {
        final int minY;
        final int maxYExclusive;
        final int[][] sectionBlocks;

        ChunkColumnData(int minY, int[][] sectionBlocks) {
            this.minY = minY;
            this.maxYExclusive = minY + sectionBlocks.length * 16;
            this.sectionBlocks = sectionBlocks;
        }
    }

    private final ConcurrentHashMap<Long, ChunkColumnData> chunks = new ConcurrentHashMap<>();
    private final Map<Long, Long> recentPistonEvents = new ConcurrentHashMap<>();
    private volatile boolean nearbyEntityPush;
    private final double[] boatBoxes = new double[48];
    private volatile int boatBoxCount;

    public void loadColumn(Column column) {
        BaseChunk[] sections = column.getChunks();
        if (sections == null) {
            return;
        }
        int minY = sections.length == 24 ? -64 : 0;
        int[][] copy = new int[sections.length][];
        for (int s = 0; s < sections.length; s++) {
            BaseChunk sec = sections[s];
            if (sec == null || sec.isEmpty()) {
                continue;
            }
            int[] arr = new int[4096];
            for (int y = 0; y < 16; y++) {
                int yOff = y << 8;
                for (int z = 0; z < 16; z++) {
                    int yzOff = yOff | (z << 4);
                    for (int x = 0; x < 16; x++) {
                        arr[yzOff | x] = sec.getBlockId(x, y, z);
                    }
                }
            }
            copy[s] = arr;
        }
        chunks.put(chunkKey(column.getX(), column.getZ()), new ChunkColumnData(minY, copy));
    }

    public void unloadColumn(int cx, int cz) {
        chunks.remove(chunkKey(cx, cz));
    }

    public void setBlock(int x, int y, int z, int globalStateId) {
        ChunkColumnData col = chunks.get(chunkKey(x >> 4, z >> 4));
        if (col == null) {
            return;
        }
        int sectionIdx = (y - col.minY) >> 4;
        if (sectionIdx < 0 || sectionIdx >= col.sectionBlocks.length) {
            return;
        }
        int[] arr = col.sectionBlocks[sectionIdx];
        if (arr == null) {
            if (globalStateId == 0) {
                return;
            }
            arr = new int[4096];
            col.sectionBlocks[sectionIdx] = arr;
        }
        arr[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)] = globalStateId;
    }

    public void markPistonActivity(int x, int y, int z, long nowMillis) {
        recentPistonEvents.put(blockKey(x, y, z), nowMillis);
    }

    public void setNearbyEntityPush(boolean nearbyEntityPush) {
        this.nearbyEntityPush = nearbyEntityPush;
    }

    public void clear() {
        chunks.clear();
        recentPistonEvents.clear();
        nearbyEntityPush = false;
    }

    @Override
    public BlockShape getBlock(int x, int y, int z) {
        int globalId = getGlobalBlockId(x, y, z);
        if (globalId == 0) {
            return BlockShape.AIR;
        }
        return BlockShapeMapper.fromGlobalId(globalId);
    }

    public float getHardness(int x, int y, int z) {
        int globalId = getGlobalBlockId(x, y, z);
        if (globalId == 0) {
            return 0.0f;
        }
        var state = WrappedBlockState.getByGlobalId(ClientVersion.V_1_21_4, globalId, false);
        return state.getType() != null ? state.getType().getHardness() : 0.0f;
    }

    @Override
    public int getGlobalBlockId(int x, int y, int z) {
        ChunkColumnData col = chunks.get(chunkKey(x >> 4, z >> 4));
        if (col == null) {
            return 0;
        }
        int sectionIdx = (y - col.minY) >> 4;
        if (sectionIdx < 0 || sectionIdx >= col.sectionBlocks.length) {
            return 0;
        }
        int[] arr = col.sectionBlocks[sectionIdx];
        if (arr == null) {
            return 0;
        }
        return arr[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)];
    }

    @Override
    public boolean isOpaqueOccluder(int x, int y, int z) {
        int id = getGlobalBlockId(x, y, z);
        return id != 0 && BlockClassifier.classify(id).opaqueOccluder();
    }

    @Override
    public boolean isRoomSensitiveBlock(int globalBlockId) {
        return BlockClassifier.classify(globalBlockId).roomSensitive();
    }

    @Override
    public boolean isNaturalTerrainBlock(int globalBlockId) {
        return globalBlockId != 0 && BlockClassifier.classify(globalBlockId).naturalTerrain();
    }

    @Override
    public boolean isUnderSolidRoof(int x, int y, int z) {
        ChunkColumnData col = chunks.get(chunkKey(x >> 4, z >> 4));
        if (col == null) {
            return false;
        }
        int lx = x & 15;
        int lz = z & 15;
        int solidCount = 0;
        int streak = 0;
        int topY = col.maxYExclusive - 1;
        for (int cy = y + 1; cy <= topY; cy++) {
            int sectionIdx = (cy - col.minY) >> 4;
            int[] arr = col.sectionBlocks[sectionIdx];
            if (arr == null) {
                streak = 0;
                continue;
            }
            int id = arr[((cy & 15) << 8) | (lz << 4) | lx];
            if (id != 0 && BlockClassifier.classify(id).opaqueOccluder()) {
                solidCount++;
                streak++;
                if (streak >= 3 || solidCount >= 6) {
                    return true;
                }
            } else {
                streak = 0;
            }
        }
        return false;
    }

    @Override
    public boolean hasNearbyEntityPush(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        return nearbyEntityPush;
    }

    public void updateNearbyBoats(com.stride.anticheat.core.combat.EntityTracker tracker, double x, double y, double z) {
        this.boatBoxCount = tracker.collectSolidPlatformBoxes(x, y, z, 3.0, boatBoxes);
    }

    @Override
    public int nearbyEntityBoxCount() {
        return boatBoxCount;
    }

    @Override
    public double[] nearbyEntityBoxes() {
        return boatBoxes;
    }

    @Override
    public boolean hasNearbyPistonActivity(int blockX, int blockY, int blockZ) {
        if (recentPistonEvents.isEmpty()) {
            return false;
        }
        long now = System.currentTimeMillis();
        var it = recentPistonEvents.entrySet().iterator();
        boolean near = false;
        while (it.hasNext()) {
            var e = it.next();
            if (now - e.getValue() > 1500L) {
                it.remove();
                continue;
            }
            long packed = e.getKey();
            int px = (int) (packed >> 38);
            int pz = (int) ((packed << 26) >> 38);
            int py = (int) ((packed << 52) >> 52);
            if (Math.abs(px - blockX) <= 2 && Math.abs(py - blockY) <= 2 && Math.abs(pz - blockZ) <= 2) {
                near = true;
            }
        }
        return near;
    }

    private static long chunkKey(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }

    private static long blockKey(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
    }
}
