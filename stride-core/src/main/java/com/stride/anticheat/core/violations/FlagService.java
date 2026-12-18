package com.stride.anticheat.core.violations;

import com.stride.anticheat.api.ActionType;
import com.stride.anticheat.api.CheckDescriptor;
import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.api.StrideEventBridge;
import com.stride.anticheat.api.StrideFlagData;
import com.stride.anticheat.api.StridePunishData;
import com.stride.anticheat.core.alerts.DiscordWebhookService;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.registry.CheckRegistry;
import com.stride.anticheat.core.settings.CheckConfig;
import com.stride.anticheat.core.settings.EscalationStep;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.storage.RedisSyncBridge;
import com.stride.anticheat.core.storage.SqlStorageService;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.List;

/**
 * Evaluates check samples against buffers, decays, permissions/exemptions, events, alerts, and punishment thresholds.
 */
public final class FlagService {
    public interface AlertSink {
        void dispatchFlagAlert(StrideFlagData data, String serverId);
    }

    public interface PunishmentExecutor {
        void executePunishment(StridePlayer player, StridePunishData data);
    }

    private final SettingsService settingsService;
    private final CheckRegistry checkRegistry;
    private final StrideEventBridge eventBridge;
    private final @Nullable SqlStorageService storage;
    private final @Nullable RedisSyncBridge redis;
    private final @Nullable DiscordWebhookService discord;
    private final AlertSink alertSink;
    private final PunishmentExecutor punishmentExecutor;

    public FlagService(
            SettingsService settingsService,
            CheckRegistry checkRegistry,
            StrideEventBridge eventBridge,
            @Nullable SqlStorageService storage,
            @Nullable RedisSyncBridge redis,
            @Nullable DiscordWebhookService discord,
            AlertSink alertSink,
            PunishmentExecutor punishmentExecutor
    ) {
        this.settingsService = settingsService;
        this.checkRegistry = checkRegistry;
        this.eventBridge = eventBridge;
        this.storage = storage;
        this.redis = redis;
        this.discord = discord;
        this.alertSink = alertSink;
        this.punishmentExecutor = punishmentExecutor;
    }

    public boolean flag(
            StridePlayer player,
            String checkId,
            double bufferIncrement,
            double vlIncrement,
            String details
    ) {
        long nowMillis = System.currentTimeMillis();
        StrideSettingsSnapshot snapshot = settingsService.snapshot();

        CheckConfig checkConfig = snapshot.effectiveCheck(checkId, player.worldName());
        if (checkConfig == null || checkConfig.mode() == CheckMode.OFF) {
            return false;
        }

        boolean exempt = checkConfig.module() == com.stride.anticheat.api.ModuleId.EXPLOIT_GUARD
                ? player.exemptions().isBypassPermission()
                : player.exemptions().isExempt(snapshot.exemptions(), nowMillis);
        if (exempt) {
            return false;
        }

        ViolationTracker.CheckViolationState state = player.violations().stateFor(checkId);
        ViolationTracker.FlagEvaluation eval = state.recordSample(checkConfig, bufferIncrement, vlIncrement, nowMillis);
        if (!eval.flagged()) {
            return false;
        }

        CheckDescriptor descriptor = checkRegistry.get(checkId);
        String displayName = descriptor != null ? descriptor.displayName() : checkId;
        long pingMs = player.transactions().getSmoothedRttMs();

        StrideFlagData flagData = new StrideFlagData(
                player.uuid(),
                player.name(),
                player.worldName(),
                checkConfig.module(),
                checkId,
                displayName,
                checkConfig.mode(),
                eval.currentVl(),
                vlIncrement,
                checkConfig.maxVl(),
                eval.currentBuffer(),
                pingMs,
                details
        );

        if (!eventBridge.fireFlag(flagData)) {
            return false;
        }

        String serverId = snapshot.network().serverId();
        alertSink.dispatchFlagAlert(flagData, serverId);

        if (storage != null) {
            storage.saveViolationAsync(new ViolationRecord(
                    0L,
                    nowMillis,
                    serverId,
                    player.uuid(),
                    player.name(),
                    player.worldName(),
                    checkConfig.module().key(),
                    checkId,
                    eval.currentVl(),
                    pingMs,
                    details
            ));
        }

        if (redis != null) {
            redis.publishAlert(new RedisSyncBridge.SyncAlertMessage(
                    serverId, player.name(), displayName, eval.currentVl(), pingMs, details
            ));
        }

        if (discord != null && snapshot.isModuleEnabled(ModuleId.DISCORD_WEBHOOK, player.worldName())) {
            discord.sendFlagAlert(snapshot.discord(), serverId, flagData);
        }

        if (checkConfig.mode() == CheckMode.ALERTS_AND_PUNISH) {
            evaluateEscalations(player, checkConfig, state, eval.currentVl());
        }
        return true;
    }

    public void rewardLegitTick(StridePlayer player, String checkId) {
        StrideSettingsSnapshot snapshot = settingsService.snapshot();
        CheckConfig cfg = snapshot.effectiveCheck(checkId, player.worldName());
        if (cfg != null && cfg.bufferDecay() > 0.0) {
            player.violations().stateFor(checkId).decayBuffer(cfg.bufferDecay());
        }
    }

    private void evaluateEscalations(
            StridePlayer player,
            CheckConfig checkConfig,
            ViolationTracker.CheckViolationState state,
            double currentVl
    ) {
        List<EscalationStep> steps = checkConfig.escalations().stream()
                .sorted(Comparator.comparingDouble(EscalationStep::vlThreshold))
                .toList();

        for (EscalationStep step : steps) {
            if (step.actionType() == ActionType.ALERT) {
                continue;
            }
            if (checkConfig.module() == ModuleId.ML
                    && (step.actionType() == ActionType.BAN || step.actionType() == ActionType.BAN_WAVE || step.actionType() == ActionType.KICK)) {
                boolean allowedByCorroboration = false;
                if (player.getModuleState(ModuleId.ML) instanceof com.stride.anticheat.core.ml.MlState mlState) {
                    boolean recentDet = mlState.lastDeterministicCombatFlagMillis > 0L
                            && (System.currentTimeMillis() - mlState.lastDeterministicCombatFlagMillis) <= 30_000L;
                    allowedByCorroboration = recentDet || mlState.consecutiveHighWindows >= 6;
                }
                if (!allowedByCorroboration) {
                    continue;
                }
            }
            if (currentVl >= step.vlThreshold()
                    && (step.actionType() == ActionType.SETBACK || state.tryAdvanceEscalation(step.vlThreshold()))) {
                String resolvedCmd = step.command()
                        .replace("%player%", player.name())
                        .replace("%check%", checkConfig.checkId())
                        .replace("%vl%", String.format("%.1f", currentVl));
                StridePunishData punishData = new StridePunishData(
                        player.uuid(),
                        player.name(),
                        player.worldName(),
                        checkConfig.module(),
                        checkConfig.checkId(),
                        step.actionType(),
                        currentVl,
                        resolvedCmd,
                        step.reason()
                );
                if (eventBridge.firePunish(punishData)) {
                    punishmentExecutor.executePunishment(player, punishData);
                }
            }
        }
    }
}
