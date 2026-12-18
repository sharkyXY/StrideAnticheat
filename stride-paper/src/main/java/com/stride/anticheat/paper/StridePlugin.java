package com.stride.anticheat.paper;

import com.github.retrooper.packetevents.PacketEvents;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.api.StrideFlagData;
import com.stride.anticheat.api.StrideProvider;
import com.stride.anticheat.api.StridePunishData;
import com.stride.anticheat.core.alerts.DiscordWebhookService;
import com.stride.anticheat.core.checks.badpackets.BadPacketsProcessor;
import com.stride.anticheat.core.checks.badpackets.ClientBrandTracker;
import com.stride.anticheat.core.checks.combat.CombatProcessor;
import com.stride.anticheat.core.checks.inventory.InventoryProcessor;
import com.stride.anticheat.core.checks.movement.MovementProcessor;
import com.stride.anticheat.core.checks.world.WorldProcessor;
import com.stride.anticheat.core.exploit.BotGuardService;
import com.stride.anticheat.core.exploit.ExploitGuardProcessor;
import com.stride.anticheat.core.i18n.MessageService;
import com.stride.anticheat.core.mitigation.MitigationService;
import com.stride.anticheat.core.ml.DatasetRecorder;
import com.stride.anticheat.core.ml.OnnxInferenceService;
import com.stride.anticheat.core.occlusion.AntiEspService;
import com.stride.anticheat.core.occlusion.AntiFreecamService;
import com.stride.anticheat.core.occlusion.AntiXrayService;
import com.stride.anticheat.core.occlusion.ServerOreBaseline;
import com.stride.anticheat.core.panel.PanelCommandHandler;
import com.stride.anticheat.core.panel.PanelWebSocketClient;
import com.stride.anticheat.core.physics.MovementState;
import com.stride.anticheat.core.player.PlayerRegistry;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.raytrace.RayTracePool;
import com.stride.anticheat.core.registry.CheckRegistry;
import com.stride.anticheat.core.replay.ReplayService;
import com.stride.anticheat.core.settings.ModuleDependencyGraph;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.settings.YamlSettingsStore;
import com.stride.anticheat.core.storage.RedisSyncBridge;
import com.stride.anticheat.core.storage.SqlStorageService;
import com.stride.anticheat.core.sync.TransactionTracker;
import com.stride.anticheat.core.violations.BanWaveService;
import com.stride.anticheat.core.violations.FlagService;
import com.stride.anticheat.paper.bridge.PaperEventBridge;
import com.stride.anticheat.paper.command.StrideCommand;
import com.stride.anticheat.paper.gui.ModeratorGuiManager;
import com.stride.anticheat.paper.listener.BukkitStateListener;
import com.stride.anticheat.paper.packet.StridePacketListener;
import com.stride.anticheat.paper.replay.PacketNpcReplayPlayer;
import com.stride.anticheat.paper.scheduler.SchedulerAdapter;
import com.stride.anticheat.paper.world.PaperConfigAuditor;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Main Paper/Folia plugin entry point for Stride Anticheat.
 */
public final class StridePlugin extends JavaPlugin {
    private static final MiniMessage MM = MiniMessage.miniMessage();

    private SchedulerAdapter scheduler;
    private PlayerRegistry playerRegistry;
    private CheckRegistry checkRegistry;
    private SettingsService settingsService;
    private MessageService messageService;
    private SqlStorageService storageService;
    private RedisSyncBridge redisSyncBridge;
    private DiscordWebhookService discordService;
    private RayTracePool rayTracePool;
    private StridePacketListener packetListener;
    private FlagService flagService;
    private DatasetRecorder datasetRecorder;
    private OnnxInferenceService onnxInferenceService;
    private ReplayService replayService;
    private PacketNpcReplayPlayer replayPlayer;
    private BanWaveService banWaveService;
    private ModeratorGuiManager guiManager;
    private PanelWebSocketClient panelClient;

    @Override
    public void onEnable() {
        Path dataDir = getDataFolder().toPath();
        this.scheduler = new SchedulerAdapter(this);
        this.playerRegistry = new PlayerRegistry();
        this.checkRegistry = new CheckRegistry();
        this.checkRegistry.registerDefaults();

        this.settingsService = new SettingsService(
                new YamlSettingsStore(dataDir.resolve("config.yml")),
                new ModuleDependencyGraph(),
                new PaperEventBridge()
        );
        this.settingsService.initialize(checkRegistry.all());

        StrideSettingsSnapshot snap = settingsService.snapshot();
        this.messageService = new MessageService(dataDir);
        this.messageService.load(snap.network().locale());

        this.storageService = new SqlStorageService(dataDir, snap.database());
        this.discordService = new DiscordWebhookService();
        this.redisSyncBridge = new RedisSyncBridge(
                snap.redis(),
                snap.network().serverId(),
                settingsService,
                this::dispatchRemoteAlert
        );
        this.redisSyncBridge.start();

        this.settingsService.addPersistenceHook((auditEntry, newSnap, propagate) -> {
            storageService.saveAuditEntryAsync(newSnap.network().serverId(), auditEntry);
            if (propagate) {
                redisSyncBridge.publishSettingChange(auditEntry);
            }
            if (panelClient != null) {
                panelClient.publishAuditEntry(auditEntry);
            }
        });

        this.flagService = new FlagService(
                settingsService,
                checkRegistry,
                new PaperEventBridge(),
                storageService,
                redisSyncBridge,
                discordService,
                this::dispatchLocalAlert,
                this::executePunishment
        );

        this.rayTracePool = new RayTracePool(Math.max(2, Runtime.getRuntime().availableProcessors() / 2));
        ServerOreBaseline oreBaseline = new ServerOreBaseline();
        AntiXrayService antiXrayService = new AntiXrayService(
                settingsService, flagService, rayTracePool, oreBaseline, StridePacketListener::sendBlockChangeToPlayer
        );
        AntiEspService antiEspService = new AntiEspService(
                settingsService, rayTracePool, new AntiEspService.EntityVisibilitySink() {
                    @Override
                    public void hideEntity(StridePlayer observer, int entityId) {
                        StridePacketListener.hideEntityFromPlayer(observer, entityId);
                    }

                    @Override
                    public void showEntity(StridePlayer observer, AntiEspService.EspEntityEntry entry) {
                        StridePacketListener.showEntityToPlayer(observer, entry);
                    }
                }
        );
        AntiFreecamService antiFreecamService = new AntiFreecamService(
                settingsService, flagService, rayTracePool, StridePacketListener::sendBlockChangeToPlayer
        );

        MitigationService mitigationService = new MitigationService(settingsService);
        MovementProcessor movementProcessor = new MovementProcessor(settingsService, flagService);
        CombatProcessor combatProcessor = new CombatProcessor(settingsService, flagService, mitigationService);
        WorldProcessor worldProcessor = new WorldProcessor(settingsService, flagService);
        worldProcessor.setOutOfLosListener(antiFreecamService::onOutOfLosInteraction);
        InventoryProcessor inventoryProcessor = new InventoryProcessor(settingsService, flagService);
        BadPacketsProcessor badPacketsProcessor = new BadPacketsProcessor(settingsService, flagService);
        ClientBrandTracker clientBrandTracker = new ClientBrandTracker(flagService);
        ExploitGuardProcessor exploitGuardProcessor = new ExploitGuardProcessor(settingsService, flagService);
        BotGuardService botGuardService = new BotGuardService(settingsService);

        this.datasetRecorder = new DatasetRecorder(dataDir);
        this.onnxInferenceService = new OnnxInferenceService(settingsService, flagService, mitigationService, getLogger());
        Path modelsDir = dataDir.resolve("models");
        extractBundledResourceIfMissing("models/combat_detector.onnx", modelsDir.resolve("combat_detector.onnx"));
        extractBundledResourceIfMissing("models/combat_detector.meta.json", modelsDir.resolve("combat_detector.meta.json"));
        this.onnxInferenceService.loadModel(modelsDir.resolve("combat_detector.onnx"), modelsDir.resolve("combat_detector.meta.json"));

        combatProcessor.addTelemetryListener(this.datasetRecorder);
        combatProcessor.addTelemetryListener(this.onnxInferenceService);

        this.replayService = new ReplayService(settingsService, dataDir);
        this.replayPlayer = new PacketNpcReplayPlayer(scheduler);
        PaperEventBridge eventBridge = new PaperEventBridge();
        this.banWaveService = new BanWaveService(
                settingsService,
                storageService,
                eventBridge,
                cmdLine -> {
                    if (cmdLine != null && !cmdLine.isBlank()) {
                        scheduler.runGlobal(() -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmdLine));
                    }
                }
        );
        this.guiManager = new ModeratorGuiManager(
                settingsService,
                checkRegistry,
                playerRegistry,
                banWaveService,
                replayService,
                replayPlayer,
                scheduler,
                messageService
        );

        this.packetListener = new StridePacketListener(
                playerRegistry,
                flagService,
                movementProcessor,
                combatProcessor,
                worldProcessor,
                inventoryProcessor,
                badPacketsProcessor,
                clientBrandTracker,
                antiXrayService,
                antiEspService,
                antiFreecamService,
                exploitGuardProcessor,
                botGuardService,
                replayService
        );
        this.packetListener.onSettingsReloaded(snap);
        this.settingsService.addLifecycleListener(packetListener);

        PacketEvents.getAPI().getEventManager().registerListener(packetListener);
        Bukkit.getPluginManager().registerEvents(
                new BukkitStateListener(playerRegistry, mitigationService, botGuardService, datasetRecorder, replayPlayer), this
        );
        Bukkit.getPluginManager().registerEvents(guiManager, this);

        var cmd = getCommand("ac");
        if (cmd != null) {
            StrideCommand executor = new StrideCommand(
                    settingsService, checkRegistry, playerRegistry, messageService, storageService, scheduler,
                    antiXrayService, datasetRecorder, onnxInferenceService, replayService, replayPlayer, banWaveService, guiManager
            );
            cmd.setExecutor(executor);
            cmd.setTabCompleter(executor);
        }

        PanelCommandHandler panelHandler = new PanelCommandHandler(
                settingsService,
                playerRegistry,
                storageService,
                antiXrayService,
                replayService,
                banWaveService,
                onnxInferenceService,
                new PanelCommandHandler.ServerRuntimeBridge() {
                    @Override
                    public double currentTps() {
                        try {
                            double[] tps = Bukkit.getTPS();
                            return tps.length > 0 ? Math.min(20.0, tps[0]) : 20.0;
                        } catch (UnsupportedOperationException e) {
                            return 20.0;
                        }
                    }

                    @Override
                    public double averageMspt() {
                        try {
                            return Bukkit.getAverageTickTime();
                        } catch (UnsupportedOperationException e) {
                            return 0.0;
                        }
                    }

                    @Override
                    public void executeConsoleCommand(String command) {
                        if (command != null && !command.isBlank()) {
                            scheduler.runGlobal(() -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command));
                        }
                    }
                }
        );
        this.panelClient = new PanelWebSocketClient(settingsService, panelHandler, getPluginMeta().getVersion(), getLogger());
        this.settingsService.addLifecycleListener(panelClient);
        this.panelClient.start();

        PaperConfigAuditor.audit(
                Bukkit.getWorldContainer().toPath(),
                getLogger(),
                snap.network().velocityNetworkMode(),
                snap.isModuleActiveAnywhere(ModuleId.BOT_GUARD)
        );

        // 20 Hz tick flush for coalesced entity/block transaction callbacks + 1 Hz idle ping heartbeat
        // Dispatched onto each player's Netty EventLoop so Ping IDs and TCP order stay strictly FIFO.
        scheduler.runAsyncTimer(() -> {
            for (StridePlayer sp : playerRegistry.all()) {
                StridePacketListener.runOnPlayerEventLoop(
                        sp.uuid(),
                        () -> sp.transactions().flushDeferred(TransactionTracker.TransactionKind.GENERIC)
                );
            }
        }, 50L, 50L);
        scheduler.runAsyncTimer(() -> {
            long now = System.nanoTime();
            for (StridePlayer sp : playerRegistry.all()) {
                StridePacketListener.runOnPlayerEventLoop(sp.uuid(), () -> {
                    if (sp.transactions().getPendingCount() < 64) {
                        sp.transactions().sendTransaction(TransactionTracker.TransactionKind.GENERIC, now, null);
                    }
                });
            }
        }, 1000L, 1000L);
        scheduler.runAsyncTimer(() -> banWaveService.tickScheduledWave(System.currentTimeMillis()), 60_000L, 60_000L);

        StrideProvider.register(new StrideApiImpl(getPluginMeta().getVersion(), settingsService, playerRegistry));
        getLogger().info("Stride Anticheat enabled (Folia=" + scheduler.isFolia()
                + ", backend=" + snap.database().backend()
                + ", redis=" + snap.redis().enabled() + ")");
    }

    @Override
    public void onDisable() {
        StrideProvider.register(null);
        if (packetListener != null) {
            PacketEvents.getAPI().getEventManager().unregisterListener(packetListener);
        }
        if (rayTracePool != null) {
            rayTracePool.close();
        }
        if (onnxInferenceService != null) {
            onnxInferenceService.close();
        }
        if (datasetRecorder != null) {
            datasetRecorder.close();
        }
        if (panelClient != null) {
            panelClient.close();
        }
        if (replayService != null) {
            replayService.close();
        }
        if (redisSyncBridge != null) {
            redisSyncBridge.close();
        }
        if (discordService != null) {
            discordService.close();
        }
        if (storageService != null) {
            storageService.close();
        }
        if (playerRegistry != null) {
            playerRegistry.all().forEach(p -> p.transactions().clear());
        }
    }

    private void dispatchLocalAlert(StrideFlagData data, String serverId) {
        if (panelClient != null) {
            panelClient.publishFlagAlert(data);
        }
        if (replayService != null) {
            StridePlayer sp = playerRegistry.get(data.playerId());
            if (sp != null) {
                replayService.captureOnFlag(sp, data.checkId(), System.currentTimeMillis());
            }
        }
        String formatted = messageService.getRaw("prefix") + messageService.format("alert-format", Map.of(
                "server", serverId,
                "player", data.playerName(),
                "check", data.checkDisplayName(),
                "mode", data.checkMode().token(),
                "vl", String.format("%.1f", data.vl()),
                "max_vl", String.format("%.1f", data.maxVl()),
                "ping", Long.toString(data.pingMs()),
                "details", data.details() == null ? "" : data.details()
        ));
        sendAlertComponent(MM.deserialize(formatted));
    }

    private void dispatchRemoteAlert(RedisSyncBridge.SyncAlertMessage msg) {
        String formatted = messageService.getRaw("prefix") + messageService.format("alert-format", Map.of(
                "server", msg.serverId(),
                "player", msg.playerName(),
                "check", msg.checkId(),
                "mode", "network",
                "vl", String.format("%.1f", msg.vl()),
                "max_vl", "-",
                "ping", Long.toString(msg.pingMs()),
                "details", msg.details() == null ? "" : msg.details()
        ));
        sendAlertComponent(MM.deserialize(formatted));
    }

    private void sendAlertComponent(Component component) {
        for (StridePlayer sp : playerRegistry.all()) {
            if (!sp.isAlertsEnabled()) {
                continue;
            }
            Player bukkitPlayer = Bukkit.getPlayer(sp.uuid());
            if (bukkitPlayer != null && bukkitPlayer.hasPermission("ac.alerts")) {
                bukkitPlayer.sendMessage(component);
            }
        }
    }

    private void executePunishment(StridePlayer sp, StridePunishData data) {
        if (panelClient != null) {
            panelClient.publishPunish(data);
        }
        Player bukkitPlayer = Bukkit.getPlayer(sp.uuid());
        switch (data.actionType()) {
            case KICK -> {
                if (bukkitPlayer != null) {
                    scheduler.runForEntity(bukkitPlayer, () ->
                            bukkitPlayer.kick(MM.deserialize("<red>[Stride] " + data.reason() + "</red>"))
                    );
                }
            }
            case BAN, COMMAND -> {
                if (!data.command().isBlank()) {
                    scheduler.runGlobal(() -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), data.command()));
                }
            }
            case SETBACK -> {
                if (bukkitPlayer != null && sp.getModuleState(ModuleId.MOVEMENT) instanceof MovementState st && st.hasSafePosition) {
                    long now = System.currentTimeMillis();
                    if (now - sp.lastSetbackMillis() >= 150L) {
                        sp.markSetback(now);
                        sp.markSetbackTeleportExpected(now);
                        double sx = st.safeX, sy = st.safeY, sz = st.safeZ;
                        float syaw = st.safeYaw, spitch = st.safePitch;
                        st.velX = 0.0;
                        st.velY = 0.0;
                        st.velZ = 0.0;
                        st.vehicleVelX = 0.0;
                        st.vehicleVelY = 0.0;
                        st.vehicleVelZ = 0.0;
                        scheduler.runForEntity(bukkitPlayer, () -> {
                            Location target = new Location(bukkitPlayer.getWorld(), sx, sy, sz, syaw, spitch);
                            org.bukkit.entity.Entity vehicle = bukkitPlayer.getVehicle();
                            if (vehicle != null && vehicle.isValid()) {
                                bukkitPlayer.leaveVehicle();
                                vehicle.setVelocity(new org.bukkit.util.Vector(0, 0, 0));
                                vehicle.teleportAsync(target);
                            }
                            bukkitPlayer.setVelocity(new org.bukkit.util.Vector(0, 0, 0));
                            bukkitPlayer.teleportAsync(target);
                        });
                    }
                }
            }
            case BAN_WAVE -> {
                if (banWaveService != null) {
                    banWaveService.enqueue(sp, data);
                }
            }
            case ALERT -> {
            }
        }
    }

    private void extractBundledResourceIfMissing(String resourcePath, Path destination) {
        if (Files.exists(destination)) {
            return;
        }
        try (InputStream in = getResource(resourcePath)) {
            if (in == null) {
                return;
            }
            Files.createDirectories(destination.getParent());
            Files.copy(in, destination);
        } catch (Exception e) {
            getLogger().fine("Could not extract bundled resource " + resourcePath + ": " + e.getMessage());
        }
    }
}
