package com.stride.anticheat.api;

import java.util.UUID;

/**
 * Pure-Java payload describing an escalation punishment action.
 */
public record StridePunishData(
        UUID playerId,
        String playerName,
        String worldName,
        ModuleId module,
        String checkId,
        ActionType actionType,
        double vl,
        String command,
        String reason
) {
}
