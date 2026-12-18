package com.stride.anticheat.core.settings;

import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;
import org.jetbrains.annotations.Nullable;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Immutable atomic snapshot of all Stride settings. Safe for lock-free reads in Netty threads.
 */
public record StrideSettingsSnapshot(
        long revision,
        NetworkConfig network,
        DatabaseConfig database,
        RedisConfig redis,
        DiscordConfig discord,
        ExemptionConfig exemptions,
        PanelConfig panel,
        Map<ModuleId, Boolean> modules,
        Map<String, CheckConfig> checks,
        Map<String, WorldOverrideConfig> worldOverrides
) {
    public StrideSettingsSnapshot(
            long revision,
            NetworkConfig network,
            DatabaseConfig database,
            RedisConfig redis,
            DiscordConfig discord,
            ExemptionConfig exemptions,
            Map<ModuleId, Boolean> modules,
            Map<String, CheckConfig> checks,
            Map<String, WorldOverrideConfig> worldOverrides
    ) {
        this(revision, network, database, redis, discord, exemptions, PanelConfig.disabled(), modules, checks, worldOverrides);
    }

    public record PanelConfig(
            boolean enabled,
            String wsUrl,
            String serverToken,
            long reconnectMinMs,
            long reconnectMaxMs,
            long heartbeatIntervalMs
    ) {
        public static PanelConfig disabled() {
            return new PanelConfig(false, "wss://panel.example.com/ws/agent", "", 2000L, 60000L, 10000L);
        }
    }
    public enum StorageBackend {
        SQLITE,
        MYSQL,
        MARIADB
    }

    public record NetworkConfig(
            String serverId,
            boolean velocityNetworkMode,
            String locale,
            int banWaveIntervalHours,
            int replaySeconds
    ) {
    }

    public record DatabaseConfig(
            StorageBackend backend,
            String sqliteFile,
            String host,
            int port,
            String database,
            String username,
            String password,
            int maxPoolSize
    ) {
    }

    public record RedisConfig(
            boolean enabled,
            String uri,
            String channelPrefix
    ) {
    }

    public record DiscordConfig(
            boolean enabled,
            String webhookUrl,
            double minVl,
            long cooldownMillis
    ) {
    }

    public record ExemptionConfig(
            boolean exemptCreative,
            boolean exemptSpectator,
            boolean exemptAllowFlight,
            long joinGraceMillis,
            long teleportGraceMillis
    ) {
    }

    public StrideSettingsSnapshot {
        modules = modules == null ? Map.of() : Map.copyOf(modules);
        checks = checks == null ? Map.of() : Map.copyOf(checks);
        worldOverrides = worldOverrides == null ? Map.of() : Map.copyOf(worldOverrides);
    }

    public boolean isModuleEnabled(ModuleId module, @Nullable String worldName) {
        if (worldName != null) {
            WorldOverrideConfig world = worldOverrides.get(worldName);
            if (world != null && world.moduleOverrides().containsKey(module)) {
                return Boolean.TRUE.equals(world.moduleOverrides().get(module));
            }
        }
        return Boolean.TRUE.equals(modules.getOrDefault(module, Boolean.FALSE));
    }

    /**
     * Returns true if the module is enabled globally OR in at least one world override.
     */
    public boolean isModuleActiveAnywhere(ModuleId module) {
        if (Boolean.TRUE.equals(modules.getOrDefault(module, Boolean.FALSE))) {
            return true;
        }
        for (WorldOverrideConfig override : worldOverrides.values()) {
            if (Boolean.TRUE.equals(override.moduleOverrides().get(module))) {
                return true;
            }
        }
        return false;
    }

    public CheckMode effectiveCheckMode(String checkId, @Nullable String worldName) {
        CheckConfig base = checks.get(checkId);
        if (base == null) {
            return CheckMode.OFF;
        }
        if (!isModuleEnabled(base.module(), worldName)) {
            return CheckMode.OFF;
        }
        if (worldName != null) {
            WorldOverrideConfig world = worldOverrides.get(worldName);
            if (world != null && world.checkModeOverrides().containsKey(checkId)) {
                return world.checkModeOverrides().get(checkId);
            }
        }
        return base.mode();
    }

    @Nullable
    public CheckConfig effectiveCheck(String checkId, @Nullable String worldName) {
        CheckConfig base = checks.get(checkId);
        if (base == null) {
            return null;
        }
        CheckMode effectiveMode = effectiveCheckMode(checkId, worldName);
        double maxVl = base.maxVl();
        Map<String, Object> params = base.parameters();
        if (worldName != null) {
            WorldOverrideConfig world = worldOverrides.get(worldName);
            if (world != null) {
                if (world.checkMaxVlOverrides().containsKey(checkId)) {
                    maxVl = world.checkMaxVlOverrides().get(checkId);
                }
                if (world.checkParamOverrides().containsKey(checkId)) {
                    Map<String, Object> merged = new LinkedHashMap<>(params);
                    merged.putAll(world.checkParamOverrides().get(checkId));
                    params = Map.copyOf(merged);
                }
            }
        }
        return new CheckConfig(
                base.checkId(),
                base.module(),
                effectiveMode,
                maxVl,
                base.bufferThreshold(),
                base.bufferDecay(),
                base.vlDecayPerSecond(),
                base.escalations(),
                params
        );
    }

    public StrideSettingsSnapshot withRevision(long nextRevision) {
        return new StrideSettingsSnapshot(nextRevision, network, database, redis, discord, exemptions, panel, modules, checks, worldOverrides);
    }

    public StrideSettingsSnapshot withContent(
            Map<ModuleId, Boolean> nextModules,
            Map<String, CheckConfig> nextChecks,
            Map<String, WorldOverrideConfig> nextWorlds
    ) {
        return new StrideSettingsSnapshot(revision, network, database, redis, discord, exemptions, panel, nextModules, nextChecks, nextWorlds);
    }

    public StrideSettingsSnapshot withPanel(PanelConfig nextPanel) {
        return new StrideSettingsSnapshot(revision, network, database, redis, discord, exemptions, nextPanel, modules, checks, worldOverrides);
    }

    public static StrideSettingsSnapshot defaults() {
        Map<ModuleId, Boolean> modules = new EnumMap<>(ModuleId.class);
        for (ModuleId moduleId : ModuleId.values()) {
            // BotGuard is disabled by default when running behind Velocity/Sonar; ML disabled until model trained.
            boolean enabled = moduleId != ModuleId.BOT_GUARD && moduleId != ModuleId.ML;
            modules.put(moduleId, enabled);
        }
        return new StrideSettingsSnapshot(
                1L,
                new NetworkConfig("survival-1", true, "ru", 12, 30),
                new DatabaseConfig(StorageBackend.SQLITE, "stride.db", "127.0.0.1", 3306, "stride", "stride", "", 10),
                new RedisConfig(false, "redis://127.0.0.1:6379", "stride"),
                new DiscordConfig(false, "", 5.0, 2000L),
                new ExemptionConfig(true, true, true, 3000L, 1500L),
                PanelConfig.disabled(),
                modules,
                Map.of(),
                Map.of()
        );
    }
}
