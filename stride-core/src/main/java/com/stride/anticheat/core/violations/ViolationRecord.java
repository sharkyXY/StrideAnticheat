package com.stride.anticheat.core.violations;

import java.util.UUID;

/**
 * Persisted violation log entry.
 */
public record ViolationRecord(
        long id,
        long timestampMillis,
        String serverId,
        UUID playerUuid,
        String playerName,
        String worldName,
        String moduleKey,
        String checkId,
        double vl,
        long pingMs,
        String details
) {
}
