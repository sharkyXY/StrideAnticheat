package com.stride.anticheat.core.checks.world;

import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.core.combat.CombatRaycast;
import com.stride.anticheat.core.combat.CombatState;
import com.stride.anticheat.core.physics.BlockShape;
import com.stride.anticheat.core.physics.CollisionWorld;
import com.stride.anticheat.core.physics.MovementState;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.violations.FlagService;
import org.jetbrains.annotations.Nullable;

/**
 * World & block check processor: FastBreak, FastPlace, Nuker, Scaffold, Tower, AirPlace, GhostHand.
 */
public final class WorldProcessor {
    private static final double STANDING_EYE_HEIGHT = 1.62;
    private static final double SNEAKING_EYE_HEIGHT = 1.27;
    private static final double REACH_PADDING = 0.75; // Extra slack for block reach + lag

    @FunctionalInterface
    public interface OutOfLosListener {
        void onOutOfLos(StridePlayer player, String kind, int bx, int by, int bz);
    }

    private final SettingsService settingsService;
    private final FlagService flagService;
    private @Nullable OutOfLosListener outOfLosListener;

    public WorldProcessor(SettingsService settingsService, FlagService flagService) {
        this.settingsService = settingsService;
        this.flagService = flagService;
    }

    public void setOutOfLosListener(@Nullable OutOfLosListener outOfLosListener) {
        this.outOfLosListener = outOfLosListener;
    }

    public void onStartDigging(
            StridePlayer player,
            @Nullable CollisionWorld world,
            int bx, int by, int bz,
            float blockHardness,
            long nowMillis
    ) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.WORLD, player.worldName())
                || player.exemptions().isExempt(snap.exemptions(), nowMillis)) {
            return;
        }
        WorldState st = player.getOrCreateModuleState(ModuleId.WORLD, WorldState::new);
        st.digging = true;
        st.digX = bx;
        st.digY = by;
        st.digZ = bz;
        st.digStartMillis = nowMillis;
        st.digHardness = blockHardness;

        validateBlockAccess(player, world, bx, by, bz, nowMillis, "dig-start");
    }

    public void onFinishDigging(
            StridePlayer player,
            @Nullable CollisionWorld world,
            int bx, int by, int bz,
            float blockHardness,
            long nowMillis
    ) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.WORLD, player.worldName())
                || player.exemptions().isExempt(snap.exemptions(), nowMillis)) {
            return;
        }
        WorldState st = player.getOrCreateModuleState(ModuleId.WORLD, WorldState::new);

        // Nuker: multiple distinct block breaks in the same 50ms tick or out-of-FOV break
        if (nowMillis - st.currentDigTickMillis <= 45L) {
            st.blocksBrokenThisTick++;
            if (st.blocksBrokenThisTick > 2) {
                flagService.flag(player, "world.nuker", 1.0, 1.0, "breaksInTick=" + st.blocksBrokenThisTick);
            }
        } else {
            st.currentDigTickMillis = nowMillis;
            st.blocksBrokenThisTick = 1;
            flagService.rewardLegitTick(player, "world.nuker");
        }

        double eyeY = player.y() + eyeHeight(player);
        double fov = CombatRaycast.fovAngleDegrees(player.x(), eyeY, player.z(), player.yaw(), player.pitch(), bx + 0.5, by + 0.5, bz + 0.5);
        if (fov > 80.0 && CombatRaycast.pointToAabbDistance(player.x(), eyeY, player.z(), bx, by, bz, bx + 1.0, by + 1.0, bz + 1.0) > 1.2) {
            flagService.flag(player, "world.nuker", 1.0, 1.0, String.format("out-of-FOV dig %.1f°", fov));
        }

        // FastBreak: hardness >= 1.5 blocks broken impossibly fast (< 90ms even with Eff V + Haste II)
        if (st.digging && st.digX == bx && st.digY == by && st.digZ == bz) {
            long elapsedMs = nowMillis - st.digStartMillis;
            float effHardness = Math.max(st.digHardness, blockHardness);
            if (effHardness >= 1.5f && elapsedMs < 90L) {
                flagService.flag(player, "world.fastbreak", 1.0, 1.0, "elapsed=" + elapsedMs + "ms hardness=" + effHardness);
            } else {
                flagService.rewardLegitTick(player, "world.fastbreak");
            }
        } else if (blockHardness >= 1.5f) {
            // Finished digging a hard block without START_DESTROY_BLOCK
            flagService.flag(player, "world.fastbreak", 1.0, 0.75, "finish without start dig");
        }

        validateBlockAccess(player, world, bx, by, bz, nowMillis, "dig-finish");
        st.digging = false;
    }

    public void onPlaceBlock(
            StridePlayer player,
            @Nullable CollisionWorld world,
            int clickedX, int clickedY, int clickedZ,
            int faceId,
            boolean holdingBlock,
            long nowMillis
    ) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.WORLD, player.worldName())
                || player.exemptions().isExempt(snap.exemptions(), nowMillis)) {
            return;
        }
        WorldState st = player.getOrCreateModuleState(ModuleId.WORLD, WorldState::new);
        st.recordPlacement(nowMillis);

        // 1. FastPlace (> 24 placements/sec)
        int cps = st.countPlacementsInWindow(nowMillis, 1000L);
        if (cps > 24) {
            flagService.flag(player, "world.fastplace", 1.0, 1.0, "placements/s=" + cps);
        } else {
            flagService.rewardLegitTick(player, "world.fastplace");
        }

        // 2. GhostHand (through solid walls or beyond block reach)
        validateBlockAccess(player, world, clickedX, clickedY, clickedZ, nowMillis, "place");

        if (!holdingBlock) {
            return;
        }

        int placedX = clickedX + faceOffsetX(faceId);
        int placedY = clickedY + faceOffsetY(faceId);
        int placedZ = clickedZ + faceOffsetZ(faceId);

        // 3. AirPlace (placing block against AIR with no adjacent solid/liquid block)
        if (world != null) {
            BlockShape clickedShape = world.getBlock(clickedX, clickedY, clickedZ);
            if (!clickedShape.isSolid() && !clickedShape.isWater() && !clickedShape.isLava() && !hasAdjacentSupport(world, placedX, placedY, placedZ)) {
                flagService.flag(player, "world.airplace", 1.0, 1.0, "placed at " + placedX + "," + placedY + "," + placedZ + " against AIR");
            } else {
                flagService.rewardLegitTick(player, "world.airplace");
            }
        }

        // 4. Scaffold (placing blocks directly under feet while sprinting without looking down)
        double eyeY = player.y() + eyeHeight(player);
        boolean belowFeet = placedY <= Math.floor(player.y()) - 1 && Math.abs(placedX + 0.5 - player.x()) < 1.5 && Math.abs(placedZ + 0.5 - player.z()) < 1.5;
        if (belowFeet) {
            boolean sprinting = player.getModuleState(ModuleId.MOVEMENT) instanceof MovementState ms && ms.sprinting;
            double fov = CombatRaycast.fovAngleDegrees(player.x(), eyeY, player.z(), player.yaw(), player.pitch(), clickedX + 0.5, clickedY + 0.5, clickedZ + 0.5);
            if (sprinting && player.pitch() < 40.0f) {
                flagService.flag(player, "world.scaffold", 1.0, 1.0, String.format("sprint scaffold pitch=%.1f", player.pitch()));
            } else if (fov > 75.0) {
                flagService.flag(player, "world.scaffold", 1.0, 1.0, String.format("scaffold out-of-FOV %.1f°", fov));
            } else {
                flagService.rewardLegitTick(player, "world.scaffold");
            }
        }

        // 5. Tower (rapid straight-up pillaring under own feet faster than vanilla jump-place)
        boolean directlyUnderFeet = Math.abs(placedX + 0.5 - player.x()) < 0.8 && Math.abs(placedZ + 0.5 - player.z()) < 0.8
                && placedY == (int) Math.floor(player.y() - 0.5);
        if (directlyUnderFeet) {
            if (st.lastTowerPlaceMillis > 0L) {
                long dt = nowMillis - st.lastTowerPlaceMillis;
                double dy = player.y() - st.lastTowerY;
                if (dy > 0.7 && dt < 160L) {
                    st.consecutiveTowerPlaces++;
                    if (st.consecutiveTowerPlaces >= 2) {
                        flagService.flag(player, "world.tower", 1.0, 1.0, "fast tower dt=" + dt + "ms dy=" + String.format("%.2f", dy));
                    }
                } else if (dt > 400L) {
                    st.consecutiveTowerPlaces = 0;
                    flagService.rewardLegitTick(player, "world.tower");
                }
            }
            st.lastTowerPlaceMillis = nowMillis;
            st.lastTowerY = player.y();
        }

        st.lastPlaceX = placedX;
        st.lastPlaceY = placedY;
        st.lastPlaceZ = placedZ;
        st.lastPlaceMillis = nowMillis;
    }

    private void validateBlockAccess(
            StridePlayer player,
            @Nullable CollisionWorld world,
            int bx, int by, int bz,
            long nowMillis,
            String kind
    ) {
        double eyeY = player.y() + eyeHeight(player);
        double maxBlockReach = 4.5;
        if (player.getModuleState(ModuleId.COMBAT) instanceof CombatState cst) {
            maxBlockReach = cst.blockInteractionRange;
        }
        double dist = CombatRaycast.pointToAabbDistance(
                player.x(), eyeY, player.z(),
                bx, by, bz, bx + 1.0, by + 1.0, bz + 1.0
        );
        if (dist > maxBlockReach + REACH_PADDING) {
            flagService.flag(player, "world.ghosthand", 1.0, 1.0, String.format("%s reach=%.2f > %.2f", kind, dist, maxBlockReach));
            return;
        }
        if (world != null && dist > 1.25 && isBlockOccludedByWall(world, player.x(), eyeY, player.z(), bx, by, bz)) {
            flagService.flag(player, "world.ghosthand", 1.0, 1.0, kind + " through solid wall at " + bx + "," + by + "," + bz);
            if (outOfLosListener != null) {
                outOfLosListener.onOutOfLos(player, kind, bx, by, bz);
            }
            return;
        }
        flagService.rewardLegitTick(player, "world.ghosthand");
    }

    private static boolean isBlockOccludedByWall(CollisionWorld world, double ex, double ey, double ez, int bx, int by, int bz) {
        // Test center + 6 face centers so peeking at a corner never false-flags
        if (!CombatRaycast.isLineBlockedByFullSolid(world, ex, ey, ez, bx + 0.5, by + 0.5, bz + 0.5)) return false;
        if (!CombatRaycast.isLineBlockedByFullSolid(world, ex, ey, ez, bx + 0.5, by + 0.99, bz + 0.5)) return false;
        if (!CombatRaycast.isLineBlockedByFullSolid(world, ex, ey, ez, bx + 0.5, by + 0.01, bz + 0.5)) return false;
        if (!CombatRaycast.isLineBlockedByFullSolid(world, ex, ey, ez, bx + 0.01, by + 0.5, bz + 0.5)) return false;
        if (!CombatRaycast.isLineBlockedByFullSolid(world, ex, ey, ez, bx + 0.99, by + 0.5, bz + 0.5)) return false;
        if (!CombatRaycast.isLineBlockedByFullSolid(world, ex, ey, ez, bx + 0.5, by + 0.5, bz + 0.01)) return false;
        return CombatRaycast.isLineBlockedByFullSolid(world, ex, ey, ez, bx + 0.5, by + 0.5, bz + 0.99);
    }

    private static boolean hasAdjacentSupport(CollisionWorld world, int x, int y, int z) {
        return isSupport(world.getBlock(x + 1, y, z))
                || isSupport(world.getBlock(x - 1, y, z))
                || isSupport(world.getBlock(x, y + 1, z))
                || isSupport(world.getBlock(x, y - 1, z))
                || isSupport(world.getBlock(x, y, z + 1))
                || isSupport(world.getBlock(x, y, z - 1));
    }

    private static boolean isSupport(BlockShape s) {
        return s.isSolid() || s.isClimbable();
    }

    private static double eyeHeight(StridePlayer player) {
        if (player.getModuleState(ModuleId.MOVEMENT) instanceof MovementState ms && ms.sneaking) {
            return SNEAKING_EYE_HEIGHT;
        }
        return STANDING_EYE_HEIGHT;
    }

    private static int faceOffsetX(int faceId) {
        return switch (faceId) {
            case 4 -> -1; // WEST
            case 5 -> 1;  // EAST
            default -> 0;
        };
    }

    private static int faceOffsetY(int faceId) {
        return switch (faceId) {
            case 0 -> -1; // DOWN
            case 1 -> 1;  // UP
            default -> 0;
        };
    }

    private static int faceOffsetZ(int faceId) {
        return switch (faceId) {
            case 2 -> -1; // NORTH
            case 3 -> 1;  // SOUTH
            default -> 0;
        };
    }
}
