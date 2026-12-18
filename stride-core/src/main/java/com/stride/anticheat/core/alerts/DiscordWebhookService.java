package com.stride.anticheat.core.alerts;

import com.google.gson.Gson;
import com.stride.anticheat.api.StrideFlagData;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Asynchronous rate-limited Discord webhook dispatcher for violation alerts.
 */
public final class DiscordWebhookService implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(DiscordWebhookService.class);
    private static final Gson GSON = new Gson();

    private final ExecutorService executor;
    private final HttpClient httpClient;
    private final Map<String, Long> lastSentPerKey = new ConcurrentHashMap<>();

    public DiscordWebhookService() {
        this.executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "Stride-Discord-Webhook");
            t.setDaemon(true);
            return t;
        });
        this.httpClient = HttpClient.newBuilder()
                .executor(executor)
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    public void sendFlagAlert(StrideSettingsSnapshot.DiscordConfig cfg, String serverId, StrideFlagData data) {
        if (!cfg.enabled() || cfg.webhookUrl() == null || cfg.webhookUrl().isBlank()) {
            return;
        }
        if (data.vl() < cfg.minVl()) {
            return;
        }
        long now = System.currentTimeMillis();
        String key = data.playerId() + ":" + data.checkId();
        Long prev = lastSentPerKey.get(key);
        if (prev != null && now - prev < cfg.cooldownMillis()) {
            return;
        }
        lastSentPerKey.put(key, now);

        Map<String, Object> embed = new LinkedHashMap<>();
        embed.put("title", "Stride Alert • " + data.checkDisplayName());
        embed.put("color", 0xEF4444);
        embed.put("timestamp", Instant.ofEpochMilli(now).toString());
        embed.put("fields", List.of(
                field("Player", data.playerName(), true),
                field("Server / World", serverId + " / " + data.worldName(), true),
                field("VL", String.format("%.1f / %.1f", data.vl(), data.maxVl()), true),
                field("Ping", data.pingMs() + " ms", true),
                field("Mode", data.checkMode().token(), true),
                field("Details", data.details() == null || data.details().isBlank() ? "-" : data.details(), false)
        ));

        Map<String, Object> payload = Map.of(
                "username", "Stride Anticheat",
                "embeds", List.of(embed)
        );

        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(cfg.webhookUrl()))
                    .timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(payload)))
                    .build();
            httpClient.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                    .whenComplete((resp, err) -> {
                        if (err != null) {
                            log.debug("Discord webhook error: {}", err.getMessage());
                        }
                    });
        } catch (IllegalArgumentException e) {
            log.warn("Invalid Discord webhook URL configured.");
        }
    }

    private static Map<String, Object> field(String name, String value, boolean inline) {
        return Map.of("name", name, "value", value, "inline", inline);
    }

    @Override
    public void close() {
        executor.shutdown();
    }
}
