package com.stride.anticheat.core.storage;

import com.google.gson.Gson;
import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.core.settings.ActorContext;
import com.stride.anticheat.core.settings.SettingsAuditEntry;
import com.stride.anticheat.core.settings.SettingsMutation;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import io.lettuce.core.RedisClient;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;
import io.lettuce.core.pubsub.api.async.RedisPubSubAsyncCommands;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Consumer;

/**
 * Cross-server synchronization over Redis Pub/Sub for Velocity networks.
 */
public final class RedisSyncBridge implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(RedisSyncBridge.class);
    private static final Gson GSON = new Gson();

    public record SyncSettingMessage(
            String originServerId,
            String kind,
            String key,
            @Nullable String worldName,
            String value,
            String actorName
    ) {
    }

    public record SyncAlertMessage(
            String serverId,
            String playerName,
            String checkId,
            double vl,
            long pingMs,
            String details
    ) {
    }

    private final StrideSettingsSnapshot.RedisConfig config;
    private final String serverId;
    private final SettingsService settingsService;
    private final Consumer<SyncAlertMessage> remoteAlertHandler;

    private @Nullable RedisClient client;
    private @Nullable StatefulRedisPubSubConnection<String, String> subConn;
    private @Nullable StatefulRedisPubSubConnection<String, String> pubConn;

    public RedisSyncBridge(
            StrideSettingsSnapshot.RedisConfig config,
            String serverId,
            SettingsService settingsService,
            Consumer<SyncAlertMessage> remoteAlertHandler
    ) {
        this.config = config;
        this.serverId = serverId;
        this.settingsService = settingsService;
        this.remoteAlertHandler = remoteAlertHandler;
    }

    public void start() {
        if (!config.enabled()) {
            return;
        }
        try {
            this.client = RedisClient.create(config.uri());
            this.subConn = client.connectPubSub();
            this.pubConn = client.connectPubSub();
            String settingsChan = config.channelPrefix() + ":settings";
            String alertsChan = config.channelPrefix() + ":alerts";

            subConn.addListener(new RedisPubSubAdapter<>() {
                @Override
                public void message(String channel, String message) {
                    handleIncoming(channel, message, settingsChan, alertsChan);
                }
            });
            RedisPubSubAsyncCommands<String, String> async = subConn.async();
            async.subscribe(settingsChan, alertsChan);
            log.info("Connected to Redis sync at {} (prefix={})", config.uri(), config.channelPrefix());
        } catch (Exception e) {
            log.warn("Redis sync unavailable ({}). Continuing in local mode.", e.getMessage());
            close();
        }
    }

    public void publishSettingChange(SettingsAuditEntry entry) {
        if (pubConn == null || !pubConn.isOpen()) {
            return;
        }
        String kind;
        String key;
        if (entry.targetKey().startsWith("module.")) {
            kind = "module";
            key = entry.targetKey().substring("module.".length());
        } else if (entry.targetKey().startsWith("check.") && entry.targetKey().endsWith(".mode")) {
            kind = "check_mode";
            key = entry.targetKey().substring("check.".length(), entry.targetKey().length() - ".mode".length());
        } else if ("reload".equals(entry.targetKey())) {
            kind = "reload";
            key = "reload";
        } else {
            return;
        }
        SyncSettingMessage msg = new SyncSettingMessage(serverId, kind, key, entry.worldName(), entry.newValue(), entry.actorName());
        pubConn.async().publish(config.channelPrefix() + ":settings", GSON.toJson(msg));
    }

    public void publishAlert(SyncAlertMessage alert) {
        if (pubConn == null || !pubConn.isOpen()) {
            return;
        }
        pubConn.async().publish(config.channelPrefix() + ":alerts", GSON.toJson(alert));
    }

    private void handleIncoming(String channel, String payload, String settingsChan, String alertsChan) {
        try {
            if (channel.equals(settingsChan)) {
                SyncSettingMessage msg = GSON.fromJson(payload, SyncSettingMessage.class);
                if (msg == null || serverId.equals(msg.originServerId())) {
                    return;
                }
                ActorContext actor = ActorContext.fromSync(msg.actorName(), "REDIS_SYNC");
                switch (msg.kind()) {
                    case "module" -> {
                        ModuleId mod = ModuleId.fromKey(msg.key());
                        if (mod != null) {
                            settingsService.applyMutation(
                                    new SettingsMutation.SetModuleEnabled(mod, Boolean.parseBoolean(msg.value()), msg.worldName()),
                                    actor
                            );
                        }
                    }
                    case "check_mode" -> {
                        CheckMode mode = CheckMode.fromToken(msg.value());
                        if (mode != null) {
                            settingsService.applyMutation(
                                    new SettingsMutation.SetCheckMode(msg.key(), mode, msg.worldName()),
                                    actor
                            );
                        }
                    }
                    case "reload" -> settingsService.reloadFromStore(actor);
                    default -> {
                    }
                }
            } else if (channel.equals(alertsChan)) {
                SyncAlertMessage alert = GSON.fromJson(payload, SyncAlertMessage.class);
                if (alert != null && !serverId.equals(alert.serverId())) {
                    remoteAlertHandler.accept(alert);
                }
            }
        } catch (Exception e) {
            log.debug("Failed to process Redis message on {}: {}", channel, e.getMessage());
        }
    }

    @Override
    public void close() {
        if (subConn != null) {
            subConn.close();
            subConn = null;
        }
        if (pubConn != null) {
            pubConn.close();
            pubConn = null;
        }
        if (client != null) {
            client.shutdown();
            client = null;
        }
    }
}
