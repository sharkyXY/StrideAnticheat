package com.stride.anticheat.tests;

import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.api.StrideEventBridge;
import com.stride.anticheat.api.StrideFlagData;
import com.stride.anticheat.api.StridePunishData;
import com.stride.anticheat.api.StrideSettingsChangeData;
import com.stride.anticheat.core.occlusion.AntiEspService;
import com.stride.anticheat.core.occlusion.AntiFreecamService;
import com.stride.anticheat.core.occlusion.AntiXrayService;
import com.stride.anticheat.core.occlusion.ServerOreBaseline;
import com.stride.anticheat.core.physics.BlockShape;
import com.stride.anticheat.core.physics.MovementState;
import com.stride.anticheat.core.player.PlayerRegistry;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.raytrace.OcclusionWorld;
import com.stride.anticheat.core.raytrace.RayTracePool;
import com.stride.anticheat.core.registry.CheckRegistry;
import com.stride.anticheat.core.settings.ActorContext;
import com.stride.anticheat.core.settings.ModuleDependencyGraph;
import com.stride.anticheat.core.settings.SettingsMutation;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.YamlSettingsStore;
import com.stride.anticheat.core.sync.TransactionTracker;
import com.stride.anticheat.core.violations.FlagService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

final class OcclusionXrayEspFreecamTest {
    @TempDir
    Path tempDir;

    private SettingsService settings;
    private FlagService flagService;
    private RayTracePool rayTracePool;
    private List<StrideFlagData> flags;
    private List<StridePunishData> punishments;

    @BeforeEach
    void setUp() {
        CheckRegistry registry = new CheckRegistry();
        registry.registerDefaults();
        settings = new SettingsService(
                new YamlSettingsStore(tempDir.resolve("config.yml")),
                new ModuleDependencyGraph(),
                StrideEventBridge.NO_OP
        );
        settings.initialize(registry.all());
        flags = new CopyOnWriteArrayList<>();
        punishments = new CopyOnWriteArrayList<>();
        flagService = new FlagService(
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
        rayTracePool = new RayTracePool(4);
    }

    @AfterEach
    void tearDown() {
        rayTracePool.close();
    }

    private StridePlayer newPlayer(String name, String worldName) {
        StridePlayer p = new PlayerRegistry().getOrCreate(UUID.randomUUID(), name, 769, worldName, null);
        p.exemptions().markJoined(0L);
        return p;
    }

    private static OcclusionWorld fromMock(MockCollisionWorld world) {
        return (x, y, z) -> world.getBlock(x, y, z).kind() == com.stride.anticheat.core.physics.BlockKind.SOLID;
    }

    @Test
    void testAntiXrayOcclusionHeuristicsHoneypotsAndReportWithoutBans() throws Exception {
        MockCollisionWorld world = new MockCollisionWorld();
        // Solid stone wall from x=4..6, y=63..67, z=-5..5; diamond ore hidden behind wall at (7, 65, 0)
        for (int x = 4; x <= 6; x++) {
            for (int y = 63; y <= 67; y++) {
                for (int z = -5; z <= 5; z++) {
                    world.set(x, y, z, BlockShape.SOLID);
                }
            }
        }
        OcclusionWorld occ = fromMock(world);

        List<String> revealed = new CopyOnWriteArrayList<>();
        ServerOreBaseline baseline = new ServerOreBaseline();
        // Seed baseline with 1000 stone + 25 ores (2.5%)
        for (int i = 0; i < 1000; i++) baseline.recordStone(65);
        for (int i = 0; i < 25; i++) baseline.recordOre(65);

        AntiXrayService xray = new AntiXrayService(settings, flagService, rayTracePool, baseline,
                (p, x, y, z, id) -> revealed.add(x + "," + y + "," + z + ":" + id));

        // 1. Layer 1: Ore behind wall stays hidden while stationary, then reveals with ping padding before turning corner
        StridePlayer miner = newPlayer("Miner", "world");
        miner.updatePosition(2.5, 64.0, 0.5, true);
        xray.registerHiddenBlock(miner, 7, 65, 0, 56);
        xray.scheduleVisibilityUpdate(miner, occ, 24);
        Thread.sleep(60);
        assertTrue(revealed.isEmpty(), "Occluded ore behind solid wall must remain hidden");

        // Confirm a 250ms Ping/Pong transaction so smoothedRttMs = 250ms, then walk along z=6.2 toward corner x=6.0
        long pingSend = System.nanoTime() - 250_000_000L;
        int txId = miner.transactions().sendTransaction(TransactionTracker.TransactionKind.GENERIC, pingSend, null);
        miner.transactions().onPongReceived(txId, System.nanoTime());
        miner.updatePosition(5.6, 64.0, 6.2, true);
        MovementState ms = miner.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
        ms.velX = 0.28; // predEyeX = 5.6 + 0.28 * 4.0 = 6.72 (past wall x=6.0 corner -> clear LOS to (7,65,0)!)
        xray.scheduleVisibilityUpdate(miner, occ, 24);
        Thread.sleep(80);
        assertFalse(revealed.isEmpty(), "Ping-padded raytrace must reveal ore around corner without pop-in");

        // 2. Honest miner mining 100 stone + 2 exposed ores -> 0 alerts
        StridePlayer honest = newPlayer("HonestMiner", "world");
        honest.updatePosition(0.5, 64.0, 0.5, true);
        long tM = 5000L;
        for (int i = 0; i < 100; i++) {
            xray.onBlockMined(honest, occ, -i, 64, 0, "stone", true, false, 1, tM += 200L);
        }
        xray.onBlockMined(honest, occ, 1, 65, 0, "diamond_ore", false, true, 1, tM += 200L);
        xray.onBlockMined(honest, occ, 2, 65, 0, "diamond_ore", false, true, 1, tM += 200L);
        assertTrue(flags.isEmpty(), "Honest miner must get 0 X-ray alerts");

        // 3. X-rayer mining straight tunnel, turning abruptly into unexposed ores + hitting Honeypot
        StridePlayer cheater = newPlayer("Xrayer", "world");
        cheater.updatePosition(1.5, 64.0, 0.5, true);
        for (int i = 0; i < 40; i++) {
            xray.onBlockMined(cheater, occ, 10 + i, 64, 0, "stone", true, false, 1, tM += 100L);
        }
        // Abrupt turn + mining hidden ores behind wall
        for (int i = 0; i < 12; i++) {
            xray.registerHiddenBlock(cheater, 7, 65, i, 56);
            xray.onBlockMined(cheater, occ, 7, 65, i, "diamond_ore", false, true, 1, tM += 100L);
        }
        xray.injectHoneypot(cheater, 6, 65, 0, 56);
        boolean wasHoneypot = xray.onBlockMined(cheater, occ, 6, 65, 0, "diamond_ore", false, true, 1, tM + 100L);
        assertTrue(wasHoneypot);

        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("antixray.heuristic")));
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("antixray.honeypot")));
        assertTrue(punishments.isEmpty(), "Anti-Xray must NEVER auto-ban");

        var report = xray.buildReport(cheater);
        assertNotNull(report);
        assertEquals(1, report.honeypotHits());
        assertFalse(report.suspiciousSpots().isEmpty());
    }

    @Test
    void testAntiEspAndAntiFreecamEnclosedRoomAndPerformance() throws Exception {
        MockCollisionWorld world = new MockCollisionWorld();
        // Wall between observer at (0.5, 64, 0.5) and target at (0.5, 64, 10.5)
        for (int x = -6; x <= 6; x++) {
            for (int y = 63; y <= 68; y++) {
                world.set(x, y, 5, BlockShape.SOLID);
            }
        }
        // Sealed enclosed room at x=8..10, y=64..66, z=8..10 (surrounded by solid walls at x=7,11 z=7,11 y=63,67)
        for (int x = 7; x <= 11; x++) {
            for (int z = 7; z <= 11; z++) {
                world.set(x, 63, z, BlockShape.SOLID);
                world.set(x, 67, z, BlockShape.SOLID);
                for (int y = 64; y <= 66; y++) {
                    if (x == 7 || x == 11 || z == 7 || z == 11) {
                        world.set(x, y, z, BlockShape.SOLID);
                    }
                }
            }
        }
        OcclusionWorld occ = fromMock(world);

        // 1. Anti-ESP occlusion
        List<Integer> hiddenIds = new CopyOnWriteArrayList<>();
        List<Integer> shownIds = new CopyOnWriteArrayList<>();
        AntiEspService esp = new AntiEspService(settings, rayTracePool, new AntiEspService.EntityVisibilitySink() {
            @Override
            public void hideEntity(StridePlayer observer, int entityId) {
                hiddenIds.add(entityId);
            }

            @Override
            public void showEntity(StridePlayer observer, AntiEspService.EspEntityEntry entry) {
                shownIds.add(entry.entityId);
            }
        });

        StridePlayer observer = newPlayer("Observer", "anarchy");
        observer.updatePosition(0.5, 64.0, 0.5, true);
        esp.trackSpawn(observer, 777, UUID.randomUUID(), 1, 0.3f, 1.8f, 0.5, 64.0, 10.5, 0, 0, 0, 0);
        esp.scheduleVisibilityUpdate(observer, occ, 48.0);
        Thread.sleep(60);
        assertTrue(hiddenIds.contains(777), "Player behind wall must be hidden from ESP");

        // Open doorway in wall -> entity reappears
        world.set(0, 65, 5, BlockShape.AIR);
        world.set(0, 64, 5, BlockShape.AIR);
        esp.scheduleVisibilityUpdate(observer, occ, 48.0);
        Thread.sleep(60);
        assertTrue(shownIds.contains(777), "Entity must reappear once LOS opens");

        // 2. Anti-Freecam: enclosed room occlusion in anarchy world + out-of-LOS interaction + Input desync
        settings.applyMutation(
                new SettingsMutation.SetCheckMode("antifreecam.enclosed_rooms", CheckMode.ALERTS_ONLY, "anarchy"),
                ActorContext.of("Admin", "TEST")
        );
        List<String> roomUpdates = new CopyOnWriteArrayList<>();
        AntiFreecamService freecam = new AntiFreecamService(settings, flagService, rayTracePool,
                (p, x, y, z, id) -> roomUpdates.add(x + "," + y + "," + z + ":" + id));

        AntiFreecamService.BlockLookup roomLookup = new AntiFreecamService.BlockLookup() {
            @Override
            public int getGlobalBlockId(int x, int y, int z) {
                return (x == 9 && y == 65 && z == 9) ? 999 : (world.getBlock(x, y, z) == BlockShape.SOLID ? 1 : 0);
            }

            @Override
            public boolean isRoomSensitiveBlock(int globalBlockId) {
                return globalBlockId == 999;
            }

            @Override
            public boolean isNaturalTerrainBlock(int globalBlockId) {
                return globalBlockId == 1;
            }

            @Override
            public boolean isUnderSolidRoof(int x, int y, int z) {
                return x >= 8 && x <= 10 && z >= 8 && z <= 10 && y >= 64 && y <= 66;
            }
        };

        observer.updatePosition(4.5, 64.0, 9.5, true); // Outside sealed room at x=7
        freecam.scheduleEnclosedRoomRefresh(observer, occ, roomLookup, 12, 1, 2);
        Thread.sleep(80);
        assertTrue(roomUpdates.contains("9,65,9:1"), "Chest/block inside sealed room must be masked as stone");
        assertTrue(roomUpdates.contains("9,65,8:1"), "Underground air inside sealed room must also be masked as stone");

        // Break hole in room wall -> chest & air restore to real block IDs
        world.set(7, 65, 9, BlockShape.AIR);
        freecam.scheduleEnclosedRoomRefresh(observer, occ, roomLookup, 12, 1, 2);
        Thread.sleep(80);
        assertTrue(roomUpdates.contains("9,65,9:999"), "Masked room block must restore when LOS opens");
        assertTrue(roomUpdates.contains("9,65,8:0"), "Masked air block must restore when room opens");

        // Behavioral Freecam alerts (never bans)
        freecam.onOutOfLosInteraction(observer, "dig", 9, 65, 9);
        freecam.onOutOfLosInteraction(observer, "dig", 9, 65, 9);
        assertTrue(flags.stream().anyMatch(f -> f.checkId().equals("antifreecam.interaction")));
        assertTrue(punishments.isEmpty());

        // 3. 100-player async raytrace benchmark
        List<StridePlayer> crowd = new ArrayList<>(100);
        for (int i = 0; i < 100; i++) {
            StridePlayer sp = newPlayer("Bot" + i, "world");
            sp.updatePosition(0.5, 64.0, 0.5, true);
            esp.trackSpawn(sp, 1000 + i, UUID.randomUUID(), 1, 0.3f, 1.8f, 0.5, 64.0, 10.5, 0, 0, 0, 0);
            crowd.add(sp);
        }
        long startNs = System.nanoTime();
        for (StridePlayer sp : crowd) {
            esp.scheduleVisibilityUpdate(sp, occ, 48.0);
        }
        // Wait for RayTracePool tasks to drain
        CountDownLatch drain = new CountDownLatch(4);
        for (int i = 0; i < 4; i++) {
            rayTracePool.submit(drain::countDown);
        }
        assertTrue(drain.await(3, TimeUnit.SECONDS));
        long totalMs = (System.nanoTime() - startNs) / 1_000_000L;
        System.out.printf("RAYTRACE_100_PLAYERS totalWallMs=%d avgTaskMicros=%.2f maxTaskMicros=%.2f totalTasks=%d%n",
                totalMs, rayTracePool.getAverageTaskMicros(), rayTracePool.getMaxTaskMicros(), rayTracePool.getTotalTasks());
        assertTrue(totalMs < 1000L, "100-player async raytrace wave must finish well under 1s");
    }
}
