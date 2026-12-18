package com.stride.anticheat.core.settings;

import org.jetbrains.annotations.Nullable;

/**
 * Immutable audit record captured on every settings mutation, enabling rollback.
 */
public record SettingsAuditEntry(
        long revision,
        long timestampMillis,
        String actorName,
        String actorSource,
        String targetKey,
        @Nullable String worldName,
        String oldValue,
        String newValue,
        StrideSettingsSnapshot previousSnapshot
) {
}
