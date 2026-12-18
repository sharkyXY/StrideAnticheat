package com.stride.anticheat.core.violations;

import com.stride.anticheat.api.ActionType;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.api.StrideEventBridge;
import com.stride.anticheat.api.StridePunishData;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.storage.SqlStorageService;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Deferred ban wave queue with SQL persistence, cancellation before wave execution,
 * and cancellable {@link StridePunishData} event verification per execution.
 */
public final class BanWaveService {
    private final SettingsService settingsService;
    private final @Nullable SqlStorageService storage;
    private final StrideEventBridge eventBridge;
    private final Consumer<String> commandExecutor;
    private final CopyOnWriteArrayList<BanWaveEntry> pendingQueue = new CopyOnWriteArrayList<>();
    private final AtomicLong localIdSeq = new AtomicLong(1L);
    private volatile long lastWaveExecutedMillis = System.currentTimeMillis();

    public BanWaveService(
            SettingsService settingsService,
            @Nullable SqlStorageService storage,
            StrideEventBridge eventBridge,
            Consumer<String> commandExecutor
    ) {
        this.settingsService = settingsService;
        this.storage = storage;
        this.eventBridge = eventBridge;
        this.commandExecutor = commandExecutor;
        reloadPendingFromStorage();
    }

    public void reloadPendingFromStorage() {
        if (storage == null) {
            return;
        }
        pendingQueue.clear();
        pendingQueue.addAll(storage.listPendingBanWavesSync());
    }

    public synchronized @Nullable BanWaveEntry enqueue(StridePlayer player, StridePunishData punishData) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.BAN_WAVES, player.worldName())) {
            return null;
        }
        for (BanWaveEntry existing : pendingQueue) {
            if (existing.playerUuid().equals(player.uuid()) && "PENDING".equals(existing.status())) {
                return existing;
            }
        }
        long now = System.currentTimeMillis();
        String cmd = (punishData.command() == null || punishData.command().isBlank())
                ? "ban " + player.name() + " Stride Anticheat [BanWave]"
                : punishData.command();
        BanWaveEntry draft = new BanWaveEntry(
                0L,
                now,
                snap.network().serverId(),
                player.uuid(),
                player.name(),
                punishData.checkId(),
                punishData.reason(),
                cmd,
                "PENDING"
        );
        long assignedId = storage != null ? storage.insertBanWaveSync(draft) : localIdSeq.getAndIncrement();
        if (assignedId <= 0) {
            assignedId = localIdSeq.getAndIncrement();
        }
        BanWaveEntry stored = new BanWaveEntry(
                assignedId,
                draft.createdMillis(),
                draft.serverId(),
                draft.playerUuid(),
                draft.playerName(),
                draft.checkId(),
                draft.reason(),
                draft.command(),
                "PENDING"
        );
        pendingQueue.add(stored);
        return stored;
    }

    public List<BanWaveEntry> listPending() {
        return List.copyOf(pendingQueue);
    }

    public synchronized boolean cancelById(long id) {
        for (int i = 0; i < pendingQueue.size(); i++) {
            BanWaveEntry e = pendingQueue.get(i);
            if (e.id() == id) {
                pendingQueue.remove(i);
                if (storage != null) {
                    storage.updateBanWaveStatusSync(id, "CANCELLED");
                }
                return true;
            }
        }
        return false;
    }

    public synchronized boolean cancelByPlayerName(String playerName) {
        for (int i = 0; i < pendingQueue.size(); i++) {
            BanWaveEntry e = pendingQueue.get(i);
            if (e.playerName().equalsIgnoreCase(playerName)) {
                pendingQueue.remove(i);
                if (storage != null) {
                    storage.updateBanWaveStatusSync(e.id(), "CANCELLED");
                }
                return true;
            }
        }
        return false;
    }

    /**
     * Executes all queued bans (firing cancellable StridePunishEvent per entry).
     *
     * @return count of executed bans (cancelled by external plugin events stay unexecuted or are skipped).
     */
    public synchronized int executeWave() {
        lastWaveExecutedMillis = System.currentTimeMillis();
        if (pendingQueue.isEmpty()) {
            return 0;
        }
        List<BanWaveEntry> snapshot = new ArrayList<>(pendingQueue);
        int executed = 0;
        for (BanWaveEntry entry : snapshot) {
            StridePunishData data = new StridePunishData(
                    entry.playerUuid(),
                    entry.playerName(),
                    "world",
                    ModuleId.BAN_WAVES,
                    entry.checkId(),
                    ActionType.BAN,
                    0.0,
                    entry.command(),
                    entry.reason()
            );
            pendingQueue.remove(entry);
            if (!eventBridge.firePunish(data)) {
                if (storage != null) {
                    storage.updateBanWaveStatusSync(entry.id(), "CANCELLED");
                }
                continue;
            }
            commandExecutor.accept(entry.command());
            if (storage != null) {
                storage.updateBanWaveStatusSync(entry.id(), "EXECUTED");
            }
            executed++;
        }
        return executed;
    }

    public void tickScheduledWave(long nowMillis) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleActiveAnywhere(ModuleId.BAN_WAVES)) {
            return;
        }
        long intervalHours = Math.max(1, snap.network().banWaveIntervalHours());
        long intervalMs = intervalHours * 3_600_000L;
        if (nowMillis - lastWaveExecutedMillis >= intervalMs && !pendingQueue.isEmpty()) {
            executeWave();
        }
    }
}
