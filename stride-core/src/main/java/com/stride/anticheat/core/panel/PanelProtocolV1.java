package com.stride.anticheat.core.panel;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.api.StrideFlagData;
import com.stride.anticheat.api.StridePunishData;
import com.stride.anticheat.core.settings.CheckConfig;
import com.stride.anticheat.core.settings.SettingsAuditEntry;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Serialization and secret-filtering helper for Stride Web Panel PROTOCOL_v1.
 * Never exports database passwords, Redis URIs, Discord webhooks, or panel server tokens.
 */
public final class PanelProtocolV1 {
    public static final int VERSION = 1;
    private static final Gson GSON = new GsonBuilder().serializeNulls().create();

    public record Envelope(
            int v,
            String type,
            @Nullable String id,
            String serverId,
            long ts,
            Map<String, Object> payload
    ) {
    }

    private PanelProtocolV1() {
    }

    public static String encode(String type, @Nullable String id, String serverId, Map<String, Object> payload) {
        Envelope env = new Envelope(VERSION, type, id, serverId, System.currentTimeMillis(), payload == null ? Map.of() : payload);
        return GSON.toJson(env);
    }

    public static @Nullable Envelope decode(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            Envelope env = GSON.fromJson(json, Envelope.class);
            if (env == null || env.type() == null) {
                return null;
            }
            return env;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Returns an admin-viewable snapshot of Stride configuration with ALL credentials stripped.
     */
    public static Map<String, Object> sanitizeSettingsForPanel(StrideSettingsSnapshot snap) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("revision", snap.revision());
        out.put("serverId", snap.network().serverId());
        out.put("velocityNetworkMode", snap.network().velocityNetworkMode());
        out.put("locale", snap.network().locale());
        out.put("banWaveIntervalHours", snap.network().banWaveIntervalHours());
        out.put("replaySeconds", snap.network().replaySeconds());

        Map<String, Boolean> mods = new LinkedHashMap<>();
        for (ModuleId mod : ModuleId.values()) {
            mods.put(mod.key(), snap.modules().getOrDefault(mod, Boolean.FALSE));
        }
        out.put("modules", mods);

        Map<String, Object> checks = new LinkedHashMap<>();
        for (Map.Entry<String, CheckConfig> e : snap.checks().entrySet()) {
            CheckConfig c = e.getValue();
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("module", c.module().key());
            cm.put("mode", c.mode().token());
            cm.put("maxVl", c.maxVl());
            cm.put("bufferThreshold", c.bufferThreshold());
            cm.put("bufferDecay", c.bufferDecay());
            cm.put("vlDecayPerSecond", c.vlDecayPerSecond());
            cm.put("parameters", c.parameters());
            checks.put(e.getKey(), cm);
        }
        out.put("checks", checks);
        out.put("worlds", snap.worldOverrides().keySet());
        return out;
    }

    public static Map<String, Object> flagToPayload(StrideFlagData d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("playerId", d.playerId().toString());
        m.put("playerName", d.playerName());
        m.put("worldName", d.worldName());
        m.put("module", d.module().name());
        m.put("checkId", d.checkId());
        m.put("checkDisplayName", d.checkDisplayName());
        m.put("checkMode", d.checkMode().token());
        m.put("vl", d.vl());
        m.put("addedVl", d.addedVl());
        m.put("maxVl", d.maxVl());
        m.put("buffer", d.buffer());
        m.put("pingMs", d.pingMs());
        m.put("details", d.details() == null ? "" : d.details());
        return m;
    }

    public static Map<String, Object> punishToPayload(StridePunishData d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("playerId", d.playerId().toString());
        m.put("playerName", d.playerName());
        m.put("worldName", d.worldName());
        m.put("module", d.module().name());
        m.put("checkId", d.checkId());
        m.put("actionType", d.actionType().name());
        m.put("vl", d.vl());
        m.put("reason", d.reason() == null ? "" : d.reason());
        return m;
    }

    public static Map<String, Object> auditToPayload(SettingsAuditEntry e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("revision", e.revision());
        m.put("timestampMs", e.timestampMillis());
        m.put("actorName", e.actorName());
        m.put("actorSource", e.actorSource());
        m.put("targetKey", e.targetKey());
        m.put("worldName", e.worldName());
        m.put("oldValue", e.oldValue());
        m.put("newValue", e.newValue());
        return m;
    }
}
