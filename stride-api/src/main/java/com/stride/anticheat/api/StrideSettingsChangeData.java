package com.stride.anticheat.api;

import org.jetbrains.annotations.Nullable;

/**
 * Pure-Java payload describing a live settings change applied via SettingsService.
 */
public record StrideSettingsChangeData(
        long revision,
        String targetKey,
        @Nullable String worldName,
        String oldValue,
        String newValue,
        String actorName,
        String actorSource
) {
}
