package com.stride.anticheat.core.occlusion;

import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.core.physics.MovementState;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.raytrace.OcclusionWorld;
import com.stride.anticheat.core.raytrace.RayTraceEngine;
import com.stride.anticheat.core.raytrace.RayTracePool;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.violations.FlagService;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Two-layer Anti-Xray engine:
 * Layer 1: Async ping-padded raytrace occlusion of ores, containers, spawners, ancient debris, and custom blocks.
 * Layer 2: Y-band statistical comparison, blind tunnel heuristics, and client-only decoy honeypots.
 * Never auto-bans; generates alerts and rich moderator reports for /ac xray.
 */
public final class AntiXrayService {
    @FunctionalInterface
    public interface BlockPacketSender {
        void sendBlockChange(StridePlayer player, int x, int y, int z, int blockStateId);
    }

    public record XrayReport(
            String playerName,
            int totalStone,
            int totalOres,
            int blindOres,
            int honeypotHits,
            double overallOreRatio,
            List<String> yBandSummaries,
            List<XrayState.SuspiciousSpot> suspiciousSpots,
            List<XrayState.BlockPos> trail
    ) {
    }

    private final SettingsService settingsService;
    private final FlagService flagService;
    private final RayTracePool rayTracePool;
    private final ServerOreBaseline baseline;
    private final BlockPacketSender packetSender;

    public AntiXrayService(
            SettingsService settingsService,
            FlagService flagService,
            RayTracePool rayTracePool,
            ServerOreBaseline baseline,
            BlockPacketSender packetSender
    ) {
        this.settingsService = settingsService;
        this.flagService = flagService;
        this.rayTracePool = rayTracePool;
        this.baseline = baseline;
        this.packetSender = packetSender;
    }

    public void registerHiddenBlock(StridePlayer player, int x, int y, int z, int realStateId) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.ANTI_XRAY, player.worldName())) {
            return;
        }
        XrayState st = player.getOrCreateModuleState(ModuleId.ANTI_XRAY, XrayState::new);
        st.hiddenBlocks.put(XrayState.pack(x, y, z), realStateId);
    }

    public void injectHoneypot(StridePlayer player, int x, int y, int z, int decoyOreStateId) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.ANTI_XRAY, player.worldName())) {
            return;
        }
        XrayState st = player.getOrCreateModuleState(ModuleId.ANTI_XRAY, XrayState::new);
        st.activeHoneypots.put(XrayState.pack(x, y, z), decoyOreStateId);
        packetSender.sendBlockChange(player, x, y, z, decoyOreStateId);
    }

    /**
     * Asynchronously checks line of sight to hidden valuable blocks near the player (with ping padding)
     * and reveals any newly visible blocks without blocking Netty or region threads.
     */
    public void scheduleVisibilityUpdate(StridePlayer player, @Nullable OcclusionWorld world, int maxRadius) {
        if (world == null) return;
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.ANTI_XRAY, player.worldName())) {
            return;
        }
        if (!(player.getModuleState(ModuleId.ANTI_XRAY) instanceof XrayState st) || st.hiddenBlocks.isEmpty()) {
            return;
        }
        if (!st.raytraceScheduled.compareAndSet(false, true)) {
            return;
        }

        double eyeX = player.x();
        double eyeY = player.y() + 1.62;
        double eyeZ = player.z();
        double vx = 0, vy = 0, vz = 0;
        if (player.getModuleState(ModuleId.MOVEMENT) instanceof MovementState ms) {
            vx = ms.velX;
            vy = ms.velY;
            vz = ms.velZ;
        }
        final double fvx = vx, fvy = vy, fvz = vz;
        final long rttMs = player.transactions().getSmoothedRttMs();
        final int rSq = maxRadius * maxRadius;

        rayTracePool.submit(() -> {
            try {
                for (Map.Entry<Long, Integer> entry : st.hiddenBlocks.entrySet()) {
                    long packed = entry.getKey();
                    int bx = XrayState.unpackX(packed);
                    int by = XrayState.unpackY(packed);
                    int bz = XrayState.unpackZ(packed);
                    double dx = bx + 0.5 - eyeX;
                    double dy = by + 0.5 - eyeY;
                    double dz = bz + 0.5 - eyeZ;
                    if (dx * dx + dy * dy + dz * dz > rSq) {
                        continue;
                    }
                    if (RayTraceEngine.isBlockVisibleWithPingPadding(world, eyeX, eyeY, eyeZ, fvx, fvy, fvz, rttMs, bx, by, bz)) {
                        Integer realId = st.hiddenBlocks.remove(packed);
                        if (realId != null) {
                            packetSender.sendBlockChange(player, bx, by, bz, realId);
                        }
                    }
                }
            } finally {
                st.raytraceScheduled.set(false);
            }
        });
    }

    /**
     * Records a mined block, checks honeypots, tracks blind-tunneling turns, and evaluates Y-band statistics.
     */
    public boolean onBlockMined(
            StridePlayer player,
            @Nullable OcclusionWorld world,
            int bx, int by, int bz,
            String blockName,
            boolean isStoneLike,
            boolean isValuableOre,
            int stoneFallbackStateId,
            long nowMillis
    ) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.ANTI_XRAY, player.worldName())
                || player.exemptions().isExempt(snap.exemptions(), nowMillis)) {
            return false;
        }
        XrayState st = player.getOrCreateModuleState(ModuleId.ANTI_XRAY, XrayState::new);
        st.recordTrail(bx, by, bz);

        long packed = XrayState.pack(bx, by, bz);
        // 1. Honeypot trap check
        if (st.activeHoneypots.remove(packed) != null) {
            st.honeypotHits++;
            st.addSuspiciousSpot(bx, by, bz, blockName, "Honeypot decoy ore mined", nowMillis);
            packetSender.sendBlockChange(player, bx, by, bz, stoneFallbackStateId);
            flagService.flag(player, "antixray.honeypot", 1.0, 2.0, "mined decoy ore at " + bx + "," + by + "," + bz);
            return true;
        }

        // Update tunnel tracking
        boolean turnedIntoOre = false;
        if (st.hasLastDig) {
            int dx = bx - st.lastDigX;
            int dz = bz - st.lastDigZ;
            if (Math.abs(dx) + Math.abs(dz) == 1 && by == st.lastDigY) {
                if (dx == st.tunnelStepX && dz == st.tunnelStepZ) {
                    st.straightTunnelLen++;
                } else {
                    if (isValuableOre && st.straightTunnelLen >= 6) {
                        turnedIntoOre = true;
                    }
                    st.tunnelStepX = dx;
                    st.tunnelStepZ = dz;
                    st.straightTunnelLen = 1;
                }
            }
        } else {
            st.hasLastDig = true;
        }
        st.lastDigX = bx;
        st.lastDigY = by;
        st.lastDigZ = bz;

        // 2. Statistics & blind-ore check
        int band = by >> 4;
        long[] counts = st.minedByYBand.computeIfAbsent(band, ignored -> new long[2]);
        if (isStoneLike) {
            st.totalStoneMined++;
            counts[0]++;
            baseline.recordStone(by);
        } else if (isValuableOre) {
            st.totalOresMined++;
            counts[1]++;
            baseline.recordOre(by);

            boolean wasHidden = st.hiddenBlocks.containsKey(packed);
            boolean noLos = world != null && !RayTraceEngine.hasLineOfSight(
                    world, player.x(), player.y() + 1.62, player.z(),
                    bx + 0.5, by + 0.5, bz + 0.5, bx, by, bz
            );
            if (wasHidden || noLos || turnedIntoOre) {
                st.blindOreBreaks++;
                st.addSuspiciousSpot(bx, by, bz, blockName,
                        turnedIntoOre ? "Tunnel turn straight to ore" : "Mined unexposed ore", nowMillis);
            }

            long bandTotal = counts[0] + counts[1];
            if (bandTotal >= 50L) {
                double playerRatio = counts[1] / (double) bandTotal;
                double serverRatio = baseline.getBaselineOreRatio(by);
                if (playerRatio > Math.max(0.14, serverRatio * 3.5) && st.blindOreBreaks >= 3) {
                    flagService.flag(
                            player,
                            "antixray.heuristic",
                            1.0,
                            1.0,
                            String.format("yBand=%d ratio=%.2f%% (srv=%.2f%%) blind=%d",
                                    band * 16, playerRatio * 100.0, serverRatio * 100.0, st.blindOreBreaks)
                    );
                }
            }
        }
        return false;
    }

    public @Nullable XrayReport buildReport(StridePlayer player) {
        if (!(player.getModuleState(ModuleId.ANTI_XRAY) instanceof XrayState st)) {
            return null;
        }
        List<String> bands = new ArrayList<>();
        for (Map.Entry<Integer, long[]> e : st.minedByYBand.entrySet()) {
            int yMin = e.getKey() * 16;
            long stone = e.getValue()[0];
            long ores = e.getValue()[1];
            long tot = stone + ores;
            double ratio = tot > 0 ? (ores * 100.0 / tot) : 0.0;
            double srv = baseline.getBaselineOreRatio(yMin) * 100.0;
            bands.add(String.format("Y[%d..%d]: ores=%d stone=%d (%.1f%% vs srv %.1f%%)",
                    yMin, yMin + 15, ores, stone, ratio, srv));
        }
        int tot = st.totalStoneMined + st.totalOresMined;
        double overall = tot > 0 ? (st.totalOresMined * 100.0 / tot) : 0.0;
        return new XrayReport(
                player.name(),
                st.totalStoneMined,
                st.totalOresMined,
                st.blindOreBreaks,
                st.honeypotHits,
                overall,
                bands,
                st.snapshotSpots(),
                st.snapshotTrail()
        );
    }
}
