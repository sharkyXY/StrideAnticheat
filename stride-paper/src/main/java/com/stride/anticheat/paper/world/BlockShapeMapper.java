package com.stride.anticheat.paper.world;

import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.world.BlockFace;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.enums.Half;
import com.github.retrooper.packetevents.protocol.world.states.enums.Type;
import com.github.retrooper.packetevents.protocol.world.states.type.StateValue;
import com.stride.anticheat.core.physics.BlockKind;
import com.stride.anticheat.core.physics.BlockShape;

import java.util.concurrent.ConcurrentHashMap;

/**
 * Caches global 1.21.4 block state IDs into lightweight immutable {@link BlockShape} descriptors.
 */
public final class BlockShapeMapper {
    private static final ConcurrentHashMap<Integer, BlockShape> CACHE = new ConcurrentHashMap<>();

    private BlockShapeMapper() {
    }

    public static BlockShape fromGlobalId(int globalId) {
        if (globalId == 0) {
            return BlockShape.AIR;
        }
        return CACHE.computeIfAbsent(globalId, BlockShapeMapper::computeShape);
    }

    private static BlockShape computeShape(int globalId) {
        WrappedBlockState state = WrappedBlockState.getByGlobalId(ClientVersion.V_1_21_4, globalId, false);
        var type = state.getType();
        if (type == null || type.isAir()) {
            return BlockShape.AIR;
        }
        String name = type.getName();
        boolean waterlogged = state.hasProperty(StateValue.WATERLOGGED)
                && Boolean.TRUE.equals(state.getData(StateValue.WATERLOGGED));

        BlockShape base = switch (name) {
            case "water" -> mapWaterShape(state);
            case "lava" -> BlockShape.LAVA;
            case "bubble_column" -> (state.hasProperty(StateValue.DRAG)
                    && Boolean.TRUE.equals(state.getData(StateValue.DRAG)))
                    ? BlockShape.BUBBLE_DOWN : BlockShape.BUBBLE_UP;
            case "cobweb" -> BlockShape.COBWEB;
            case "slime_block" -> BlockShape.SLIME;
            case "honey_block" -> BlockShape.HONEY;
            case "ice", "packed_ice", "frosted_ice" -> BlockShape.ICE;
            case "blue_ice" -> BlockShape.BLUE_ICE;
            case "soul_sand" -> BlockShape.SOUL_SAND;
            case "soul_soil" -> BlockShape.SOUL_SOIL;
            case "powder_snow" -> BlockShape.POWDER_SNOW;
            case "ladder", "vine", "twisting_vines", "twisting_vines_plant",
                    "weeping_vines", "weeping_vines_plant", "cave_vines", "cave_vines_plant" -> BlockShape.CLIMBABLE;
            case "scaffolding" -> BlockShape.SCAFFOLDING;
            default -> mapBySuffixOrFlags(state, name);
        };

        if (waterlogged && !base.isWater()) {
            double[] boxes = new double[base.boxCount() * 6];
            for (int i = 0; i < base.boxCount(); i++) {
                boxes[i * 6] = base.minX(i);
                boxes[i * 6 + 1] = base.minY(i);
                boxes[i * 6 + 2] = base.minZ(i);
                boxes[i * 6 + 3] = base.maxX(i);
                boxes[i * 6 + 4] = base.maxY(i);
                boxes[i * 6 + 5] = base.maxZ(i);
            }
            return new BlockShape(base.kind(), base.friction(), base.isSolid(), true, false, boxes);
        }
        return base;
    }

    private static BlockShape mapBySuffixOrFlags(WrappedBlockState state, String name) {
        if (name.endsWith("_slab")) {
            Type slabType = state.hasProperty(StateValue.TYPE) ? state.getTypeData() : Type.BOTTOM;
            if (slabType == Type.DOUBLE) {
                return BlockShape.SOLID;
            }
            return slabType == Type.TOP ? BlockShape.SLAB_TOP : BlockShape.SLAB_BOTTOM;
        }
        if (name.endsWith("_stairs")) {
            BlockFace facing = state.hasProperty(StateValue.FACING) ? state.getFacing() : BlockFace.NORTH;
            Half half = state.hasProperty(StateValue.HALF) ? state.getHalf() : Half.BOTTOM;
            return buildStairShape(facing, half);
        }
        if (name.endsWith("_fence_gate")) {
            boolean open = state.hasProperty(StateValue.OPEN) && Boolean.TRUE.equals(state.getData(StateValue.OPEN));
            return open ? BlockShape.AIR : BlockShape.FENCE_WALL;
        }
        if (name.endsWith("_fence") || name.endsWith("_wall")) {
            return BlockShape.FENCE_WALL;
        }
        if (name.endsWith("_bed")) {
            return BlockShape.BED;
        }
        if (!state.getType().isBlocking() && !state.getType().isSolid()) {
            return BlockShape.AIR;
        }
        return BlockShape.SOLID;
    }

    private static BlockShape buildStairShape(BlockFace facing, Half half) {
        boolean top = half == Half.TOP;
        double baseMinY = top ? 0.5 : 0.0;
        double baseMaxY = top ? 1.0 : 0.5;
        double stepMinY = top ? 0.0 : 0.5;
        double stepMaxY = top ? 0.5 : 1.0;

        double sMinX = 0.0, sMaxX = 1.0, sMinZ = 0.0, sMaxZ = 1.0;
        if (facing == BlockFace.NORTH) {
            sMaxZ = 0.5;
        } else if (facing == BlockFace.SOUTH) {
            sMinZ = 0.5;
        } else if (facing == BlockFace.WEST) {
            sMaxX = 0.5;
        } else if (facing == BlockFace.EAST) {
            sMinX = 0.5;
        }
        return new BlockShape(
                BlockKind.STAIR,
                0.6f,
                true,
                false,
                false,
                new double[]{
                        0.0, baseMinY, 0.0, 1.0, baseMaxY, 1.0,
                        sMinX, stepMinY, sMinZ, sMaxX, stepMaxY, sMaxZ
                }
        );
    }

    private static BlockShape mapWaterShape(WrappedBlockState state) {
        if (!state.hasProperty(StateValue.LEVEL)) {
            return BlockShape.WATER;
        }
        int level = state.getLevel();
        if (level == 0) {
            return BlockShape.WATER;
        }
        double fluidHeight = level >= 8 ? 1.0 : (8 - level) / 9.0;
        return new BlockShape(BlockKind.WATER, 0.6f, false, true, false, new double[0], fluidHeight);
    }
}
