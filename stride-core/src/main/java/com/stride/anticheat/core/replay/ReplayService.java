package com.stride.anticheat.core.replay;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import org.jetbrains.annotations.Nullable;

import java.io.Closeable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Maintains the 30-second per-player memory ring buffer and asynchronously persists snapshots on flags.
 */
public final class ReplayService implements Closeable {
    private static final long SAVE_COOLDOWN_MS = 12_000L;
    private static final DateTimeFormatter FILE_TIME_FMT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
            .withZone(ZoneOffset.UTC);

    private final SettingsService settingsService;
    private final Path replaysDir;
    private final Gson gson = new GsonBuilder().create();
    private final ExecutorService ioExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Stride-Replay-IO");
        t.setDaemon(true);
        return t;
    });

    public ReplayService(SettingsService settingsService, Path dataFolder) {
        this.settingsService = settingsService;
        this.replaysDir = dataFolder.resolve("replays");
    }

    public void recordFrame(
            StridePlayer player,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            boolean sneaking,
            boolean sprinting,
            boolean onGround,
            boolean swimming,
            boolean gliding,
            int actionFlag,
            long nowMillis
    ) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.REPLAY, player.worldName())) {
            return;
        }
        ReplayState st = player.getOrCreateModuleState(ModuleId.REPLAY, ReplayState::new);
        st.append(new ReplayFrame(nowMillis, x, y, z, yaw, pitch, sneaking, sprinting, onGround, swimming, gliding, actionFlag));
    }

    /**
     * Captures the trailing {@code replaySeconds} ring buffer and saves it asynchronously to disk.
     *
     * @return generated replay ID if scheduled, or null if skipped (module off / empty buffer / cooldown).
     */
    public @Nullable String captureOnFlag(StridePlayer player, String triggerCheckId, long nowMillis) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.REPLAY, player.worldName())) {
            return null;
        }
        if (!(player.getModuleState(ModuleId.REPLAY) instanceof ReplayState st)) {
            return null;
        }
        if (nowMillis - st.lastSavedMillis < SAVE_COOLDOWN_MS) {
            return null;
        }
        long windowMs = Math.max(5, snap.network().replaySeconds()) * 1000L;
        List<ReplayFrame> frames = st.snapshotWindow(windowMs, nowMillis);
        if (frames.isEmpty()) {
            return null;
        }
        st.lastSavedMillis = nowMillis;
        String safePlayer = player.name().replaceAll("[^a-zA-Z0-9_-]", "_");
        String replayId = safePlayer + "_" + FILE_TIME_FMT.format(Instant.ofEpochMilli(nowMillis));
        ReplayRecording recording = new ReplayRecording(
                replayId,
                player.uuid(),
                player.name(),
                player.worldName(),
                triggerCheckId,
                nowMillis,
                frames
        );
        ioExecutor.execute(() -> writeRecordingSync(recording));
        return replayId;
    }

    public boolean writeRecordingSync(ReplayRecording recording) {
        try {
            Files.createDirectories(replaysDir);
            Path outFile = replaysDir.resolve(recording.replayId() + ".json");
            Files.writeString(outFile, gson.toJson(recording), StandardCharsets.UTF_8);
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    public List<String> listReplays(String playerNameFilter) {
        if (!Files.exists(replaysDir)) {
            return Collections.emptyList();
        }
        String prefix = playerNameFilter == null ? "" : playerNameFilter.replaceAll("[^a-zA-Z0-9_-]", "_").toLowerCase();
        try (Stream<Path> stream = Files.list(replaysDir)) {
            return stream
                    .filter(Files::isRegularFile)
                    .map(p -> p.getFileName().toString())
                    .filter(name -> name.endsWith(".json"))
                    .map(name -> name.substring(0, name.length() - 5))
                    .filter(id -> prefix.isEmpty() || id.toLowerCase().startsWith(prefix))
                    .sorted(Comparator.reverseOrder())
                    .toList();
        } catch (IOException e) {
            return Collections.emptyList();
        }
    }

    public @Nullable ReplayRecording loadReplay(String replayIdOrPlayerName) {
        if (replayIdOrPlayerName == null || replayIdOrPlayerName.isBlank()) {
            return null;
        }
        Path direct = replaysDir.resolve(replayIdOrPlayerName.endsWith(".json") ? replayIdOrPlayerName : replayIdOrPlayerName + ".json");
        Path target = Files.exists(direct) ? direct : null;
        if (target == null) {
            List<String> matching = listReplays(replayIdOrPlayerName);
            if (!matching.isEmpty()) {
                target = replaysDir.resolve(matching.getFirst() + ".json");
            }
        }
        if (target == null || !Files.exists(target)) {
            return null;
        }
        try {
            String json = Files.readString(target, StandardCharsets.UTF_8);
            return gson.fromJson(json, ReplayRecording.class);
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public void close() {
        ioExecutor.shutdown();
        try {
            ioExecutor.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}
