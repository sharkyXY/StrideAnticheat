package com.stride.anticheat.core.panel;

import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.api.StrideFlagData;
import com.stride.anticheat.api.StridePunishData;
import com.stride.anticheat.core.settings.ModuleLifecycleListener;
import com.stride.anticheat.core.settings.SettingsAuditEntry;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import org.jetbrains.annotations.Nullable;

import java.io.Closeable;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

/**
 * Outbound WebSocket client (Java 21 java.net.http.WebSocket) connecting Stride to a central Web Panel.
 * Never opens a listening port, works across Velocity clusters, tolerates panel downtime cleanly,
 * rejects invalid auth gracefully, and reconnects automatically with exponential backoff.
 */
public final class PanelWebSocketClient implements ModuleLifecycleListener, Closeable {
    private final SettingsService settingsService;
    private final PanelCommandHandler commandHandler;
    private final String pluginVersion;
    private final Logger logger;

    private final HttpClient httpClient;
    private final ScheduledExecutorService scheduler;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean connecting = new AtomicBoolean(false);
    private final AtomicBoolean authenticated = new AtomicBoolean(false);
    private final AtomicBoolean authRejected = new AtomicBoolean(false);
    private final AtomicLong currentBackoffMs = new AtomicLong(2000L);
    private final AtomicLong reconnectCount = new AtomicLong();

    private volatile @Nullable WebSocket activeSocket;
    private volatile long lastHeartbeatMillis;
    private volatile String activeWsUrl = "";
    private volatile String activeToken = "";

    public PanelWebSocketClient(
            SettingsService settingsService,
            PanelCommandHandler commandHandler,
            String pluginVersion,
            Logger logger
    ) {
        this.settingsService = settingsService;
        this.commandHandler = commandHandler;
        this.pluginVersion = pluginVersion;
        this.logger = logger;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "Stride-Panel-WS");
            t.setDaemon(true);
            return t;
        });
    }

    public void start() {
        StrideSettingsSnapshot.PanelConfig cfg = settingsService.snapshot().panel();
        this.activeWsUrl = cfg.wsUrl();
        this.activeToken = cfg.serverToken();
        this.currentBackoffMs.set(Math.max(200L, cfg.reconnectMinMs()));
        if (cfg.enabled()) {
            scheduleConnect(0L);
        }
        scheduler.scheduleAtFixedRate(this::sendHeartbeatIfDue, 1000L, 1000L, TimeUnit.MILLISECONDS);
    }

    public boolean isConnected() {
        return activeSocket != null && authenticated.get();
    }

    public boolean wasAuthRejected() {
        return authRejected.get();
    }

    public long reconnectCount() {
        return reconnectCount.get();
    }

    public void publishFlagAlert(StrideFlagData flagData) {
        commandHandler.recordFlagMetric(flagData.checkId());
        sendEvent("alert", PanelProtocolV1.flagToPayload(flagData));
    }

    public void publishPunish(StridePunishData punishData) {
        sendEvent("punish", PanelProtocolV1.punishToPayload(punishData));
    }

    public void publishAuditEntry(SettingsAuditEntry entry) {
        sendEvent("audit_entry", PanelProtocolV1.auditToPayload(entry));
    }

    public void sendEvent(String type, Map<String, Object> payload) {
        WebSocket ws = this.activeSocket;
        if (ws == null || !authenticated.get()) {
            return;
        }
        String serverId = settingsService.snapshot().network().serverId();
        String json = PanelProtocolV1.encode(type, null, serverId, payload);
        ws.sendText(json, true);
    }

    @Override
    public void onModuleActivityChanged(ModuleId module, boolean activeAnywhere) {
    }

    @Override
    public void onSettingsReloaded(StrideSettingsSnapshot snapshot) {
        StrideSettingsSnapshot.PanelConfig cfg = snapshot.panel();
        boolean endpointChanged = !cfg.wsUrl().equals(activeWsUrl) || !cfg.serverToken().equals(activeToken);
        this.activeWsUrl = cfg.wsUrl();
        this.activeToken = cfg.serverToken();
        if (!cfg.enabled()) {
            disconnectCurrent();
            return;
        }
        if (endpointChanged || (!isConnected() && !connecting.get())) {
            authRejected.set(false);
            currentBackoffMs.set(Math.max(200L, cfg.reconnectMinMs()));
            disconnectCurrent();
            scheduleConnect(0L);
        }
    }

    private void scheduleConnect(long delayMs) {
        if (closed.get()) {
            return;
        }
        scheduler.schedule(this::connectNow, Math.max(0L, delayMs), TimeUnit.MILLISECONDS);
    }

    private void connectNow() {
        if (closed.get()) return;
        StrideSettingsSnapshot snap = settingsService.snapshot();
        StrideSettingsSnapshot.PanelConfig cfg = snap.panel();
        if (!cfg.enabled() || cfg.wsUrl() == null || cfg.wsUrl().isBlank()) {
            return;
        }
        if (!connecting.compareAndSet(false, true)) {
            return;
        }

        try {
            URI uri = URI.create(cfg.wsUrl());
            httpClient.newWebSocketBuilder()
                    .header("X-Stride-Server-Id", snap.network().serverId())
                    .header("X-Stride-Protocol", Integer.toString(PanelProtocolV1.VERSION))
                    .connectTimeout(Duration.ofSeconds(5))
                    .buildAsync(uri, new WsListener(snap))
                    .whenComplete((ws, err) -> {
                        connecting.set(false);
                        if (err != null || ws == null) {
                            authenticated.set(false);
                            activeSocket = null;
                            scheduleReconnectAfterFailure(cfg);
                        }
                    });
        } catch (Exception e) {
            connecting.set(false);
            authenticated.set(false);
            scheduleReconnectAfterFailure(cfg);
        }
    }

    private void scheduleReconnectAfterFailure(StrideSettingsSnapshot.PanelConfig cfg) {
        if (closed.get() || !settingsService.snapshot().panel().enabled()) {
            return;
        }
        long minMs = Math.max(100L, cfg.reconnectMinMs());
        long maxMs = Math.max(minMs, cfg.reconnectMaxMs());
        long delay = currentBackoffMs.getAndUpdate(cur -> Math.min(maxMs, Math.max(minMs, cur * 2L)));
        reconnectCount.incrementAndGet();
        scheduleConnect(delay);
    }

    private void disconnectCurrent() {
        authenticated.set(false);
        WebSocket ws = activeSocket;
        activeSocket = null;
        if (ws != null) {
            try {
                ws.sendClose(WebSocket.NORMAL_CLOSURE, "disconnect");
            } catch (Exception ignored) {
            }
        }
    }

    private void sendHeartbeatIfDue() {
        if (!isConnected()) return;
        StrideSettingsSnapshot snap = settingsService.snapshot();
        long interval = Math.max(1000L, snap.panel().heartbeatIntervalMs());
        long now = System.currentTimeMillis();
        if (now - lastHeartbeatMillis >= interval) {
            lastHeartbeatMillis = now;
            sendEvent("stats_heartbeat", commandHandler.buildStatsPayload());
        }
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            disconnectCurrent();
            scheduler.shutdown();
            try {
                scheduler.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private final class WsListener implements WebSocket.Listener {
        private final StrideSettingsSnapshot connectSnap;
        private final StringBuilder textBuffer = new StringBuilder();

        WsListener(StrideSettingsSnapshot connectSnap) {
            this.connectSnap = connectSnap;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            activeSocket = webSocket;
            authenticated.set(false);
            authRejected.set(false);
            String serverId = connectSnap.network().serverId();
            Map<String, Object> authPayload = Map.of(
                    "serverId", serverId,
                    "pluginVersion", pluginVersion,
                    "token", connectSnap.panel().serverToken() == null ? "" : connectSnap.panel().serverToken(),
                    "velocityNetworkMode", connectSnap.network().velocityNetworkMode(),
                    "locale", connectSnap.network().locale()
            );
            String authJson = PanelProtocolV1.encode("auth", "auth-" + serverId, serverId, authPayload);
            webSocket.sendText(authJson, true);
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            textBuffer.append(data);
            if (!last) {
                webSocket.request(1);
                return null;
            }
            String fullMessage = textBuffer.toString();
            textBuffer.setLength(0);
            scheduler.execute(() -> handleMessage(webSocket, fullMessage));
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onPing(WebSocket webSocket, ByteBuffer message) {
            webSocket.sendPong(message);
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            authenticated.set(false);
            if (activeSocket == webSocket) {
                activeSocket = null;
            }
            if (statusCode == 4001) {
                authRejected.set(true);
                logger.warning("[Stride Panel] Server token rejected by panel (close 4001): " + reason);
            } else {
                scheduleReconnectAfterFailure(settingsService.snapshot().panel());
            }
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            authenticated.set(false);
            if (activeSocket == webSocket) {
                activeSocket = null;
            }
            scheduleReconnectAfterFailure(settingsService.snapshot().panel());
        }

        private void handleMessage(WebSocket webSocket, String rawJson) {
            PanelProtocolV1.Envelope env = PanelProtocolV1.decode(rawJson);
            if (env == null) return;

            String myServerId = settingsService.snapshot().network().serverId();
            if ("auth_ok".equals(env.type())) {
                authenticated.set(true);
                authRejected.set(false);
                currentBackoffMs.set(Math.max(200L, settingsService.snapshot().panel().reconnectMinMs()));
                logger.info("[Stride Panel] Connected and authenticated as '" + myServerId + "'.");
                return;
            }
            if ("auth_error".equals(env.type())) {
                authenticated.set(false);
                authRejected.set(true);
                logger.warning("[Stride Panel] Authentication failed: " + env.payload());
                return;
            }

            if (env.serverId() != null && !"*".equals(env.serverId()) && !myServerId.equals(env.serverId())) {
                return;
            }
            Map<String, Object> result = commandHandler.handleCommand(env);
            String replyJson = PanelProtocolV1.encode("command_result", env.id(), myServerId, result);
            webSocket.sendText(replyJson, true);
        }
    }
}
