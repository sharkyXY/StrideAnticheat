package com.stride.anticheat.core.replay;

import java.util.List;
import java.util.UUID;

/**
 * Serializable replay recording saved on flag and played back via Packet NPCs.
 */
public record ReplayRecording(
        String replayId,
        UUID playerUuid,
        String playerName,
        String worldName,
        String triggerCheckId,
        long createdMillis,
        List<ReplayFrame> frames
) {
}
