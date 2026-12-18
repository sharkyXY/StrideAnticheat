package com.stride.anticheat.tests;

import com.stride.anticheat.api.ActionType;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.api.StrideEventBridge;
import com.stride.anticheat.api.StrideFlagData;
import com.stride.anticheat.api.StridePunishData;
import com.stride.anticheat.core.panel.PanelCommandHandler;
import com.stride.anticheat.core.panel.PanelProtocolV1;
import com.stride.anticheat.core.panel.PanelWebSocketClient;
import com.stride.anticheat.core.player.PlayerRegistry;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.registry.CheckRegistry;
import com.stride.anticheat.core.replay.ReplayService;
import com.stride.anticheat.core.settings.ModuleDependencyGraph;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.settings.YamlSettingsStore;
import com.stride.anticheat.core.storage.SqlStorageService;
import com.stride.anticheat.core.violations.BanWaveService;
import com.stride.anticheat.core.violations.FlagService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

final class PanelProtocolAndWebSocketTest {
    @TempDir
    Path tempDir;

    private CheckRegistry registry;
    private SettingsService settings;
    private PlayerRegistry players;
    private SqlStorageService storage;
    private ReplayService replayService;
    private BanWaveService banWaveService;
    private PanelCommandHandler commandHandler;
    private FlagService flagService;
    private PanelWebSocketClient client;

    private final List<String> executedCommands = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        registry = new CheckRegistry();
        registry.registerDefaults();
        players = new PlayerRegistry();
        settings = new SettingsService(
                new YamlSettingsStore(tempDir.resolve("config.yml")),
                new ModuleDependencyGraph(),
                StrideEventBridge.NO_OP
        );
        settings.initialize(registry.all());
        StrideSettingsSnapshot snap = settings.snapshot();
        storage = new SqlStorageService(tempDir, snap.database());
        replayService = new ReplayService(settings, tempDir);
        banWaveService = new BanWaveService(settings, storage, StrideEventBridge.NO_OP, executedCommands::add);
        commandHandler = new PanelCommandHandler(
                settings,
                players,
                storage,
                null,
                replayService,
                banWaveService,
                null,
                new PanelCommandHandler.ServerRuntimeBridge() {
                    @Override
                    public double currentTps() {
                        return 19.95;
                    }

                    @Override
                    public double averageMspt() {
                        return 11.2;
                    }

                    @Override
                    public void executeConsoleCommand(String command) {
                        executedCommands.add(command);
                    }
                }
        );
        client = new PanelWebSocketClient(settings, commandHandler, "0.2.0-test", Logger.getLogger("PanelWsTest"));
        settings.addLifecycleListener(client);
        settings.addPersistenceHook((entry, nextSnap, prop) -> client.publishAuditEntry(entry));

        flagService = new FlagService(
                settings,
                registry,
                StrideEventBridge.NO_OP,
                storage,
                null,
                null,
                (flag, srv) -> client.publishFlagAlert(flag),
                (p, punish) -> client.publishPunish(punish)
        );
    }

    @AfterEach
    void tearDown() {
        client.close();
        replayService.close();
        storage.close();
    }

    @Test
    void invalidTokenIsRejectedCleanlyByPanel() throws Exception {
        try (MiniTestWsServer server = new MiniTestWsServer(0, "expected-secret-token")) {
            StrideSettingsSnapshot withBadToken = withSecretsAndPanel(
                    settings.snapshot(),
                    true,
                    "ws://127.0.0.1:" + server.port() + "/ws/agent",
                    "wrong-token"
            );
            settings.reloadFromStore(com.stride.anticheat.core.settings.ActorContext.of("TEST", "TEST"));
            // Inject panel config via ReplaceSnapshot
            settings.applyMutation(
                    new com.stride.anticheat.core.settings.SettingsMutation.ReplaceSnapshot(withBadToken),
                    com.stride.anticheat.core.settings.ActorContext.of("TEST", "TEST")
            );
            client.start();

            long deadline = System.currentTimeMillis() + 3_000L;
            while (!client.wasAuthRejected() && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L);
            }
            assertTrue(client.wasAuthRejected(), "Expected invalid token to trigger auth rejection");
            assertFalse(client.isConnected());
        }
    }

    @Test
    void panelTogglesModuleChangesThresholdFiltersSecretsReceivesAlertsAndReconnects() throws Exception {
        MiniTestWsServer server = new MiniTestWsServer(0, "valid-panel-token");
        try {
            StrideSettingsSnapshot configured = withSecretsAndPanel(
                    settings.snapshot(),
                    true,
                    "ws://127.0.0.1:" + server.port() + "/ws/agent",
                    "valid-panel-token"
            );
            settings.applyMutation(
                    new com.stride.anticheat.core.settings.SettingsMutation.ReplaceSnapshot(configured),
                    com.stride.anticheat.core.settings.ActorContext.of("TEST", "TEST")
            );
            client.start();

            awaitTrue(() -> client.isConnected(), 4_000L, "Panel client did not authenticate in time");
            String authRaw = server.awaitMessage(2_000L);
            assertNotNull(authRaw);
            assertEquals("auth", PanelProtocolV1.decode(authRaw).type());

            // 1. Secret isolation check on get_settings
            server.sendJson(PanelProtocolV1.encode("get_settings", "req-settings", "survival-1", Map.of()));
            String settingsResp = awaitType(server, "command_result", 2_000L);
            assertFalse(settingsResp.contains("s3cr3t-db-pw"));
            assertFalse(settingsResp.contains("valid-panel-token"));
            assertFalse(settingsResp.contains("redis://:secret-redis"));
            assertFalse(settingsResp.contains("discord-webhook-secret"));

            // 2. Toggle module & set threshold remotely from panel
            long beforeRev = settings.snapshot().revision();
            server.sendJson(PanelProtocolV1.encode("toggle_module", "req-mod", "survival-1", Map.of(
                    "module", "movement",
                    "enabled", false,
                    "actor", "panel:admin1"
            )));
            String modResp = awaitType(server, "command_result", 2_000L);
            assertTrue(modResp.contains("\"success\":true"));
            assertFalse(settings.snapshot().isModuleEnabled(ModuleId.MOVEMENT, null));

            server.sendJson(PanelProtocolV1.encode("set_thresholds", "req-thr", "survival-1", Map.of(
                    "checkId", "combat.reach",
                    "maxVl", 19.5,
                    "bufferThreshold", 4.0,
                    "actor", "panel:admin1"
            )));
            awaitType(server, "command_result", 2_000L);
            assertEquals(19.5, settings.snapshot().effectiveCheck("combat.reach", null).maxVl(), 1e-6);

            // 3. Verify rollback via panel restores previous revision
            server.sendJson(PanelProtocolV1.encode("rollback", "req-rb", "survival-1", Map.of(
                    "revision", beforeRev + 1,
                    "actor", "panel:admin1"
            )));
            awaitType(server, "command_result", 2_000L);
            assertTrue(settings.snapshot().isModuleEnabled(ModuleId.MOVEMENT, null));

            // 4. Verify BanWave queue listing & cancellation from panel
            settings.applyMutation(new com.stride.anticheat.core.settings.SettingsMutation.SetModuleEnabled(ModuleId.BAN_WAVES, true, null),
                    com.stride.anticheat.core.settings.ActorContext.of("TEST", "TEST"));
            StridePlayer suspect = players.getOrCreate(UUID.randomUUID(), "PanelSuspect", 769, "world", null);
            suspect.exemptions().markJoined(0L);
            banWaveService.enqueue(suspect, new StridePunishData(
                    suspect.uuid(), suspect.name(), "world", ModuleId.COMBAT, "combat.reach", ActionType.BAN_WAVE, 12.0, "ban PanelSuspect", "Reach"
            ));
            server.sendJson(PanelProtocolV1.encode("banwave_cancel", "req-bw", "survival-1", Map.of(
                    "player", "PanelSuspect",
                    "actor", "panel:mod1"
            )));
            awaitType(server, "command_result", 2_000L);
            assertTrue(banWaveService.listPending().isEmpty());

            // 5. Real-time alert streaming
            assertTrue(flagService.flag(suspect, "badpackets.invalid_pitch", 2.0, 2.0, "pitch=99"));
            String alertMsg = awaitType(server, "alert", 2_000L);
            assertTrue(alertMsg.contains("PanelSuspect"));
            assertTrue(alertMsg.contains("badpackets.invalid_pitch"));

            // 6. Drop panel server -> anticheat keeps working autonomously
            int reusedPort = server.port();
            server.close();
            awaitTrue(() -> !client.isConnected(), 3_000L, "Client should detect panel disconnect");
            assertTrue(flagService.flag(suspect, "badpackets.invalid_pitch", 2.0, 2.0, "while-panel-down"));

            // 7. Bring panel back up on same port -> client automatically reconnects & streams alerts
            try (MiniTestWsServer restartedServer = new MiniTestWsServer(reusedPort, "valid-panel-token")) {
                awaitTrue(() -> client.isConnected(), 5_000L, "Client should auto-reconnect after panel restart");
                String reAuth = restartedServer.awaitMessage(2_000L);
                assertEquals("auth", PanelProtocolV1.decode(reAuth).type());
                assertTrue(flagService.flag(suspect, "badpackets.invalid_pitch", 2.0, 2.0, "after-reconnect"));
                String postReconnectAlert = awaitType(restartedServer, "alert", 2_000L);
                assertTrue(postReconnectAlert.contains("after-reconnect"));
            }
        } finally {
            server.close();
        }
    }

    private static StrideSettingsSnapshot withSecretsAndPanel(
            StrideSettingsSnapshot base,
            boolean panelEnabled,
            String wsUrl,
            String token
    ) {
        return new StrideSettingsSnapshot(
                base.revision(),
                base.network(),
                new StrideSettingsSnapshot.DatabaseConfig(
                        StrideSettingsSnapshot.StorageBackend.SQLITE, "stride.db", "127.0.0.1", 3306, "stride", "dbadmin", "s3cr3t-db-pw", 4
                ),
                new StrideSettingsSnapshot.RedisConfig(false, "redis://:secret-redis@127.0.0.1:6379", "stride"),
                new StrideSettingsSnapshot.DiscordConfig(false, "https://discord.com/api/webhooks/123/discord-webhook-secret", 5.0, 2000L),
                base.exemptions(),
                new StrideSettingsSnapshot.PanelConfig(panelEnabled, wsUrl, token, 200L, 1000L, 30_000L),
                base.modules(),
                base.checks(),
                base.worldOverrides()
        );
    }

    private static void awaitTrue(java.util.function.BooleanSupplier cond, long timeoutMs, String msg) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!cond.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Thread.sleep(25L);
        }
        assertTrue(cond.getAsBoolean(), msg);
    }

    private static String awaitType(MiniTestWsServer server, String expectedType, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            String msg = server.awaitMessage(Math.max(50L, deadline - System.currentTimeMillis()));
            if (msg == null) break;
            PanelProtocolV1.Envelope env = PanelProtocolV1.decode(msg);
            if (env != null && expectedType.equals(env.type())) {
                return msg;
            }
        }
        fail("Timed out waiting for message type: " + expectedType);
        return "";
    }

    /**
     * Minimal RFC-6455 WebSocket server over JDK ServerSocket for isolated E2E testing.
     */
    private static final class MiniTestWsServer implements AutoCloseable {
        private final ServerSocket serverSocket;
        private final String expectedToken;
        private final BlockingQueue<String> inbound = new LinkedBlockingQueue<>();
        private final Thread acceptThread;
        private volatile Socket clientSocket;
        private volatile OutputStream out;
        private volatile boolean stopped;

        MiniTestWsServer(int port, String expectedToken) throws IOException {
            this.serverSocket = new ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"));
            this.expectedToken = expectedToken;
            this.acceptThread = new Thread(this::acceptLoop, "MiniTestWs-Accept");
            this.acceptThread.setDaemon(true);
            this.acceptThread.start();
        }

        int port() {
            return serverSocket.getLocalPort();
        }

        String awaitMessage(long timeoutMs) throws InterruptedException {
            return inbound.poll(timeoutMs, TimeUnit.MILLISECONDS);
        }

        synchronized void sendJson(String json) throws IOException {
            if (out != null) {
                writeFrame(out, 0x1, json.getBytes(StandardCharsets.UTF_8));
            }
        }

        private void acceptLoop() {
            while (!stopped) {
                try {
                    Socket sock = serverSocket.accept();
                    this.clientSocket = sock;
                    handleClient(sock);
                } catch (IOException ignored) {
                    if (stopped) break;
                }
            }
        }

        private void handleClient(Socket sock) {
            try {
                BufferedInputStream in = new BufferedInputStream(sock.getInputStream());
                OutputStream os = sock.getOutputStream();
                this.out = os;
                if (!performHandshake(in, os)) {
                    sock.close();
                    return;
                }
                while (!stopped && !sock.isClosed()) {
                    WsFrame frame = readFrame(in);
                    if (frame == null || frame.opcode == 0x8) {
                        break;
                    }
                    if (frame.opcode == 0x9) {
                        writeFrame(os, 0xA, frame.payload);
                        continue;
                    }
                    if (frame.opcode == 0x1) {
                        String text = new String(frame.payload, StandardCharsets.UTF_8);
                        PanelProtocolV1.Envelope env = PanelProtocolV1.decode(text);
                        inbound.offer(text);
                        if (env != null && "auth".equals(env.type())) {
                            Object tok = env.payload() != null ? env.payload().get("token") : null;
                            if (expectedToken.equals(tok)) {
                                sendJson(PanelProtocolV1.encode("auth_ok", env.id(), env.serverId(), Map.of("acceptedProtocol", 1)));
                            } else {
                                sendJson(PanelProtocolV1.encode("auth_error", env.id(), env.serverId(), Map.of("code", "INVALID_TOKEN")));
                                byte[] closePayload = new byte[]{(byte) (4001 >> 8), (byte) (4001 & 0xFF)};
                                writeFrame(os, 0x8, closePayload);
                                break;
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            } finally {
                try {
                    sock.close();
                } catch (IOException ignored) {
                }
            }
        }

        private static boolean performHandshake(InputStream in, OutputStream os) throws Exception {
            ByteArrayOutputStream hdr = new ByteArrayOutputStream();
            int state = 0;
            int b;
            while ((b = in.read()) != -1) {
                hdr.write(b);
                if (state == 0 && b == '\r') state = 1;
                else if (state == 1 && b == '\n') state = 2;
                else if (state == 2 && b == '\r') state = 3;
                else if (state == 3 && b == '\n') break;
                else state = 0;
            }
            String headerText = hdr.toString(StandardCharsets.US_ASCII);
            String key = null;
            for (String line : headerText.split("\r\n")) {
                if (line.regionMatches(true, 0, "Sec-WebSocket-Key:", 0, "Sec-WebSocket-Key:".length())) {
                    key = line.substring("Sec-WebSocket-Key:".length()).trim();
                    break;
                }
            }
            if (key == null) return false;
            String acceptSeed = key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
            String accept = Base64.getEncoder().encodeToString(
                    MessageDigest.getInstance("SHA-1").digest(acceptSeed.getBytes(StandardCharsets.US_ASCII))
            );
            String response = "HTTP/1.1 101 Switching Protocols\r\n"
                    + "Upgrade: websocket\r\n"
                    + "Connection: Upgrade\r\n"
                    + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
            os.write(response.getBytes(StandardCharsets.US_ASCII));
            os.flush();
            return true;
        }

        private record WsFrame(int opcode, byte[] payload) {}

        private static WsFrame readFrame(InputStream in) throws IOException {
            int b0 = in.read();
            if (b0 < 0) return null;
            int opcode = b0 & 0x0F;
            int b1 = in.read();
            if (b1 < 0) throw new EOFException();
            boolean masked = (b1 & 0x80) != 0;
            long len = b1 & 0x7F;
            if (len == 126) {
                len = ((in.read() & 0xFF) << 8) | (in.read() & 0xFF);
            } else if (len == 127) {
                len = 0;
                for (int i = 0; i < 8; i++) {
                    len = (len << 8) | (in.read() & 0xFF);
                }
            }
            byte[] mask = new byte[4];
            if (masked && in.readNBytes(mask, 0, 4) < 4) throw new EOFException();
            byte[] payload = in.readNBytes((int) len);
            if (payload.length < len) throw new EOFException();
            if (masked) {
                for (int i = 0; i < payload.length; i++) {
                    payload[i] ^= mask[i % 4];
                }
            }
            return new WsFrame(opcode, payload);
        }

        private static synchronized void writeFrame(OutputStream os, int opcode, byte[] payload) throws IOException {
            os.write(0x80 | (opcode & 0x0F));
            int len = payload.length;
            if (len <= 125) {
                os.write(len);
            } else if (len <= 65535) {
                os.write(126);
                os.write((len >> 8) & 0xFF);
                os.write(len & 0xFF);
            } else {
                os.write(127);
                for (int i = 7; i >= 0; i--) {
                    os.write((len >> (8 * i)) & 0xFF);
                }
            }
            os.write(payload);
            os.flush();
        }

        @Override
        public void close() throws IOException {
            stopped = true;
            if (clientSocket != null) {
                clientSocket.close();
            }
            serverSocket.close();
        }
    }
}
