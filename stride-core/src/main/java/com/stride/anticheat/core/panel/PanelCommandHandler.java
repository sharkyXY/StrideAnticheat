package com.stride.anticheat.core.panel;

import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.core.ml.MlModelMetadata;
import com.stride.anticheat.core.ml.OnnxInferenceService;
import com.stride.anticheat.core.occlusion.AntiXrayService;
import com.stride.anticheat.core.player.PlayerRegistry;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.replay.ReplayRecording;
import com.stride.anticheat.core.replay.ReplayService;
import com.stride.anticheat.core.settings.ActorContext;
import com.stride.anticheat.core.settings.SettingsAuditEntry;
import com.stride.anticheat.core.settings.SettingsMutation;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.storage.SqlStorageService;
import com.stride.anticheat.core.violations.BanWaveEntry;
import com.stride.anticheat.core.violations.BanWaveService;
import com.stride.anticheat.core.violations.ViolationRecord;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Dispatches PROTOCOL_v1 commands received from the Web Panel strictly through unified
 * plugin services (SettingsService, SqlStorageService, ReplayService, BanWaveService, etc.).
 */
public final class PanelCommandHandler {
    public interface ServerRuntimeBridge {
        double currentTps();

        double averageMspt();

        void executeConsoleCommand(String command);
    }

    private final SettingsService settingsService;
    private final PlayerRegistry playerRegistry;
    private final @Nullable SqlStorageService storage;
    private final @Nullable AntiXrayService antiXrayService;
    private final @Nullable ReplayService replayService;
    private final @Nullable BanWaveService banWaveService;
    private final @Nullable OnnxInferenceService mlService;
    private final ServerRuntimeBridge runtimeBridge;
    private final ConcurrentHashMap<String, AtomicLong> flagsByCheck = new ConcurrentHashMap<>();

    public PanelCommandHandler(
            SettingsService settingsService,
            PlayerRegistry playerRegistry,
            @Nullable SqlStorageService storage,
            @Nullable AntiXrayService antiXrayService,
            @Nullable ReplayService replayService,
            @Nullable BanWaveService banWaveService,
            @Nullable OnnxInferenceService mlService,
            ServerRuntimeBridge runtimeBridge
    ) {
        this.settingsService = settingsService;
        this.playerRegistry = playerRegistry;
        this.storage = storage;
        this.antiXrayService = antiXrayService;
        this.replayService = replayService;
        this.banWaveService = banWaveService;
        this.mlService = mlService;
        this.runtimeBridge = runtimeBridge;
    }

    public void recordFlagMetric(String checkId) {
        flagsByCheck.computeIfAbsent(checkId, k -> new AtomicLong()).incrementAndGet();
    }

    public Map<String, Object> buildStatsPayload() {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        Runtime rt = Runtime.getRuntime();
        long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L);
        long maxMb = rt.maxMemory() / (1024L * 1024L);

        List<String> activeMods = new ArrayList<>();
        for (ModuleId mod : ModuleId.values()) {
            if (snap.isModuleActiveAnywhere(mod)) {
                activeMods.add(mod.key());
            }
        }

        Map<String, Long> checkCounts = new LinkedHashMap<>();
        flagsByCheck.forEach((k, v) -> checkCounts.put(k, v.get()));

        Map<String, Object> ml = new LinkedHashMap<>();
        if (mlService != null) {
            MlModelMetadata meta = mlService.metadata();
            ml.put("modelLoaded", mlService.isModelLoaded());
            ml.put("modelName", meta.modelName());
            ml.put("rocAuc", meta.rocAuc());
            ml.put("precision", meta.precision());
            ml.put("recall", meta.recall());
            ml.put("fpPerHour", meta.fpPerHour());
            ml.put("totalInferences", mlService.totalInferences());
            ml.put("avgInferenceMicros", mlService.avgInferenceMicros());
        } else {
            ml.put("modelLoaded", false);
        }

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("serverId", snap.network().serverId());
        m.put("tps", runtimeBridge.currentTps());
        m.put("mspt", runtimeBridge.averageMspt());
        m.put("usedMemoryMb", usedMb);
        m.put("maxMemoryMb", maxMb);
        m.put("onlinePlayers", playerRegistry.all().size());
        m.put("activeModules", activeMods);
        m.put("flagsByCheck", checkCounts);
        m.put("mlMetrics", ml);
        return m;
    }

    public Map<String, Object> handleCommand(PanelProtocolV1.Envelope env) {
        Map<String, Object> p = env.payload() != null ? env.payload() : Map.of();
        String actorName = str(p.get("actor"), "web:panel");
        ActorContext actor = ActorContext.of(actorName, "WEB_PANEL");

        return switch (env.type()) {
            case "get_settings" -> ok(env.type(), "ok",
                    PanelProtocolV1.sanitizeSettingsForPanel(settingsService.snapshot()));
            case "toggle_module" -> handleToggleModule(env.type(), p, actor);
            case "toggle_check" -> handleToggleCheck(env.type(), p, actor);
            case "set_thresholds" -> handleSetThresholds(env.type(), p, actor);
            case "reload" -> {
                var out = settingsService.reloadFromStore(actor);
                yield result(env.type(), out.success(), out.message(), Map.of("revision", out.revision()));
            }
            case "rollback" -> {
                long rev = numLong(p.get("revision"), -1L);
                var out = settingsService.rollbackToRevision(rev, actor);
                yield result(env.type(), out.success(), out.message(), Map.of("revision", out.revision(), "restoredFromRevision", rev));
            }
            case "get_audit_log" -> handleAuditLog(env.type(), p);
            case "get_players" -> handleGetPlayers(env.type());
            case "get_player_profile" -> handlePlayerProfile(env.type(), p);
            case "get_replay" -> handleGetReplay(env.type(), p);
            case "ban" -> handleModerationCommand(env.type(), "ban", p);
            case "unban" -> handleModerationCommand(env.type(), "pardon", p);
            case "kick" -> handleModerationCommand(env.type(), "kick", p);
            case "banwave_list" -> handleBanWaveList(env.type());
            case "banwave_cancel" -> handleBanWaveCancel(env.type(), p);
            case "banwave_execute" -> handleBanWaveExecute(env.type());
            case "get_stats" -> ok(env.type(), "ok", buildStatsPayload());
            default -> fail(env.type(), "Unknown protocol command: " + env.type());
        };
    }

    private Map<String, Object> handleToggleModule(String type, Map<String, Object> p, ActorContext actor) {
        ModuleId mod = ModuleId.fromKey(str(p.get("module"), ""));
        if (mod == null) {
            return fail(type, "Unknown module: " + p.get("module"));
        }
        boolean enabled = Boolean.TRUE.equals(p.get("enabled"));
        String world = strNullable(p.get("world"));
        var out = settingsService.applyMutation(new SettingsMutation.SetModuleEnabled(mod, enabled, world), actor);
        List<String> deps = out.affectedDependents().stream().map(ModuleId::key).toList();
        return result(type, out.success(), out.message(), Map.of(
                "revision", out.revision(),
                "module", mod.key(),
                "enabled", enabled,
                "affectedDependents", deps
        ));
    }

    private Map<String, Object> handleToggleCheck(String type, Map<String, Object> p, ActorContext actor) {
        String checkId = str(p.get("checkId"), "");
        CheckMode mode = CheckMode.fromToken(str(p.get("mode"), ""));
        if (checkId.isEmpty() || mode == null) {
            return fail(type, "Invalid checkId or mode");
        }
        String world = strNullable(p.get("world"));
        var out = settingsService.applyMutation(new SettingsMutation.SetCheckMode(checkId, mode, world), actor);
        return result(type, out.success(), out.message(), Map.of(
                "revision", out.revision(),
                "checkId", checkId,
                "mode", mode.token()
        ));
    }

    private Map<String, Object> handleSetThresholds(String type, Map<String, Object> p, ActorContext actor) {
        String checkId = str(p.get("checkId"), "");
        if (checkId.isEmpty()) {
            return fail(type, "Missing checkId");
        }
        Double maxVl = numDouble(p.get("maxVl"));
        Double bufThresh = numDouble(p.get("bufferThreshold"));
        Double bufDecay = numDouble(p.get("bufferDecay"));
        Double vlDecay = numDouble(p.get("vlDecayPerSecond"));
        String world = strNullable(p.get("world"));
        var out = settingsService.applyMutation(
                new SettingsMutation.SetCheckThresholds(checkId, maxVl, bufThresh, bufDecay, vlDecay, world),
                actor
        );
        var updated = settingsService.snapshot().effectiveCheck(checkId, world);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("revision", out.revision());
        data.put("checkId", checkId);
        if (updated != null) {
            data.put("maxVl", updated.maxVl());
            data.put("bufferThreshold", updated.bufferThreshold());
            data.put("bufferDecay", updated.bufferDecay());
            data.put("vlDecayPerSecond", updated.vlDecayPerSecond());
        }
        return result(type, out.success(), out.message(), data);
    }

    private Map<String, Object> handleAuditLog(String type, Map<String, Object> p) {
        int limit = (int) Math.max(1, Math.min(200, numLong(p.get("limit"), 50)));
        List<SettingsAuditEntry> history = settingsService.getAuditHistory();
        List<Map<String, Object>> entries = new ArrayList<>();
        for (int i = 0; i < Math.min(limit, history.size()); i++) {
            entries.add(PanelProtocolV1.auditToPayload(history.get(i)));
        }
        return ok(type, "ok", Map.of("entries", entries));
    }

    private Map<String, Object> handleGetPlayers(String type) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        long now = System.currentTimeMillis();
        List<Map<String, Object>> list = new ArrayList<>();
        for (StridePlayer sp : playerRegistry.all()) {
            list.add(playerSummary(sp, snap, now));
        }
        return ok(type, "ok", Map.of("players", list));
    }

    private Map<String, Object> handlePlayerProfile(String type, Map<String, Object> p) {
        String name = str(p.get("player"), "");
        String uuidRaw = strNullable(p.get("uuid"));
        StridePlayer sp = null;
        if (uuidRaw != null) {
            try {
                sp = playerRegistry.get(UUID.fromString(uuidRaw));
            } catch (IllegalArgumentException ignored) {
            }
        }
        if (sp == null && !name.isEmpty()) {
            sp = playerRegistry.getByName(name);
        }

        UUID queryUuid = sp != null ? sp.uuid() : tryParseUuid(uuidRaw);
        String resolvedName = sp != null ? sp.name() : name;
        int limit = (int) Math.max(1, Math.min(100, numLong(p.get("violationLimit"), 25)));

        StrideSettingsSnapshot snap = settingsService.snapshot();
        long now = System.currentTimeMillis();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("telemetry", sp != null ? playerSummary(sp, snap, now) : Map.of("name", resolvedName, "online", false));

        List<ViolationRecord> violations = (storage != null && queryUuid != null)
                ? storage.queryViolationsSync(queryUuid, limit, 0)
                : List.of();
        data.put("violations", violations);

        if (antiXrayService != null && sp != null) {
            data.put("xrayReport", antiXrayService.buildReport(sp));
        } else {
            data.put("xrayReport", null);
        }
        data.put("replayIds", replayService != null && !resolvedName.isEmpty() ? replayService.listReplays(resolvedName) : List.of());
        return ok(type, "ok", data);
    }

    private Map<String, Object> handleGetReplay(String type, Map<String, Object> p) {
        if (replayService == null) {
            return fail(type, "ReplayService unavailable");
        }
        String replayId = str(p.get("replayId"), "");
        ReplayRecording rec = replayService.loadReplay(replayId);
        if (rec == null) {
            return fail(type, "Replay not found: " + replayId);
        }
        return ok(type, "ok", Map.of("replay", rec));
    }

    private Map<String, Object> handleModerationCommand(String type, String baseCmd, Map<String, Object> p) {
        String player = str(p.get("player"), "").replaceAll("[^a-zA-Z0-9_.-]", "");
        if (player.isEmpty()) {
            return fail(type, "Missing player name");
        }
        String reason = str(p.get("reason"), "Stride Anticheat moderation");
        String cmd = "pardon".equals(baseCmd) ? (baseCmd + " " + player) : (baseCmd + " " + player + " " + reason);
        runtimeBridge.executeConsoleCommand(cmd);
        return ok(type, "Executed " + baseCmd + " for " + player, Map.of("executedCommand", cmd));
    }

    private Map<String, Object> handleBanWaveList(String type) {
        List<BanWaveEntry> pending = banWaveService != null ? banWaveService.listPending() : List.of();
        return ok(type, "ok", Map.of("pending", pending));
    }

    private Map<String, Object> handleBanWaveCancel(String type, Map<String, Object> p) {
        if (banWaveService == null) {
            return fail(type, "BanWaveService unavailable");
        }
        boolean cancelled = false;
        long id = numLong(p.get("id"), -1L);
        if (id > 0) {
            cancelled = banWaveService.cancelById(id);
        } else {
            String player = str(p.get("player"), "");
            if (!player.isEmpty()) {
                cancelled = banWaveService.cancelByPlayerName(player);
            }
        }
        return result(type, cancelled, cancelled ? "Cancelled ban wave entry" : "Entry not found", Map.of("cancelled", cancelled));
    }

    private Map<String, Object> handleBanWaveExecute(String type) {
        if (banWaveService == null) {
            return fail(type, "BanWaveService unavailable");
        }
        int executed = banWaveService.executeWave();
        return ok(type, "Executed ban wave (" + executed + " bans)", Map.of("executedCount", executed));
    }

    private static Map<String, Object> playerSummary(StridePlayer sp, StrideSettingsSnapshot snap, long now) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("uuid", sp.uuid().toString());
        m.put("name", sp.name());
        m.put("world", sp.worldName());
        m.put("brand", sp.clientBrand());
        m.put("smoothedPingMs", sp.transactions().getSmoothedRttMs());
        m.put("lastPingMs", sp.transactions().getLastRttMs());
        m.put("jitterMs", sp.transactions().getJitterMs());
        m.put("totalVl", sp.violations().getTotalVl(snap.checks(), now));
        m.put("exempt", sp.exemptions().isExempt(snap.exemptions(), now));
        return m;
    }

    private static Map<String, Object> ok(String reqType, String msg, Map<String, Object> data) {
        return result(reqType, true, msg, data);
    }

    private static Map<String, Object> fail(String reqType, String msg) {
        return result(reqType, false, msg, Map.of());
    }

    private static Map<String, Object> result(String reqType, boolean success, String msg, Map<String, Object> data) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("requestType", reqType);
        out.put("success", success);
        out.put("message", msg);
        out.put("data", data);
        return out;
    }

    private static String str(Object o, String def) {
        return o != null ? o.toString() : def;
    }

    private static @Nullable String strNullable(Object o) {
        if (o == null) return null;
        String s = o.toString();
        return s.isBlank() ? null : s;
    }

    private static long numLong(Object o, long def) {
        if (o instanceof Number n) return n.longValue();
        if (o != null) {
            try {
                return Long.parseLong(o.toString());
            } catch (NumberFormatException ignored) {
            }
        }
        return def;
    }

    private static @Nullable Double numDouble(Object o) {
        if (o instanceof Number n) return n.doubleValue();
        if (o != null) {
            try {
                return Double.parseDouble(o.toString());
            } catch (NumberFormatException ignored) {
            }
        }
        return null;
    }

    private static @Nullable UUID tryParseUuid(@Nullable String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
