package com.stride.anticheat.api;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Public API for external plugins integrating with Stride Anticheat.
 */
public interface StrideAPI {
    String getVersion();

    boolean isModuleEnabled(ModuleId module, @Nullable String worldName);

    CheckMode getCheckMode(String checkId, @Nullable String worldName);

    ToggleOutcome setModuleEnabled(ModuleId module, boolean enabled, @Nullable String worldName, String actor);

    ToggleOutcome setCheckMode(String checkId, CheckMode mode, @Nullable String worldName, String actor);

    Optional<PlayerTelemetry> getPlayerTelemetry(UUID playerId);

    void reloadSettings(String actor);

    record ToggleOutcome(
            boolean success,
            String message,
            List<ModuleId> affectedDependents
    ) {
    }

    record PlayerTelemetry(
            UUID playerId,
            String playerName,
            String worldName,
            String clientBrand,
            long smoothedPingMs,
            long lastPingMs,
            double jitterMs,
            int pendingTransactions,
            double totalVl,
            boolean exempt
    ) {
    }
}
