package com.stride.anticheat.tests;

import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.api.StrideEventBridge;
import com.stride.anticheat.api.StrideFlagData;
import com.stride.anticheat.api.StridePunishData;
import com.stride.anticheat.api.StrideSettingsChangeData;
import com.stride.anticheat.core.checks.badpackets.BadPacketsProcessor;
import com.stride.anticheat.core.checks.badpackets.ClientBrandTracker;
import com.stride.anticheat.core.checks.inventory.InventoryProcessor;
import com.stride.anticheat.core.checks.inventory.InventoryState;
import com.stride.anticheat.core.checks.world.WorldProcessor;
import com.stride.anticheat.core.physics.BlockShape;
import com.stride.anticheat.core.physics.MovementState;
import com.stride.anticheat.core.player.PlayerRegistry;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.registry.CheckRegistry;
import com.stride.anticheat.core.settings.ModuleDependencyGraph;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.YamlSettingsStore;
import com.stride.anticheat.core.violations.FlagService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class WorldInventoryBadPacketsTest {
    @TempDir
    Path tempDir;

    private WorldProcessor worldProc;
    private InventoryProcessor invProc;
    private BadPacketsProcessor bpProc;
    private ClientBrandTracker brandTracker;
    private List<StrideFlagData> flags;
    private List<StridePunishData> punishments;

    @BeforeEach
    void setUp() {
        CheckRegistry registry = new CheckRegistry();
        registry.registerDefaults();
        SettingsService settings = new SettingsService(
                new YamlSettingsStore(tempDir.resolve("config.yml")),
                new ModuleDependencyGraph(),
                StrideEventBridge.NO_OP
        );
        settings.initialize(registry.all());
        flags = new ArrayList<>();
        punishments = new ArrayList<>();
        FlagService flagService = new FlagService(
                settings,
                registry,
                new StrideEventBridge() {
                    @Override
                    public boolean fireFlag(StrideFlagData data) {
                        return true;
                    }

                    @Override
                    public boolean firePunish(StridePunishData data) {
                        return true;
                    }

                    @Override
                    public void fireSettingsChange(StrideSettingsChangeData data) {
                    }
                },
                null,
                null,
                null,
                (data, srv) -> flags.add(data),
                (p, punish) -> punishments.add(punish)
        );
        worldProc = new WorldProcessor(settings, flagService);
        invProc = new InventoryProcessor(settings, flagService);
        bpProc = new BadPacketsProcessor(settings, flagService);
        brandTracker = new ClientBrandTracker(flagService);
    }

    private StridePlayer newPlayer(String name) {
        StridePlayer p = new PlayerRegistry().getOrCreate(UUID.randomUUID(), name, 769, "world", null);
        p.exemptions().markJoined(0L);
        return p;
    }

    @Test
    void testLegitWorldInventoryAndClientBrandAlertOnly() {
        MockCollisionWorld world = new MockCollisionWorld();
        world.fillFloor(-10, 10, 63, -10, 10, BlockShape.SOLID);
        world.set(1, 64, 1, BlockShape.SOLID);

        StridePlayer p = newPlayer("LegitBuilder");
        p.updatePosition(0.5, 64.0, 0.5, true);
        p.updateRotation(-45.0f, 30.0f);

        long tM = 10_000L;
        // Normal mining (400ms)
        worldProc.onStartDigging(p, world, 1, 64, 1, 1.5f, tM);
        tM += 400L;
        worldProc.onFinishDigging(p, world, 1, 64, 1, 1.5f, tM);

        // Normal block placement on solid ground looking down
        p.updateRotation(0.0f, 75.0f);
        for (int i = 0; i < 6; i++) {
            worldProc.onPlaceBlock(p, world, 0, 63, 1, 1, true, tM);
            tM += 200L;
        }

        // Normal chest interaction (150ms intervals while stationary)
        invProc.onOpenWindowConfirmed(p, 2, tM);
        tM += 180L;
        for (int s = 0; s < 8; s++) {
            invProc.onClickWindow(p, 2, s, 0, true, tM);
            tM += 140L;
        }
        invProc.onCloseWindow(p);

        // Normal eating (1650ms)
        InventoryState ist = p.getOrCreateModuleState(ModuleId.INVENTORY, InventoryState::new);
        ist.holdingConsumable = true;
        invProc.onUseItem(p, tM);
        tM += 1650L;
        invProc.onConsumeFinishConfirmed(p, tM);

        assertTrue(flags.isEmpty(), "Expected 0 flags for legit world/inventory actions, got: " + flags);

        // ClientBrandTracker: Fabric brand with multi-byte VarInt (135 chars) -> alert only, NEVER bans!
        String longBrand = "fabric-" + "x".repeat(130);
        byte[] strBytes = longBrand.getBytes(StandardCharsets.UTF_8);
        byte[] payload = new byte[2 + strBytes.length];
        payload[0] = (byte) ((strBytes.length & 0x7F) | 0x80);
        payload[1] = (byte) (strBytes.length >> 7);
        System.arraycopy(strBytes, 0, payload, 2, strBytes.length);

        brandTracker.handlePluginMessage(p, "minecraft:brand", payload);
        assertEquals(longBrand, p.clientBrand());
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("badpackets.client_info")));
        assertTrue(punishments.isEmpty(), "ClientBrandTracker must NEVER trigger bans/punishments");
    }

    @Test
    void testWorldInventoryAndBadPacketsCheatsAreCaught() {
        MockCollisionWorld world = new MockCollisionWorld();
        world.fillFloor(-10, 10, 63, -10, 10, BlockShape.SOLID);
        // Solid stone wall at z=2
        for (int x = -2; x <= 2; x++) {
            for (int y = 64; y <= 67; y++) {
                world.set(x, y, 2, BlockShape.SOLID);
            }
        }

        long tM = 20_000L;

        // 1. World: FastBreak + Nuker + GhostHand
        flags.clear();
        StridePlayer miner = newPlayer("NukerMiner");
        miner.updatePosition(0.5, 64.0, 0.5, true);
        miner.updateRotation(0.0f, 0.0f);
        // FastBreak (20ms stone break across 4 blocks)
        for (int i = 0; i < 4; i++) {
            worldProc.onStartDigging(miner, world, i, 64, 4, 1.5f, tM);
            tM += 20L;
            worldProc.onFinishDigging(miner, world, i, 64, 4, 1.5f, tM);
        }
        // Nuker burst (4 blocks broken within one 50ms tick)
        for (int i = 0; i < 4; i++) {
            worldProc.onStartDigging(miner, world, i, 64, 4, 1.5f, tM);
            tM += 5L;
            worldProc.onFinishDigging(miner, world, i, 64, 4, 1.5f, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("world.fastbreak")));
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("world.nuker")));
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("world.ghosthand")));

        // 2. World: FastPlace + Scaffold + AirPlace + Tower
        flags.clear();
        StridePlayer builder = newPlayer("CheatBuilder");
        builder.updatePosition(0.5, 64.0, 0.5, true);
        builder.updateRotation(0.0f, 10.0f); // Not looking down!
        builder.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new).sprinting = true;
        for (int i = 0; i < 30; i++) {
            worldProc.onPlaceBlock(builder, world, 0, 63, 0, 0, true, tM);
            tM += 20L;
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("world.fastplace")));
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("world.scaffold")));

        // AirPlace (placing mid-air at y=68 against AIR with no adjacent solid blocks)
        flags.clear();
        for (int i = 0; i < 4; i++) {
            worldProc.onPlaceBlock(builder, world, 0, 68, 0, 1, true, tM);
            tM += 100L;
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("world.airplace")));

        // Tower
        flags.clear();
        for (int i = 1; i <= 6; i++) {
            builder.updatePosition(0.5, 64.0 + i * 1.0, 0.5, false);
            worldProc.onPlaceBlock(builder, world, 0, 62 + i, 0, 1, true, tM);
            tM += 80L;
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("world.tower")));

        // 3. Inventory: ChestStealer + InvMove
        flags.clear();
        StridePlayer stealer = newPlayer("Stealer");
        stealer.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new).sprinting = true;
        invProc.onOpenWindowConfirmed(stealer, 5, tM);
        for (int s = 0; s < 8; s++) {
            tM += 20L;
            invProc.onClickWindow(stealer, 5, s, 0, true, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("inventory.cheststealer")));
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("inventory.invmove")));

        // 4. Inventory: AutoArmor + AutoTotem
        flags.clear();
        StridePlayer autoInv = newPlayer("AutoInv");
        for (int s = 5; s <= 8; s++) {
            invProc.onClickWindow(autoInv, 0, s, 0, false, tM);
            tM += 20L;
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("inventory.autoarmor")));

        for (int i = 0; i < 3; i++) {
            invProc.onTotemPopConfirmed(autoInv, tM);
            tM += 40L;
            invProc.onClickWindow(autoInv, 0, 45, 0, false, tM);
            tM += 200L;
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("inventory.autototem")));

        // 5. Inventory: AutoPotion + FastEat + FastUse
        flags.clear();
        StridePlayer user = newPlayer("FastUser");
        InventoryState ust = user.getOrCreateModuleState(ModuleId.INVENTORY, InventoryState::new);
        ust.holdingSplashPotion = true;
        user.updateRotation(0.0f, 85.0f);
        for (int i = 0; i < 4; i++) {
            invProc.onHotbarSlotChange(user, i, tM);
            tM += 25L;
            invProc.onUseItem(user, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("inventory.autopotion")));

        ust.holdingSplashPotion = false;
        ust.holdingConsumable = true;
        for (int i = 0; i < 28; i++) {
            invProc.onUseItem(user, tM);
            tM += 20L;
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("inventory.fastuse")));

        for (int i = 0; i < 3; i++) {
            invProc.onUseItem(user, tM);
            tM += 300L;
            invProc.onConsumeFinishConfirmed(user, tM);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("inventory.fasteat")));

        // 6. BadPackets: invalid slot, self-attack, spoofed flight, dig order mismatch
        flags.clear();
        StridePlayer bp = newPlayer("BadPacketUser");
        assertTrue(bpProc.checkHeldSlot(bp, 12));
        assertTrue(bpProc.checkHeldSlot(bp, -1));
        assertTrue(bpProc.checkSelfAttack(bp, 42, 42));
        assertTrue(bpProc.checkSpoofedFlightAbility(bp, true));
        for (int i = 0; i < 3; i++) {
            bpProc.onStartDig(bp, 1, 64, 1);
            bpProc.onAbortOrFinishDig(bp, 9, 64, 9, true);
        }
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("badpackets.invalid_slot")));
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("badpackets.invalid_action")));
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("badpackets.packet_order")));
    }
}
