package com.stride.anticheat.paper.command;

import com.stride.anticheat.api.CheckDescriptor;
import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.core.i18n.MessageService;
import com.stride.anticheat.core.ml.DatasetRecorder;
import com.stride.anticheat.core.ml.MlModelMetadata;
import com.stride.anticheat.core.ml.OnnxInferenceService;
import com.stride.anticheat.core.occlusion.AntiXrayService;
import com.stride.anticheat.core.player.PlayerRegistry;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.registry.CheckRegistry;
import com.stride.anticheat.core.replay.ReplayRecording;
import com.stride.anticheat.core.replay.ReplayService;
import com.stride.anticheat.core.settings.ActorContext;
import com.stride.anticheat.core.settings.SettingsMutation;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.storage.SqlStorageService;
import com.stride.anticheat.core.violations.BanWaveEntry;
import com.stride.anticheat.core.violations.BanWaveService;
import com.stride.anticheat.core.violations.ViolationRecord;
import com.stride.anticheat.paper.gui.ModeratorGuiManager;
import com.stride.anticheat.paper.replay.PacketNpcReplayPlayer;
import com.stride.anticheat.paper.scheduler.SchedulerAdapter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Unified /ac command handler for moderation and administration.
 */
public final class StrideCommand implements CommandExecutor, TabCompleter {
    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    private final SettingsService settingsService;
    private final CheckRegistry checkRegistry;
    private final PlayerRegistry playerRegistry;
    private final MessageService messages;
    private final @Nullable SqlStorageService storage;
    private final SchedulerAdapter scheduler;
    private final AntiXrayService antiXrayService;
    private final DatasetRecorder datasetRecorder;
    private final OnnxInferenceService onnxInferenceService;
    private final ReplayService replayService;
    private final PacketNpcReplayPlayer replayPlayer;
    private final BanWaveService banWaveService;
    private final ModeratorGuiManager guiManager;

    public StrideCommand(
            SettingsService settingsService,
            CheckRegistry checkRegistry,
            PlayerRegistry playerRegistry,
            MessageService messages,
            @Nullable SqlStorageService storage,
            SchedulerAdapter scheduler,
            AntiXrayService antiXrayService,
            DatasetRecorder datasetRecorder,
            OnnxInferenceService onnxInferenceService,
            ReplayService replayService,
            PacketNpcReplayPlayer replayPlayer,
            BanWaveService banWaveService,
            ModeratorGuiManager guiManager
    ) {
        this.settingsService = settingsService;
        this.checkRegistry = checkRegistry;
        this.playerRegistry = playerRegistry;
        this.messages = messages;
        this.storage = storage;
        this.scheduler = scheduler;
        this.antiXrayService = antiXrayService;
        this.datasetRecorder = datasetRecorder;
        this.onnxInferenceService = onnxInferenceService;
        this.replayService = replayService;
        this.replayPlayer = replayPlayer;
        this.banWaveService = banWaveService;
        this.guiManager = guiManager;
    }

    @Override
    public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label, @NotNull String[] args) {
        if (args.length == 0) {
            sendHelp(sender);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "alerts" -> handleAlerts(sender);
            case "toggle" -> handleToggle(sender, args);
            case "reload" -> handleReload(sender);
            case "status", "modules" -> handleStatus(sender, args);
            case "info" -> handleInfo(sender, args);
            case "logs" -> handleLogs(sender, args);
            case "xray" -> handleXray(sender, args);
            case "record" -> handleRecord(sender, args);
            case "replay" -> handleReplay(sender, args);
            case "gui", "menu" -> handleGui(sender);
            case "banwave" -> handleBanWave(sender, args);
            case "rollback" -> handleRollback(sender, args);
            default -> sendHelp(sender);
        }
        return true;
    }

    private void handleAlerts(CommandSender sender) {
        if (!sender.hasPermission("ac.alerts")) {
            sendPrefixed(sender, "no-permission", Map.of());
            return;
        }
        if (!(sender instanceof Player player)) {
            sendPrefixed(sender, "player-only", Map.of());
            return;
        }
        StridePlayer sp = playerRegistry.get(player.getUniqueId());
        if (sp == null) {
            return;
        }
        boolean enabled = sp.toggleAlerts();
        sendPrefixed(sender, enabled ? "alerts-enabled" : "alerts-disabled", Map.of());
    }

    private void handleToggle(CommandSender sender, String[] args) {
        if (!sender.hasPermission("ac.admin")) {
            sendPrefixed(sender, "no-permission", Map.of());
            return;
        }
        if (args.length < 3) {
            sendPrefixed(sender, "toggle-invalid", Map.of("target", args.length >= 2 ? args[1] : ""));
            return;
        }
        String target = args[1];
        String modeToken = args[2];
        String world = args.length >= 4 ? args[3] : null;
        ActorContext actor = ActorContext.of(sender.getName(), "COMMAND");

        ModuleId module = ModuleId.fromKey(target);
        if (module != null) {
            CheckMode parsed = CheckMode.fromToken(modeToken);
            if (parsed == null) {
                sendPrefixed(sender, "toggle-invalid", Map.of("target", target));
                return;
            }
            boolean enabled = parsed != CheckMode.OFF;
            SettingsService.MutationOutcome outcome = settingsService.applyMutation(
                    new SettingsMutation.SetModuleEnabled(module, enabled, world),
                    actor
            );
            sendPrefixed(sender, "toggle-success", Map.of(
                    "target", module.key() + (world != null ? "@" + world : ""),
                    "value", enabled ? "on" : "off",
                    "revision", Long.toString(outcome.revision())
            ));
            if (!outcome.affectedDependents().isEmpty()) {
                String deps = outcome.affectedDependents().stream()
                        .map(ModuleId::displayName)
                        .collect(Collectors.joining(", "));
                sendPrefixed(sender, "toggle-dependency-warning", Map.of("dependents", deps));
            }
            return;
        }

        if (checkRegistry.get(target) != null) {
            CheckMode mode = CheckMode.fromToken(modeToken);
            if (mode == null) {
                sendPrefixed(sender, "toggle-invalid", Map.of("target", target));
                return;
            }
            SettingsService.MutationOutcome outcome = settingsService.applyMutation(
                    new SettingsMutation.SetCheckMode(target, mode, world),
                    actor
            );
            sendPrefixed(sender, "toggle-success", Map.of(
                    "target", target + (world != null ? "@" + world : ""),
                    "value", mode.token(),
                    "revision", Long.toString(outcome.revision())
            ));
            return;
        }

        sendPrefixed(sender, "toggle-invalid", Map.of("target", target));
    }

    private void handleReload(CommandSender sender) {
        if (!sender.hasPermission("ac.admin")) {
            sendPrefixed(sender, "no-permission", Map.of());
            return;
        }
        SettingsService.MutationOutcome outcome = settingsService.reloadFromStore(ActorContext.of(sender.getName(), "COMMAND"));
        messages.load(settingsService.snapshot().network().locale());
        sendPrefixed(sender, "reload-success", Map.of("revision", Long.toString(outcome.revision())));
    }

    private void handleStatus(CommandSender sender, String[] args) {
        if (!sender.hasPermission("ac.mod") && !sender.hasPermission("ac.admin")) {
            sendPrefixed(sender, "no-permission", Map.of());
            return;
        }
        String world = args.length >= 2 ? args[1] : null;
        StrideSettingsSnapshot snap = settingsService.snapshot();
        sender.sendMessage(MM.deserialize(messages.getRaw("prefix")
                + "<aqua>Status (rev #" + snap.revision() + (world != null ? ", world=" + world : "")
                + ", folia=" + scheduler.isFolia() + "):</aqua>"));
        for (ModuleId module : ModuleId.values()) {
            boolean enabled = snap.isModuleEnabled(module, world);
            String state = enabled ? "<green>ON</green>" : "<red>OFF</red>";
            sender.sendMessage(MM.deserialize("<gray>• <white>" + module.key() + "</white>: " + state + "</gray>"));
        }
        MlModelMetadata mlMeta = onnxInferenceService.metadata();
        String mlStatus = onnxInferenceService.isModelLoaded()
                ? "<green>" + mlMeta.modelName() + "</green> (AUC=" + String.format("%.3f", mlMeta.rocAuc())
                + ", FP/h=" + String.format("%.1f", mlMeta.fpPerHour())
                + ", runs=" + onnxInferenceService.totalInferences() + ")"
                : "<yellow>unloaded</yellow>";
        sender.sendMessage(MM.deserialize("<gray>• ML Model: " + mlStatus + "</gray>"));
    }

    private void handleInfo(CommandSender sender, String[] args) {
        if (!sender.hasPermission("ac.mod")) {
            sendPrefixed(sender, "no-permission", Map.of());
            return;
        }
        if (args.length < 2) {
            sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<red>/ac info <player></red>"));
            return;
        }
        StridePlayer target = playerRegistry.getByName(args[1]);
        if (target == null) {
            sendPrefixed(sender, "player-not-found", Map.of("player", args[1]));
            return;
        }
        StrideSettingsSnapshot snap = settingsService.snapshot();
        long now = System.currentTimeMillis();
        double totalVl = target.violations().getTotalVl(snap.checks(), now);
        boolean exempt = target.exemptions().isExempt(snap.exemptions(), now);
        sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<aqua>Info: <white>" + target.name() + "</white></aqua>"));
        sender.sendMessage(MM.deserialize("<gray>• World: <white>" + target.worldName()
                + "</white> | Brand: <white>" + target.clientBrand() + "</white></gray>"));
        sender.sendMessage(MM.deserialize("<gray>• Ping: <white>" + target.transactions().getSmoothedRttMs()
                + "ms</white> (last=" + target.transactions().getLastRttMs()
                + "ms, jitter=" + String.format("%.2f", target.transactions().getJitterMs())
                + "ms, pendingTx=" + target.transactions().getPendingCount() + ")</gray>"));
        sender.sendMessage(MM.deserialize("<gray>• Total VL: <yellow>" + String.format("%.1f", totalVl)
                + "</yellow> | Exempt: <white>" + exempt + "</white></gray>"));
    }

    private void handleLogs(CommandSender sender, String[] args) {
        if (!sender.hasPermission("ac.mod")) {
            sendPrefixed(sender, "no-permission", Map.of());
            return;
        }
        if (args.length < 2) {
            sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<red>/ac logs <player> [page]</red>"));
            return;
        }
        if (storage == null) {
            sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<red>Storage is not initialized.</red>"));
            return;
        }
        String targetName = args[1];
        int page = 1;
        if (args.length >= 3) {
            try {
                page = Math.max(1, Integer.parseInt(args[2]));
            } catch (NumberFormatException ignored) {
            }
        }
        int limit = 10;
        int offset = (page - 1) * limit;
        StridePlayer online = playerRegistry.getByName(targetName);
        var uuid = online != null ? online.uuid() : Bukkit.getOfflinePlayer(targetName).getUniqueId();
        int finalPage = page;

        storage.queryViolationsAsync(uuid, limit, offset).thenAccept(records -> {
            Runnable reply = () -> {
                if (records.isEmpty()) {
                    sendPrefixed(sender, "logs-empty", Map.of("player", targetName));
                    return;
                }
                sendPrefixed(sender, "logs-header", Map.of("player", targetName, "page", Integer.toString(finalPage)));
                for (ViolationRecord r : records) {
                    sendPrefixedRaw(sender, "logs-entry", Map.of(
                            "time", TIME_FMT.format(Instant.ofEpochMilli(r.timestampMillis())),
                            "check", r.checkId(),
                            "vl", String.format("%.1f", r.vl()),
                            "ping", Long.toString(r.pingMs()),
                            "details", r.details()
                    ));
                }
            };
            if (sender instanceof Player p) {
                scheduler.runForEntity(p, reply);
            } else {
                scheduler.runGlobal(reply);
            }
        });
    }

    private void handleXray(CommandSender sender, String[] args) {
        if (!sender.hasPermission("ac.mod") && !sender.hasPermission("ac.admin")) {
            sendPrefixed(sender, "no-permission", Map.of());
            return;
        }
        if (args.length < 2) {
            sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<red>/ac xray <player> [tp <index>]</red>"));
            return;
        }
        StridePlayer target = playerRegistry.getByName(args[1]);
        if (target == null) {
            sendPrefixed(sender, "player-not-found", Map.of("player", args[1]));
            return;
        }
        AntiXrayService.XrayReport report = antiXrayService.buildReport(target);
        if (report == null) {
            sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<gray>No X-ray mining data recorded for <white>" + target.name() + "</white>.</gray>"));
            return;
        }
        if (args.length >= 4 && "tp".equalsIgnoreCase(args[2]) && sender instanceof Player mod) {
            try {
                int idx = Integer.parseInt(args[3]);
                var spots = report.suspiciousSpots();
                if (idx >= 0 && idx < spots.size()) {
                    var spot = spots.get(idx);
                    World world = Bukkit.getWorld(target.worldName());
                    if (world != null) {
                        scheduler.runForEntity(mod, () ->
                                mod.teleportAsync(new Location(world, spot.x() + 0.5, spot.y() + 1.0, spot.z() + 0.5))
                        );
                        sender.sendMessage(MM.deserialize(messages.getRaw("prefix")
                                + "<green>Teleported to spot #" + idx + " (" + spot.x() + ", " + spot.y() + ", " + spot.z() + ")</green>"));
                    }
                    return;
                }
            } catch (NumberFormatException ignored) {
            }
            sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<red>Invalid spot index.</red>"));
            return;
        }

        sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<aqua>X-ray Report: <white>" + report.playerName() + "</white></aqua>"));
        sender.sendMessage(MM.deserialize("<gray>• Mined: ores=<yellow>" + report.totalOres()
                + "</yellow>, stone=<white>" + report.totalStone()
                + "</white> (" + String.format("%.2f%%", report.overallOreRatio())
                + ") | Blind=<red>" + report.blindOres()
                + "</red> | Honeypots=<dark_red>" + report.honeypotHits() + "</dark_red></gray>"));
        for (String band : report.yBandSummaries()) {
            sender.sendMessage(MM.deserialize("<gray>• " + band + "</gray>"));
        }
        var spots = report.suspiciousSpots();
        for (int i = 0; i < spots.size(); i++) {
            var s = spots.get(i);
            sender.sendMessage(MM.deserialize("<gray>• [#" + i + "] <white>" + s.blockName() + "</white> at ("
                    + s.x() + "," + s.y() + "," + s.z() + ") - " + s.reason() + " (/ac xray " + target.name() + " tp " + i + ")</gray>"));
        }
    }

    private void handleRecord(CommandSender sender, String[] args) {
        if (!sender.hasPermission("ac.admin")) {
            sendPrefixed(sender, "no-permission", Map.of());
            return;
        }
        if (args.length < 3) {
            sendPrefixed(sender, "record-invalid", Map.of());
            return;
        }
        StridePlayer target = playerRegistry.getByName(args[1]);
        if (target == null) {
            sendPrefixed(sender, "player-not-found", Map.of("player", args[1]));
            return;
        }
        String mode = args[2].toLowerCase(Locale.ROOT);
        if ("stop".equals(mode)) {
            DatasetRecorder.RecordingInfo stopped = datasetRecorder.stopRecording(target.uuid());
            if (stopped == null) {
                sendPrefixed(sender, "record-not-active", Map.of("player", target.name()));
            } else {
                sendPrefixed(sender, "record-stopped", Map.of(
                        "player", stopped.playerName(),
                        "count", Long.toString(stopped.sampleCount())
                ));
            }
            return;
        }
        if (!"legit".equals(mode) && !"cheat".equals(mode)) {
            sendPrefixed(sender, "record-invalid", Map.of());
            return;
        }
        try {
            DatasetRecorder.RecordingInfo started = datasetRecorder.startRecording(target.uuid(), target.name(), mode);
            sendPrefixed(sender, "record-started", Map.of(
                    "player", started.playerName(),
                    "label", started.label(),
                    "file", started.filePath().getFileName().toString()
            ));
        } catch (Exception e) {
            sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<red>Failed to start ML recording: " + e.getMessage() + "</red>"));
        }
    }

    private void handleGui(CommandSender sender) {
        if (!sender.hasPermission("ac.mod") && !sender.hasPermission("ac.admin")) {
            sendPrefixed(sender, "no-permission", Map.of());
            return;
        }
        if (!(sender instanceof Player viewer)) {
            sendPrefixed(sender, "player-only", Map.of());
            return;
        }
        guiManager.openMainMenu(viewer);
    }

    private void handleReplay(CommandSender sender, String[] args) {
        if (!sender.hasPermission("ac.mod") && !sender.hasPermission("ac.admin")) {
            sendPrefixed(sender, "no-permission", Map.of());
            return;
        }
        if (!(sender instanceof Player viewer)) {
            sendPrefixed(sender, "player-only", Map.of());
            return;
        }
        if (args.length < 2) {
            sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<red>/ac replay <player|replayId|stop|list [player]></red>"));
            return;
        }
        String sub = args[1];
        if ("stop".equalsIgnoreCase(sub)) {
            boolean stopped = replayPlayer.stopReplay(viewer.getUniqueId());
            sender.sendMessage(MM.deserialize(messages.getRaw("prefix")
                    + (stopped ? "<yellow>Replay playback stopped.</yellow>" : "<gray>No active replay playback.</gray>")));
            return;
        }
        if ("list".equalsIgnoreCase(sub)) {
            String filter = args.length >= 3 ? args[2] : "";
            List<String> list = replayService.listReplays(filter);
            sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<aqua>Saved Replays (" + list.size() + "):</aqua>"));
            for (int i = 0; i < Math.min(10, list.size()); i++) {
                sender.sendMessage(MM.deserialize("<gray>• <white>" + list.get(i) + "</white></gray>"));
            }
            return;
        }
        ReplayRecording rec = replayService.loadReplay(sub);
        if (rec == null) {
            sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<yellow>No saved replay found for <white>" + sub + "</white>.</yellow>"));
            return;
        }
        if (replayPlayer.startReplay(viewer, rec)) {
            sender.sendMessage(MM.deserialize(messages.getRaw("prefix")
                    + "<green>Playing replay <white>" + rec.replayId() + "</white> (" + rec.frames().size()
                    + " frames, trigger=" + rec.triggerCheckId() + "). Use /ac replay stop to cancel.</green>"));
        } else {
            sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<red>Could not spawn packet NPC replay.</red>"));
        }
    }

    private void handleBanWave(CommandSender sender, String[] args) {
        if (!sender.hasPermission("ac.mod") && !sender.hasPermission("ac.admin")) {
            sendPrefixed(sender, "no-permission", Map.of());
            return;
        }
        String sub = args.length >= 2 ? args[1].toLowerCase(Locale.ROOT) : "list";
        switch (sub) {
            case "list" -> {
                List<BanWaveEntry> pending = banWaveService.listPending();
                sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<gold>Ban Wave Queue (" + pending.size() + " pending):</gold>"));
                for (BanWaveEntry e : pending) {
                    sender.sendMessage(MM.deserialize("<gray>• [#" + e.id() + "] <white>" + e.playerName()
                            + "</white> (" + e.checkId() + ") - " + e.reason() + "</gray>"));
                }
            }
            case "run" -> {
                if (!sender.hasPermission("ac.admin")) {
                    sendPrefixed(sender, "no-permission", Map.of());
                    return;
                }
                int count = banWaveService.executeWave();
                sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<green>Ban wave executed (" + count + " bans).</green>"));
            }
            case "cancel" -> {
                if (!sender.hasPermission("ac.admin")) {
                    sendPrefixed(sender, "no-permission", Map.of());
                    return;
                }
                if (args.length < 3) {
                    sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<red>/ac banwave cancel <id|player></red>"));
                    return;
                }
                boolean ok;
                try {
                    ok = banWaveService.cancelById(Long.parseLong(args[2]));
                } catch (NumberFormatException ignored) {
                    ok = banWaveService.cancelByPlayerName(args[2]);
                }
                sender.sendMessage(MM.deserialize(messages.getRaw("prefix")
                        + (ok ? "<green>Cancelled queued ban.</green>" : "<red>Pending entry not found.</red>")));
            }
            default -> sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<red>/ac banwave <list|run|cancel <id|player>></red>"));
        }
    }

    private void handleRollback(CommandSender sender, String[] args) {
        if (!sender.hasPermission("ac.admin")) {
            sendPrefixed(sender, "no-permission", Map.of());
            return;
        }
        if (args.length < 2) {
            sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<red>/ac rollback <revision></red>"));
            return;
        }
        try {
            long rev = Long.parseLong(args[1]);
            SettingsService.MutationOutcome outcome = settingsService.rollbackToRevision(rev, ActorContext.of(sender.getName(), "COMMAND"));
            sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + (outcome.success() ? "<green>" : "<red>") + outcome.message()));
        } catch (NumberFormatException e) {
            sender.sendMessage(MM.deserialize(messages.getRaw("prefix") + "<red>Invalid revision number.</red>"));
        }
    }

    private void sendHelp(CommandSender sender) {
        sender.sendMessage(MM.deserialize(messages.getRaw("prefix")
                + "<aqua>/ac <alerts | toggle | reload | status | info | logs | xray | replay | record | gui | banwave | rollback></aqua>"));
    }

    private void sendPrefixed(CommandSender sender, String key, Map<String, String> placeholders) {
        Component comp = MM.deserialize(messages.getRaw("prefix") + messages.format(key, placeholders));
        sender.sendMessage(comp);
    }

    private void sendPrefixedRaw(CommandSender sender, String key, Map<String, String> placeholders) {
        sender.sendMessage(MM.deserialize(messages.format(key, placeholders)));
    }

    @Override
    public @Nullable List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String alias, @NotNull String[] args) {
        if (args.length == 1) {
            return filterPrefix(List.of("alerts", "toggle", "reload", "status", "info", "logs", "xray", "replay", "record", "gui", "banwave", "rollback"), args[0]);
        }
        if (args.length == 2) {
            String sub = args[0].toLowerCase(Locale.ROOT);
            if ("toggle".equals(sub)) {
                List<String> targets = new ArrayList<>();
                Arrays.stream(ModuleId.values()).map(ModuleId::key).forEach(targets::add);
                checkRegistry.all().stream().map(CheckDescriptor::id).forEach(targets::add);
                return filterPrefix(targets, args[1]);
            }
            if ("info".equals(sub) || "logs".equals(sub) || "xray".equals(sub) || "record".equals(sub)) {
                return filterPrefix(playerRegistry.all().stream().map(StridePlayer::name).toList(), args[1]);
            }
            if ("replay".equals(sub)) {
                List<String> opts = new ArrayList<>(List.of("stop", "list"));
                opts.addAll(replayService.listReplays(""));
                playerRegistry.all().stream().map(StridePlayer::name).forEach(opts::add);
                return filterPrefix(opts, args[1]);
            }
            if ("banwave".equals(sub)) {
                return filterPrefix(List.of("list", "run", "cancel"), args[1]);
            }
            if ("status".equals(sub)) {
                return filterPrefix(Bukkit.getWorlds().stream().map(World::getName).toList(), args[1]);
            }
        }
        if (args.length == 3 && "toggle".equalsIgnoreCase(args[0])) {
            return filterPrefix(List.of("on", "off", "alerts"), args[2]);
        }
        if (args.length == 3 && "record".equalsIgnoreCase(args[0])) {
            return filterPrefix(List.of("legit", "cheat", "stop"), args[2]);
        }
        if (args.length == 4 && "toggle".equalsIgnoreCase(args[0])) {
            return filterPrefix(Bukkit.getWorlds().stream().map(World::getName).toList(), args[3]);
        }
        return List.of();
    }

    private static List<String> filterPrefix(List<String> candidates, String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        return candidates.stream()
                .filter(c -> c.toLowerCase(Locale.ROOT).startsWith(lower))
                .toList();
    }
}
