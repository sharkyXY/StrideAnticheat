package com.stride.anticheat.core.occlusion;

import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.core.physics.MovementState;
import com.stride.anticheat.core.player.ModuleState;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.raytrace.OcclusionWorld;
import com.stride.anticheat.core.raytrace.RayTraceEngine;
import com.stride.anticheat.core.raytrace.RayTracePool;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.violations.FlagService;
import org.jetbrains.annotations.Nullable;

import java.util.BitSet;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Anti-Freecam module:
 * 1. Anchors all Anti-Xray & Anti-ESP visibility strictly to server-side body position.
 * 2. Underground cave & enclosed-room stone-masking (both on outgoing distant chunks and live async 3D flood-fill).
 * 3. Alert-only behavioral checks (out-of-LOS GhostHand interactions & 1.21.4 PlayerInput stationary desync).
 */
public final class AntiFreecamService {
    public static final class FreecamState implements ModuleState {
        /**
         * Compact 512-byte BitSet per masked 16x16x16 section (stores bit (ly<<8)|(lz<<4)|lx for masked blocks).
         */
        public final ConcurrentHashMap<Long, BitSet> maskedSections = new ConcurrentHashMap<>();
        public final AtomicBoolean roomScanScheduled = new AtomicBoolean(false);

        public double lastBodyX, lastBodyY, lastBodyZ;
        public float lastYaw, lastPitch;
        public boolean hasPrevSample;
        public int stationaryInputDesyncTicks;
    }

    private final SettingsService settingsService;
    private final FlagService flagService;
    private final RayTracePool rayTracePool;
    private final AntiXrayService.BlockPacketSender packetSender;

    public AntiFreecamService(
            SettingsService settingsService,
            FlagService flagService,
            RayTracePool rayTracePool,
            AntiXrayService.BlockPacketSender packetSender
    ) {
        this.settingsService = settingsService;
        this.flagService = flagService;
        this.rayTracePool = rayTracePool;
        this.packetSender = packetSender;
    }

    public boolean isEnclosedRoomHidingActive(StridePlayer player) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        return snap.isModuleEnabled(ModuleId.ANTI_FREECAM, player.worldName())
                && snap.effectiveCheckMode("antifreecam.enclosed_rooms", player.worldName()) != CheckMode.OFF;
    }

    public void markMasked(StridePlayer player, int x, int y, int z) {
        FreecamState st = player.getOrCreateModuleState(ModuleId.ANTI_FREECAM, FreecamState::new);
        markMasked(st, x, y, z);
    }

    private static void markMasked(FreecamState st, int x, int y, int z) {
        long secKey = packSection(x >> 4, y >> 4, z >> 4);
        BitSet bits = st.maskedSections.computeIfAbsent(secKey, k -> new BitSet(4096));
        synchronized (bits) {
            bits.set(((y & 15) << 8) | ((z & 15) << 4) | (x & 15));
        }
    }

    private static boolean isMasked(FreecamState st, int x, int y, int z) {
        BitSet bits = st.maskedSections.get(packSection(x >> 4, y >> 4, z >> 4));
        if (bits == null) {
            return false;
        }
        synchronized (bits) {
            return bits.get(((y & 15) << 8) | ((z & 15) << 4) | (x & 15));
        }
    }

    private static void clearMasked(FreecamState st, int x, int y, int z) {
        long secKey = packSection(x >> 4, y >> 4, z >> 4);
        BitSet bits = st.maskedSections.get(secKey);
        if (bits == null) {
            return;
        }
        boolean empty;
        synchronized (bits) {
            bits.clear(((y & 15) << 8) | ((z & 15) << 4) | (x & 15));
            empty = bits.isEmpty();
        }
        if (empty) {
            st.maskedSections.remove(secKey, bits);
        }
    }

    public void onChunkUnloaded(StridePlayer player, int cx, int cz) {
        if (!(player.getModuleState(ModuleId.ANTI_FREECAM) instanceof FreecamState st) || st.maskedSections.isEmpty()) {
            return;
        }
        for (int sy = -4; sy < 24; sy++) {
            st.maskedSections.remove(packSection(cx, sy, cz));
        }
    }

    public void onOutOfLosInteraction(StridePlayer player, String kind, int bx, int by, int bz) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.ANTI_FREECAM, player.worldName())) {
            return;
        }
        flagService.flag(player, "antifreecam.interaction", 1.0, 1.0, kind + " out-of-LOS at " + bx + "," + by + "," + bz);
    }

    /**
     * Evaluates 1.21.4 PlayerInput keys vs stationary server body position (alert-only; unconfirmed on live clients).
     */
    public void onMovementTick(StridePlayer player, long nowMillis) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.ANTI_FREECAM, player.worldName())
                || player.exemptions().isExempt(snap.exemptions(), nowMillis)) {
            return;
        }
        FreecamState st = player.getOrCreateModuleState(ModuleId.ANTI_FREECAM, FreecamState::new);
        if (!st.hasPrevSample) {
            st.lastBodyX = player.x();
            st.lastBodyY = player.y();
            st.lastBodyZ = player.z();
            st.lastYaw = player.yaw();
            st.lastPitch = player.pitch();
            st.hasPrevSample = true;
            return;
        }

        double bodyMove = Math.abs(player.x() - st.lastBodyX) + Math.abs(player.y() - st.lastBodyY) + Math.abs(player.z() - st.lastBodyZ);
        float rotDelta = Math.abs(player.yaw() - st.lastYaw) + Math.abs(player.pitch() - st.lastPitch);
        st.lastBodyX = player.x();
        st.lastBodyY = player.y();
        st.lastBodyZ = player.z();
        st.lastYaw = player.yaw();
        st.lastPitch = player.pitch();

        if (player.getModuleState(ModuleId.MOVEMENT) instanceof MovementState ms && ms.hasPlayerInput) {
            boolean keysHeld = ms.inputForward || ms.inputBackward || ms.inputLeft || ms.inputRight || ms.inputJump;
            if (keysHeld && bodyMove < 1e-5 && rotDelta > 0.1f) {
                st.stationaryInputDesyncTicks++;
                if (st.stationaryInputDesyncTicks >= 15) {
                    flagService.flag(player, "antifreecam.input_desync", 1.0, 0.5,
                            "WASD keys active while body stationary ticks=" + st.stationaryInputDesyncTicks);
                }
            } else {
                st.stationaryInputDesyncTicks = 0;
                flagService.rewardLegitTick(player, "antifreecam.input_desync");
            }
        }
    }

    /**
     * Async enclosed-room & underground cave stone-masking around the player's body on RayTracePool.
     * Hides unreachable underground air cavities, non-terrain blocks, and containers as stone/deepslate,
     * and reveals masked blocks smoothly as soon as air reachability or LOS opens from the player's body.
     */
    public void scheduleEnclosedRoomRefresh(
            StridePlayer player,
            @Nullable OcclusionWorld world,
            @Nullable BlockLookup blockLookup,
            int radius,
            int stoneFallbackStateId,
            int deepslateFallbackStateId
    ) {
        if (world == null || blockLookup == null) return;
        if (!isEnclosedRoomHidingActive(player)) {
            return;
        }
        FreecamState st = player.getOrCreateModuleState(ModuleId.ANTI_FREECAM, FreecamState::new);
        if (!st.roomScanScheduled.compareAndSet(false, true)) {
            return;
        }

        double eyeX = player.x();
        double eyeY = player.y() + 1.62;
        double eyeZ = player.z();
        int r = Math.min(24, Math.max(4, radius));

        rayTracePool.submit(() -> {
            try {
                int cx = (int) Math.floor(eyeX);
                int cy = (int) Math.floor(eyeY);
                int cz = (int) Math.floor(eyeZ);

                Set<Long> visitedAir = new HashSet<>(1024);
                int maxNodes = 24_576;
                long[] queue = new long[maxNodes];
                int head = 0, tail = 0;
                long start = XrayState.pack(cx, cy, cz);
                visitedAir.add(start);
                queue[tail++] = start;

                while (head < tail && tail < maxNodes) {
                    long cur = queue[head++];
                    int x = XrayState.unpackX(cur);
                    int y = XrayState.unpackY(cur);
                    int z = XrayState.unpackZ(cur);

                    int[][] dirs = {{1,0,0},{-1,0,0},{0,1,0},{0,-1,0},{0,0,1},{0,0,-1}};
                    for (int[] d : dirs) {
                        int nx = x + d[0], ny = y + d[1], nz = z + d[2];
                        if (Math.abs(nx - cx) > r || Math.abs(ny - cy) > r || Math.abs(nz - cz) > r) continue;
                        long np = XrayState.pack(nx, ny, nz);
                        if (visitedAir.contains(np)) continue;
                        if (!world.isOpaqueOccluder(nx, ny, nz)) {
                            visitedAir.add(np);
                            if (tail < maxNodes) queue[tail++] = np;
                        }
                    }
                }

                // 1. Unmask previously masked sections near player once air connectivity or LOS reaches them
                int minSecX = (cx - r - 2) >> 4, maxSecX = (cx + r + 2) >> 4;
                int minSecY = (cy - r - 2) >> 4, maxSecY = (cy + r + 2) >> 4;
                int minSecZ = (cz - r - 2) >> 4, maxSecZ = (cz + r + 2) >> 4;

                for (int sx = minSecX; sx <= maxSecX; sx++) {
                    for (int sy = minSecY; sy <= maxSecY; sy++) {
                        for (int sz = minSecZ; sz <= maxSecZ; sz++) {
                            long secKey = packSection(sx, sy, sz);
                            BitSet bits = st.maskedSections.get(secKey);
                            if (bits == null) continue;
                            int baseX = sx << 4, baseY = sy << 4, baseZ = sz << 4;
                            int[] setIndices;
                            synchronized (bits) {
                                if (bits.isEmpty()) continue;
                                setIndices = bits.stream().toArray();
                            }
                            for (int idx : setIndices) {
                                int bx = baseX + (idx & 15);
                                int bz = baseZ + ((idx >> 4) & 15);
                                int by = baseY + ((idx >> 8) & 15);
                                long packed = XrayState.pack(bx, by, bz);
                                if (visitedAir.contains(packed)
                                        || isAdjacentToVisited(visitedAir, bx, by, bz)
                                        || RayTraceEngine.hasLineOfSight(world, eyeX, eyeY, eyeZ, bx + 0.5, by + 0.5, bz + 0.5, bx, by, bz)) {
                                    clearMasked(st, bx, by, bz);
                                    packetSender.sendBlockChange(player, bx, by, bz, blockLookup.getGlobalBlockId(bx, by, bz));
                                }
                            }
                        }
                    }
                }

                // 2. Mask sealed underground pockets/rooms (both air cavities and non-terrain blocks inside)
                int maskRadius = Math.min(r, 18);
                for (int x = cx - maskRadius; x <= cx + maskRadius; x++) {
                    for (int y = cy - maskRadius; y <= cy + maskRadius; y++) {
                        for (int z = cz - maskRadius; z <= cz + maskRadius; z++) {
                            long packed = XrayState.pack(x, y, z);
                            if (visitedAir.contains(packed) || isAdjacentToVisited(visitedAir, x, y, z)) {
                                continue;
                            }
                            if (isMasked(st, x, y, z)) {
                                continue;
                            }
                            int realId = blockLookup.getGlobalBlockId(x, y, z);
                            boolean maskTarget = blockLookup.isRoomSensitiveBlock(realId)
                                    || ((!blockLookup.isNaturalTerrainBlock(realId)) && blockLookup.isUnderSolidRoof(x, y, z));
                            if (!maskTarget) {
                                continue;
                            }
                            if (!RayTraceEngine.hasLineOfSight(world, eyeX, eyeY, eyeZ, x + 0.5, y + 0.5, z + 0.5, x, y, z)) {
                                markMasked(st, x, y, z);
                                int fallback = y < 0 ? deepslateFallbackStateId : stoneFallbackStateId;
                                packetSender.sendBlockChange(player, x, y, z, fallback);
                            }
                        }
                    }
                }
            } finally {
                st.roomScanScheduled.set(false);
            }
        });
    }

    public void scheduleEnclosedRoomRefresh(
            StridePlayer player,
            @Nullable OcclusionWorld world,
            @Nullable BlockLookup blockLookup,
            int radius,
            int stoneFallbackStateId
    ) {
        scheduleEnclosedRoomRefresh(player, world, blockLookup, radius, stoneFallbackStateId, stoneFallbackStateId);
    }

    private static boolean isAdjacentToVisited(Set<Long> visited, int x, int y, int z) {
        return visited.contains(XrayState.pack(x + 1, y, z))
                || visited.contains(XrayState.pack(x - 1, y, z))
                || visited.contains(XrayState.pack(x, y + 1, z))
                || visited.contains(XrayState.pack(x, y - 1, z))
                || visited.contains(XrayState.pack(x, y, z + 1))
                || visited.contains(XrayState.pack(x, y, z - 1));
    }

    private static long packSection(int sx, int sy, int sz) {
        return (((long) sx & 0x3FFFFFL) << 42) | (((long) sz & 0x3FFFFFL) << 20) | ((long) sy & 0xFFFFFL);
    }

    public interface BlockLookup {
        int getGlobalBlockId(int x, int y, int z);

        boolean isRoomSensitiveBlock(int globalBlockId);

        default boolean isNaturalTerrainBlock(int globalBlockId) {
            return globalBlockId != 0 && !isRoomSensitiveBlock(globalBlockId);
        }

        default boolean isUnderSolidRoof(int x, int y, int z) {
            return false;
        }
    }
}
