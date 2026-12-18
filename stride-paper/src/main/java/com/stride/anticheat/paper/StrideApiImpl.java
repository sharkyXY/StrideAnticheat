package com.stride.anticheat.paper;

import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.api.StrideAPI;
import com.stride.anticheat.core.player.PlayerRegistry;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.settings.ActorContext;
import com.stride.anticheat.core.settings.SettingsMutation;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;
import java.util.UUID;

/**
 * Public {@link StrideAPI} implementation backed by {@link SettingsService} and {@link PlayerRegistry}.
 */
public final class StrideApiImpl implements StrideAPI {
    private final String version;
    private final SettingsService settingsService;
    private final PlayerRegistry playerRegistry;

    public StrideApiImpl(String version, SettingsService settingsService, PlayerRegistry playerRegistry) {
        this.version = version;
        this.settingsService = settingsService;
        this.playerRegistry = playerRegistry;
    }

    @Override
    public String getVersion() {
        return version;
    }

    @Override
    public boolean isModuleEnabled(ModuleId module, @Nullable String worldName) {
        return settingsService.snapshot().isModuleEnabled(module, worldName);
    }

    @Override
    public CheckMode getCheckMode(String checkId, @Nullable String worldName) {
        return settingsService.snapshot().effectiveCheckMode(checkId, worldName);
    }

    @Override
    public ToggleOutcome setModuleEnabled(ModuleId module, boolean enabled, @Nullable String worldName, String actor) {
        var res = settingsService.applyMutation(
                new SettingsMutation.SetModuleEnabled(module, enabled, worldName),
                ActorContext.of(actor, "API")
        );
        return new ToggleOutcome(res.success(), res.message(), res.affectedDependents());
    }

    @Override
    public ToggleOutcome setCheckMode(String checkId, CheckMode mode, @Nullable String worldName, String actor) {
        var res = settingsService.applyMutation(
                new SettingsMutation.SetCheckMode(checkId, mode, worldName),
                ActorContext.of(actor, "API")
        );
        return new ToggleOutcome(res.success(), res.message(), res.affectedDependents());
    }

    @Override
    public Optional<PlayerTelemetry> getPlayerTelemetry(UUID playerId) {
        StridePlayer sp = playerRegistry.get(playerId);
        if (sp == null) {
            return Optional.empty();
        }
        StrideSettingsSnapshot snap = settingsService.snapshot();
        long now = System.currentTimeMillis();
        return Optional.of(new PlayerTelemetry(
                sp.uuid(),
                sp.name(),
                sp.worldName(),
                sp.clientBrand(),
                sp.transactions().getSmoothedRttMs(),
                sp.transactions().getLastRttMs(),
                sp.transactions().getJitterMs(),
                sp.transactions().getPendingCount(),
                sp.violations().getTotalVl(snap.checks(), now),
                sp.exemptions().isExempt(snap.exemptions(), now)
        ));
    }

    @Override
    public void reloadSettings(String actor) {
        settingsService.reloadFromStore(ActorContext.of(actor, "API"));
    }
}
