package com.stride.anticheat.paper.world;

import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState;
import com.github.retrooper.packetevents.protocol.world.states.type.StateTypes;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Fast cached block classifier for Anti-Xray, Anti-ESP occlusion, and Anti-Freecam room masking.
 */
public final class BlockClassifier {
    public record BlockMeta(
            boolean opaqueOccluder,
            boolean valuableHidden,
            boolean stoneLike,
            boolean roomSensitive,
            boolean naturalTerrain,
            String name
    ) {
    }

    private static final ConcurrentHashMap<Integer, BlockMeta> CACHE = new ConcurrentHashMap<>();
    private static volatile Set<String> customValuables = Set.of();

    public static final int STONE_GLOBAL_ID = StateTypes.STONE.createBlockState(ClientVersion.V_1_21_4).getGlobalId();
    public static final int DEEPSLATE_GLOBAL_ID = StateTypes.DEEPSLATE.createBlockState(ClientVersion.V_1_21_4).getGlobalId();
    public static final int NETHERRACK_GLOBAL_ID = StateTypes.NETHERRACK.createBlockState(ClientVersion.V_1_21_4).getGlobalId();

    private BlockClassifier() {
    }

    public static void setCustomValuables(Set<String> customNames) {
        customValuables = customNames == null ? Set.of() : Set.copyOf(customNames);
        CACHE.clear();
    }

    public static BlockMeta classify(int globalId) {
        if (globalId == 0) {
            return new BlockMeta(false, false, false, false, false, "air");
        }
        return CACHE.computeIfAbsent(globalId, BlockClassifier::compute);
    }

    public static int replacementIdFor(int y, String originalName) {
        if (originalName.contains("nether") || originalName.equals("ancient_debris")) {
            return NETHERRACK_GLOBAL_ID;
        }
        return y < 0 ? DEEPSLATE_GLOBAL_ID : STONE_GLOBAL_ID;
    }

    private static BlockMeta compute(int globalId) {
        WrappedBlockState state = WrappedBlockState.getByGlobalId(ClientVersion.V_1_21_4, globalId, false);
        var type = state.getType();
        if (type == null || type.isAir()) {
            return new BlockMeta(false, false, false, false, false, "air");
        }
        String name = type.getName();

        boolean valuable = name.endsWith("_ore")
                || name.equals("ancient_debris")
                || name.equals("chest")
                || name.equals("trapped_chest")
                || name.equals("barrel")
                || name.equals("ender_chest")
                || name.endsWith("shulker_box")
                || name.equals("spawner")
                || name.equals("trial_spawner")
                || name.equals("budding_amethyst")
                || customValuables.contains(name);

        boolean stoneLike = name.equals("stone")
                || name.equals("deepslate")
                || name.equals("netherrack")
                || name.equals("tuff")
                || name.equals("andesite")
                || name.equals("diorite")
                || name.equals("granite")
                || name.equals("blackstone")
                || name.equals("basalt")
                || name.equals("end_stone");

        boolean roomSensitive = valuable
                || name.equals("furnace")
                || name.equals("blast_furnace")
                || name.equals("smoker")
                || name.equals("hopper")
                || name.equals("enchanting_table")
                || name.equals("anvil")
                || name.equals("crafting_table")
                || name.endsWith("_bed");

        boolean opaque = type.isSolid()
                && type.isBlocking()
                && !valuable
                && !name.contains("glass")
                && !name.contains("leaves")
                && !name.endsWith("_slab")
                && !name.endsWith("_stairs")
                && !name.endsWith("_fence")
                || stoneLike;

        boolean naturalTerrain = stoneLike
                || name.equals("bedrock")
                || name.equals("dirt")
                || name.equals("coarse_dirt")
                || name.equals("rooted_dirt")
                || name.equals("grass_block")
                || name.equals("gravel")
                || name.equals("sand")
                || name.equals("red_sand")
                || name.equals("sandstone")
                || name.equals("red_sandstone")
                || name.equals("clay")
                || name.equals("calcite")
                || name.equals("dripstone_block")
                || name.equals("obsidian")
                || name.equals("cobbled_deepslate")
                || name.equals("soul_sand")
                || name.equals("soul_soil");

        return new BlockMeta(opaque, valuable, stoneLike, roomSensitive, naturalTerrain, name);
    }
}
