package com.stride.anticheat.api;

import java.util.UUID;

/**
 * Pure-Java payload describing a check violation flag.
 */
public record StrideFlagData(
        UUID playerId,
        String playerName,
        String worldName,
        ModuleId module,
        String checkId,
        String checkDisplayName,
        CheckMode checkMode,
        double vl,
        double addedVl,
        double maxVl,
        double buffer,
        long pingMs,
        String details
) {
}
