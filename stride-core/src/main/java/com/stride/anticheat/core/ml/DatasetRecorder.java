package com.stride.anticheat.core.ml;

import com.google.gson.Gson;
import com.stride.anticheat.core.player.StridePlayer;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Asynchronous per-tick / per-attack combat dataset recorder triggered via {@code /ac record <player> <legit|cheat>}.
 * Never blocks Netty threads: enqueues compact records to a dedicated daemon writer thread.
 */
public final class DatasetRecorder implements CombatTelemetryListener, Closeable {
    public record RecordingInfo(
            UUID playerUuid,
            String playerName,
            String label,
            Path filePath,
            long sampleCount
    ) {
    }

    private static final class RecordingSession {
        final UUID playerUuid;
        final String playerName;
        final String label;
        final Path filePath;
        final BufferedWriter writer;
        final AtomicLong sampleCount = new AtomicLong();
        volatile float lastDeltaYaw;
        volatile float lastDeltaPitch;
        volatile float lastYawAccel;
        volatile float lastPitchAccel;

        RecordingSession(UUID playerUuid, String playerName, String label, Path filePath, BufferedWriter writer) {
            this.playerUuid = playerUuid;
            this.playerName = playerName;
            this.label = label;
            this.filePath = filePath;
            this.writer = writer;
        }
    }

    private static final DateTimeFormatter FILE_TIME_FMT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
            .withZone(ZoneOffset.UTC);

    private final Path datasetsDir;
    private final Gson gson = new Gson();
    private final ConcurrentHashMap<UUID, RecordingSession> activeSessions = new ConcurrentHashMap<>();
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Stride-ML-Recorder");
        t.setDaemon(true);
        return t;
    });

    public DatasetRecorder(Path dataFolder) {
        this.datasetsDir = dataFolder.resolve("datasets");
    }

    public RecordingInfo startRecording(UUID playerUuid, String playerName, String rawLabel) throws IOException {
        String label = normalizeLabel(rawLabel);
        stopRecording(playerUuid);
        Files.createDirectories(datasetsDir);
        String ts = FILE_TIME_FMT.format(Instant.now());
        String safeName = playerName.replaceAll("[^a-zA-Z0-9_-]", "_");
        Path file = datasetsDir.resolve(safeName + "_" + label + "_" + ts + ".jsonl");
        BufferedWriter writer = Files.newBufferedWriter(
                file, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING
        );
        RecordingSession session = new RecordingSession(playerUuid, playerName, label, file, writer);
        activeSessions.put(playerUuid, session);
        return new RecordingInfo(playerUuid, playerName, label, file, 0L);
    }

    @Nullable
    public RecordingInfo stopRecording(UUID playerUuid) {
        RecordingSession removed = activeSessions.remove(playerUuid);
        if (removed == null) {
            return null;
        }
        ioExecutor.execute(() -> {
            try {
                removed.writer.flush();
                removed.writer.close();
            } catch (IOException ignored) {
            }
        });
        return new RecordingInfo(
                removed.playerUuid,
                removed.playerName,
                removed.label,
                removed.filePath,
                removed.sampleCount.get()
        );
    }

    public boolean isRecording(UUID playerUuid) {
        return activeSessions.containsKey(playerUuid);
    }

    @Nullable
    public RecordingInfo getActiveInfo(UUID playerUuid) {
        RecordingSession s = activeSessions.get(playerUuid);
        if (s == null) return null;
        return new RecordingInfo(s.playerUuid, s.playerName, s.label, s.filePath, s.sampleCount.get());
    }

    @Override
    public void onRotationTick(
            StridePlayer player,
            float deltaYaw,
            float deltaPitch,
            double estimatedGcd,
            int aimLockTicks,
            long nowMillis
    ) {
        if (activeSessions.isEmpty()) {
            return;
        }
        RecordingSession session = activeSessions.get(player.uuid());
        if (session == null) {
            return;
        }
        float yawAccel = deltaYaw - session.lastDeltaYaw;
        float pitchAccel = deltaPitch - session.lastDeltaPitch;
        float jerk = (float) Math.hypot(yawAccel - session.lastYawAccel, pitchAccel - session.lastPitchAccel);
        session.lastDeltaYaw = deltaYaw;
        session.lastDeltaPitch = deltaPitch;
        session.lastYawAccel = yawAccel;
        session.lastPitchAccel = pitchAccel;

        enqueueRecord(session, Map.ofEntries(
                Map.entry("ts", nowMillis),
                Map.entry("player", session.playerName),
                Map.entry("label", session.label),
                Map.entry("event", "rot"),
                Map.entry("dy", deltaYaw),
                Map.entry("dp", deltaPitch),
                Map.entry("yaw_accel", yawAccel),
                Map.entry("pitch_accel", pitchAccel),
                Map.entry("jerk", jerk),
                Map.entry("gcd", estimatedGcd),
                Map.entry("aim_lock_ticks", aimLockTicks)
        ));
    }

    @Override
    public void onAttack(
            StridePlayer player,
            double targetDist,
            double fovDeg,
            boolean rayHit,
            boolean zeroTickEntry,
            long clickIntervalMs,
            int aimLockTicks,
            double estimatedGcd,
            long nowMillis
    ) {
        if (activeSessions.isEmpty()) {
            return;
        }
        RecordingSession session = activeSessions.get(player.uuid());
        if (session == null) {
            return;
        }
        float jerk = (float) Math.hypot(session.lastYawAccel, session.lastPitchAccel);
        enqueueRecord(session, Map.ofEntries(
                Map.entry("ts", nowMillis),
                Map.entry("player", session.playerName),
                Map.entry("label", session.label),
                Map.entry("event", "hit"),
                Map.entry("dy", session.lastDeltaYaw),
                Map.entry("dp", session.lastDeltaPitch),
                Map.entry("yaw_accel", session.lastYawAccel),
                Map.entry("pitch_accel", session.lastPitchAccel),
                Map.entry("jerk", jerk),
                Map.entry("gcd", estimatedGcd),
                Map.entry("aim_lock_ticks", aimLockTicks),
                Map.entry("fov", fovDeg),
                Map.entry("dist", targetDist),
                Map.entry("ray_hit", rayHit ? 1 : 0),
                Map.entry("zero_tick", zeroTickEntry ? 1 : 0),
                Map.entry("click_ms", clickIntervalMs > 0 ? clickIntervalMs : 120)
        ));
    }

    private void enqueueRecord(RecordingSession session, Map<String, Object> row) {
        String jsonLine = gson.toJson(row);
        session.sampleCount.incrementAndGet();
        ioExecutor.execute(() -> {
            try {
                session.writer.write(jsonLine);
                session.writer.newLine();
            } catch (IOException ignored) {
            }
        });
    }

    private static String normalizeLabel(String rawLabel) {
        String norm = rawLabel == null ? "" : rawLabel.trim().toLowerCase(Locale.ROOT);
        if (!"legit".equals(norm) && !"cheat".equals(norm)) {
            throw new IllegalArgumentException("Label must be 'legit' or 'cheat'");
        }
        return norm;
    }

    @Override
    public void close() {
        for (UUID uuid : activeSessions.keySet()) {
            stopRecording(uuid);
        }
        ioExecutor.shutdown();
        try {
            ioExecutor.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
