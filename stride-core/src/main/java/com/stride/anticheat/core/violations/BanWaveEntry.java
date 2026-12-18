package com.stride.anticheat.core.violations;

import java.util.UUID;

/**
 * Persistent queued ban entry awaiting execution in the next ban wave (or cancelled beforehand).
 */
public record BanWaveEntry(
        long id,
        long createdMillis,
        String serverId,
        UUID playerUuid,
        String playerName,
        String checkId,
        String reason,
        String command,
        String status
) {
}
