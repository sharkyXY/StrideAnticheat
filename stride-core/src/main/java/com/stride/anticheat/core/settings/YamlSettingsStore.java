package com.stride.anticheat.core.settings;

import com.stride.anticheat.api.ActionType;
import com.stride.anticheat.api.CheckDescriptor;
import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * YAML-backed persistence for {@link StrideSettingsSnapshot}.
 */
public final class YamlSettingsStore implements SettingsStore {
    private final Path configFile;
    private final Yaml yaml;

    public YamlSettingsStore(Path configFile) {
        this.configFile = configFile;
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setPrettyFlow(true);
        options.setIndent(2);
        this.yaml = new Yaml(new SafeConstructor(new LoaderOptions()), new org.yaml.snakeyaml.representer.Representer(options), options);
    }

    @Override
    public StrideSettingsSnapshot load(Collection<CheckDescriptor> registeredChecks) {
        StrideSettingsSnapshot defaults = StrideSettingsSnapshot.defaults();
        if (!Files.exists(configFile)) {
            StrideSettingsSnapshot initial = mergeRegisteredChecks(defaults, registeredChecks);
            save(initial);
            return initial;
        }

        Map<String, Object> root;
        try (Reader reader = Files.newBufferedReader(configFile, StandardCharsets.UTF_8)) {
            Object loaded = yaml.load(reader);
            root = loaded instanceof Map<?, ?> map ? castStringMap(map) : new LinkedHashMap<>();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read Stride config at " + configFile, e);
        }

        StrideSettingsSnapshot.NetworkConfig net = parseNetwork(mapAt(root, "network"), defaults.network());
        StrideSettingsSnapshot.DatabaseConfig db = parseDatabase(mapAt(root, "database"), defaults.database());
        StrideSettingsSnapshot.RedisConfig redis = parseRedis(mapAt(root, "redis"), defaults.redis());
        StrideSettingsSnapshot.DiscordConfig discord = parseDiscord(mapAt(root, "discord"), defaults.discord());
        StrideSettingsSnapshot.ExemptionConfig exemptions = parseExemptions(mapAt(root, "exemptions"), defaults.exemptions());
        StrideSettingsSnapshot.PanelConfig panel = parsePanel(mapAt(root, "panel"), defaults.panel());

        Map<ModuleId, Boolean> modules = new EnumMap<>(ModuleId.class);
        modules.putAll(defaults.modules());
        Map<String, Object> modulesMap = mapAt(root, "modules");
        for (Map.Entry<String, Object> entry : modulesMap.entrySet()) {
            ModuleId id = ModuleId.fromKey(entry.getKey());
            if (id != null && entry.getValue() instanceof Boolean bool) {
                modules.put(id, bool);
            }
        }

        Map<String, CheckConfig> checks = new LinkedHashMap<>();
        Map<String, Object> checksMap = mapAt(root, "checks");
        for (CheckDescriptor descriptor : registeredChecks) {
            Map<String, Object> rawCheck = mapAt(checksMap, descriptor.id());
            checks.put(descriptor.id(), parseCheck(descriptor, rawCheck));
        }

        Map<String, WorldOverrideConfig> worlds = new LinkedHashMap<>();
        Map<String, Object> worldsMap = mapAt(root, "worlds");
        for (Map.Entry<String, Object> entry : worldsMap.entrySet()) {
            if (entry.getValue() instanceof Map<?, ?> rawWorld) {
                worlds.put(entry.getKey(), parseWorldOverride(entry.getKey(), castStringMap(rawWorld)));
            }
        }

        long revision = asLong(root.get("revision"), 1L);
        StrideSettingsSnapshot snapshot = new StrideSettingsSnapshot(
                revision, net, db, redis, discord, exemptions, panel, modules, checks, worlds
        );
        return mergeRegisteredChecks(snapshot, registeredChecks);
    }

    @Override
    public void save(StrideSettingsSnapshot snapshot) {
        try {
            Path parent = configFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Map<String, Object> root = toMap(snapshot);
            try (Writer writer = Files.newBufferedWriter(configFile, StandardCharsets.UTF_8)) {
                writer.write("# Stride Anticheat Configuration\n");
                writer.write("# All live changes via /ac toggle, GUI, or Web Panel are persisted here automatically.\n");
                yaml.dump(root, writer);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to write Stride config at " + configFile, e);
        }
    }

    private StrideSettingsSnapshot mergeRegisteredChecks(StrideSettingsSnapshot base, Collection<CheckDescriptor> registeredChecks) {
        Map<String, CheckConfig> checks = new LinkedHashMap<>(base.checks());
        for (CheckDescriptor desc : registeredChecks) {
            checks.computeIfAbsent(desc.id(), id -> new CheckConfig(
                    desc.id(),
                    desc.module(),
                    desc.defaultMode(),
                    desc.defaultMaxVl(),
                    desc.defaultBufferThreshold(),
                    desc.defaultBufferDecay(),
                    desc.defaultVlDecayPerSecond(),
                    defaultEscalations(desc),
                    Map.of()
            ));
        }
        return new StrideSettingsSnapshot(
                base.revision(),
                base.network(),
                base.database(),
                base.redis(),
                base.discord(),
                base.exemptions(),
                base.panel(),
                base.modules(),
                checks,
                base.worldOverrides()
        );
    }

    private static List<EscalationStep> defaultEscalations(CheckDescriptor desc) {
        if ("badpackets.client_info".equals(desc.id())
                || desc.module() == ModuleId.ANTI_XRAY
                || desc.module() == ModuleId.ANTI_ESP
                || desc.module() == ModuleId.ANTI_FREECAM) {
            return List.of(new EscalationStep(1.0, ActionType.ALERT, "", ""));
        }
        if (desc.module() == ModuleId.MOVEMENT) {
            if ("movement.fly".equals(desc.id())
                    || "movement.boatfly".equals(desc.id())
                    || "movement.elytrafly".equals(desc.id())
                    || "movement.entityfly".equals(desc.id())
                    || "movement.airjump".equals(desc.id())) {
                return List.of(
                        new EscalationStep(1.0, ActionType.SETBACK, "", "Movement setback"),
                        new EscalationStep(desc.defaultMaxVl(), ActionType.KICK, "kick %player% [Stride] Unfair advantage (%check%)", "Unfair advantage (" + desc.displayName() + ")")
                );
            }
            double setbackVl = "movement.speed".equals(desc.id()) ? 3.0 : 1.0;
            return List.of(
                    new EscalationStep(setbackVl, ActionType.SETBACK, "", "Movement setback"),
                    new EscalationStep(desc.defaultMaxVl(), ActionType.SETBACK, "", "Movement setback")
            );
        }
        return defaultEscalations(desc.defaultMaxVl());
    }

    private static List<EscalationStep> defaultEscalations(double maxVl) {
        return List.of(
                new EscalationStep(Math.max(1.0, Math.round(maxVl * 0.25)), ActionType.ALERT, "", ""),
                new EscalationStep(maxVl, ActionType.KICK, "kick %player% [Stride] Unfair advantage (%check%)", "Unfair advantage")
        );
    }

    private Map<String, Object> toMap(StrideSettingsSnapshot s) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("revision", s.revision());

        Map<String, Object> net = new LinkedHashMap<>();
        net.put("server-id", s.network().serverId());
        net.put("velocity-network-mode", s.network().velocityNetworkMode());
        net.put("locale", s.network().locale());
        net.put("ban-wave-interval-hours", s.network().banWaveIntervalHours());
        net.put("replay-seconds", s.network().replaySeconds());
        root.put("network", net);

        Map<String, Object> db = new LinkedHashMap<>();
        db.put("backend", s.database().backend().name().toLowerCase(Locale.ROOT));
        db.put("sqlite-file", s.database().sqliteFile());
        db.put("host", s.database().host());
        db.put("port", s.database().port());
        db.put("database", s.database().database());
        db.put("username", s.database().username());
        db.put("password", s.database().password());
        db.put("max-pool-size", s.database().maxPoolSize());
        root.put("database", db);

        Map<String, Object> redis = new LinkedHashMap<>();
        redis.put("enabled", s.redis().enabled());
        redis.put("uri", s.redis().uri());
        redis.put("channel-prefix", s.redis().channelPrefix());
        root.put("redis", redis);

        Map<String, Object> discord = new LinkedHashMap<>();
        discord.put("enabled", s.discord().enabled());
        discord.put("webhook-url", s.discord().webhookUrl());
        discord.put("min-vl", s.discord().minVl());
        discord.put("cooldown-ms", s.discord().cooldownMillis());
        root.put("discord", discord);

        Map<String, Object> exemptions = new LinkedHashMap<>();
        exemptions.put("creative", s.exemptions().exemptCreative());
        exemptions.put("spectator", s.exemptions().exemptSpectator());
        exemptions.put("allow-flight", s.exemptions().exemptAllowFlight());
        exemptions.put("join-grace-ms", s.exemptions().joinGraceMillis());
        exemptions.put("teleport-grace-ms", s.exemptions().teleportGraceMillis());
        root.put("exemptions", exemptions);

        Map<String, Object> panel = new LinkedHashMap<>();
        panel.put("enabled", s.panel().enabled());
        panel.put("ws-url", s.panel().wsUrl());
        panel.put("server-token", s.panel().serverToken());
        panel.put("reconnect-min-ms", s.panel().reconnectMinMs());
        panel.put("reconnect-max-ms", s.panel().reconnectMaxMs());
        panel.put("heartbeat-interval-ms", s.panel().heartbeatIntervalMs());
        root.put("panel", panel);

        Map<String, Object> modules = new LinkedHashMap<>();
        for (ModuleId moduleId : ModuleId.values()) {
            modules.put(moduleId.key(), s.modules().getOrDefault(moduleId, Boolean.FALSE));
        }
        root.put("modules", modules);

        Map<String, Object> checks = new LinkedHashMap<>();
        for (Map.Entry<String, CheckConfig> entry : s.checks().entrySet()) {
            CheckConfig c = entry.getValue();
            Map<String, Object> cm = new LinkedHashMap<>();
            cm.put("module", c.module().key());
            cm.put("mode", c.mode().token());
            cm.put("max-vl", c.maxVl());
            cm.put("buffer-threshold", c.bufferThreshold());
            cm.put("buffer-decay", c.bufferDecay());
            cm.put("vl-decay-per-second", c.vlDecayPerSecond());

            List<Map<String, Object>> escList = new ArrayList<>();
            for (EscalationStep step : c.escalations()) {
                Map<String, Object> em = new LinkedHashMap<>();
                em.put("vl", step.vlThreshold());
                em.put("action", step.actionType().name().toLowerCase(Locale.ROOT));
                if (!step.command().isEmpty()) {
                    em.put("command", step.command());
                }
                if (!step.reason().isEmpty()) {
                    em.put("reason", step.reason());
                }
                escList.add(em);
            }
            cm.put("escalations", escList);
            if (!c.parameters().isEmpty()) {
                cm.put("parameters", new LinkedHashMap<>(c.parameters()));
            }
            checks.put(entry.getKey(), cm);
        }
        root.put("checks", checks);

        Map<String, Object> worlds = new LinkedHashMap<>();
        for (Map.Entry<String, WorldOverrideConfig> entry : s.worldOverrides().entrySet()) {
            WorldOverrideConfig w = entry.getValue();
            Map<String, Object> wm = new LinkedHashMap<>();
            if (!w.moduleOverrides().isEmpty()) {
                Map<String, Object> mo = new LinkedHashMap<>();
                w.moduleOverrides().forEach((k, v) -> mo.put(k.key(), v));
                wm.put("modules", mo);
            }
            if (!w.checkModeOverrides().isEmpty()) {
                Map<String, Object> co = new LinkedHashMap<>();
                w.checkModeOverrides().forEach((k, v) -> co.put(k, v.token()));
                wm.put("check-modes", co);
            }
            if (!w.checkMaxVlOverrides().isEmpty()) {
                wm.put("check-max-vl", new LinkedHashMap<>(w.checkMaxVlOverrides()));
            }
            if (!w.checkParamOverrides().isEmpty()) {
                wm.put("check-parameters", new LinkedHashMap<>(w.checkParamOverrides()));
            }
            worlds.put(entry.getKey(), wm);
        }
        root.put("worlds", worlds);
        return root;
    }

    private StrideSettingsSnapshot.NetworkConfig parseNetwork(Map<String, Object> map, StrideSettingsSnapshot.NetworkConfig def) {
        return new StrideSettingsSnapshot.NetworkConfig(
                asString(map.get("server-id"), def.serverId()),
                asBoolean(map.get("velocity-network-mode"), def.velocityNetworkMode()),
                asString(map.get("locale"), def.locale()),
                (int) asLong(map.get("ban-wave-interval-hours"), def.banWaveIntervalHours()),
                (int) asLong(map.get("replay-seconds"), def.replaySeconds())
        );
    }

    private StrideSettingsSnapshot.DatabaseConfig parseDatabase(Map<String, Object> map, StrideSettingsSnapshot.DatabaseConfig def) {
        String backendRaw = asString(map.get("backend"), def.backend().name()).toUpperCase(Locale.ROOT);
        StrideSettingsSnapshot.StorageBackend backend;
        try {
            backend = StrideSettingsSnapshot.StorageBackend.valueOf(backendRaw);
        } catch (IllegalArgumentException ignored) {
            backend = def.backend();
        }
        return new StrideSettingsSnapshot.DatabaseConfig(
                backend,
                asString(map.get("sqlite-file"), def.sqliteFile()),
                asString(map.get("host"), def.host()),
                (int) asLong(map.get("port"), def.port()),
                asString(map.get("database"), def.database()),
                asString(map.get("username"), def.username()),
                asString(map.get("password"), def.password()),
                (int) asLong(map.get("max-pool-size"), def.maxPoolSize())
        );
    }

    private StrideSettingsSnapshot.RedisConfig parseRedis(Map<String, Object> map, StrideSettingsSnapshot.RedisConfig def) {
        return new StrideSettingsSnapshot.RedisConfig(
                asBoolean(map.get("enabled"), def.enabled()),
                asString(map.get("uri"), def.uri()),
                asString(map.get("channel-prefix"), def.channelPrefix())
        );
    }

    private StrideSettingsSnapshot.DiscordConfig parseDiscord(Map<String, Object> map, StrideSettingsSnapshot.DiscordConfig def) {
        return new StrideSettingsSnapshot.DiscordConfig(
                asBoolean(map.get("enabled"), def.enabled()),
                asString(map.get("webhook-url"), def.webhookUrl()),
                asDouble(map.get("min-vl"), def.minVl()),
                asLong(map.get("cooldown-ms"), def.cooldownMillis())
        );
    }

    private StrideSettingsSnapshot.ExemptionConfig parseExemptions(Map<String, Object> map, StrideSettingsSnapshot.ExemptionConfig def) {
        return new StrideSettingsSnapshot.ExemptionConfig(
                asBoolean(map.get("creative"), def.exemptCreative()),
                asBoolean(map.get("spectator"), def.exemptSpectator()),
                asBoolean(map.get("allow-flight"), def.exemptAllowFlight()),
                asLong(map.get("join-grace-ms"), def.joinGraceMillis()),
                asLong(map.get("teleport-grace-ms"), def.teleportGraceMillis())
        );
    }

    private StrideSettingsSnapshot.PanelConfig parsePanel(Map<String, Object> map, StrideSettingsSnapshot.PanelConfig def) {
        return new StrideSettingsSnapshot.PanelConfig(
                asBoolean(map.get("enabled"), def.enabled()),
                asString(map.get("ws-url"), def.wsUrl()),
                asString(map.get("server-token"), def.serverToken()),
                asLong(map.get("reconnect-min-ms"), def.reconnectMinMs()),
                asLong(map.get("reconnect-max-ms"), def.reconnectMaxMs()),
                asLong(map.get("heartbeat-interval-ms"), def.heartbeatIntervalMs())
        );
    }

    private CheckConfig parseCheck(CheckDescriptor desc, Map<String, Object> map) {
        if (map.isEmpty()) {
            return new CheckConfig(
                    desc.id(),
                    desc.module(),
                    desc.defaultMode(),
                    desc.defaultMaxVl(),
                    desc.defaultBufferThreshold(),
                    desc.defaultBufferDecay(),
                    desc.defaultVlDecayPerSecond(),
                    defaultEscalations(desc),
                    Map.of()
            );
        }
        CheckMode mode = CheckMode.fromToken(asString(map.get("mode"), desc.defaultMode().token()));
        if (mode == null) {
            mode = desc.defaultMode();
        }
        double maxVl = asDouble(map.get("max-vl"), desc.defaultMaxVl());
        double bufThresh = asDouble(map.get("buffer-threshold"), desc.defaultBufferThreshold());
        double bufDecay = asDouble(map.get("buffer-decay"), desc.defaultBufferDecay());
        double vlDecay = asDouble(map.get("vl-decay-per-second"), desc.defaultVlDecayPerSecond());

        List<EscalationStep> escalations = new ArrayList<>();
        Object rawEsc = map.get("escalations");
        if (rawEsc instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> rawStep) {
                    Map<String, Object> stepMap = castStringMap(rawStep);
                    double vl = asDouble(stepMap.get("vl"), maxVl);
                    String actionRaw = asString(stepMap.get("action"), "alert").toUpperCase(Locale.ROOT);
                    ActionType actionType;
                    try {
                        actionType = ActionType.valueOf(actionRaw);
                    } catch (IllegalArgumentException ignored) {
                        actionType = ActionType.ALERT;
                    }
                    String command = asString(stepMap.get("command"), "");
                    String reason = asString(stepMap.get("reason"), "");
                    escalations.add(new EscalationStep(vl, actionType, command, reason));
                }
            }
        } else {
            escalations.addAll(defaultEscalations(maxVl));
        }

        Map<String, Object> params = mapAt(map, "parameters");
        return new CheckConfig(desc.id(), desc.module(), mode, maxVl, bufThresh, bufDecay, vlDecay, escalations, params);
    }

    private WorldOverrideConfig parseWorldOverride(String worldName, Map<String, Object> map) {
        Map<ModuleId, Boolean> modules = new EnumMap<>(ModuleId.class);
        mapAt(map, "modules").forEach((k, v) -> {
            ModuleId id = ModuleId.fromKey(k);
            if (id != null && v instanceof Boolean b) {
                modules.put(id, b);
            }
        });
        Map<String, CheckMode> checkModes = new LinkedHashMap<>();
        mapAt(map, "check-modes").forEach((k, v) -> {
            if (v != null) {
                CheckMode mode = CheckMode.fromToken(v.toString());
                if (mode != null) {
                    checkModes.put(k, mode);
                }
            }
        });
        Map<String, Double> maxVls = new LinkedHashMap<>();
        mapAt(map, "check-max-vl").forEach((k, v) -> {
            if (v instanceof Number n) {
                maxVls.put(k, n.doubleValue());
            }
        });
        Map<String, Map<String, Object>> checkParams = new LinkedHashMap<>();
        mapAt(map, "check-parameters").forEach((k, v) -> {
            if (v instanceof Map<?, ?> m) {
                checkParams.put(k, castStringMap(m));
            }
        });
        return new WorldOverrideConfig(worldName, modules, checkModes, maxVls, checkParams);
    }

    private static Map<String, Object> mapAt(Map<String, Object> parent, String key) {
        Object value = parent.get(key);
        return value instanceof Map<?, ?> map ? castStringMap(map) : Map.of();
    }

    private static Map<String, Object> castStringMap(Map<?, ?> raw) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (entry.getKey() != null) {
                result.put(entry.getKey().toString(), entry.getValue());
            }
        }
        return result;
    }

    private static String asString(Object o, String def) {
        return o != null ? o.toString() : def;
    }

    private static boolean asBoolean(Object o, boolean def) {
        return o instanceof Boolean b ? b : def;
    }

    private static long asLong(Object o, long def) {
        return o instanceof Number n ? n.longValue() : def;
    }

    private static double asDouble(Object o, double def) {
        return o instanceof Number n ? n.doubleValue() : def;
    }
}
