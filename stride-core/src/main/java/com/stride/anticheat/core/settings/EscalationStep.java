package com.stride.anticheat.core.settings;

import com.stride.anticheat.api.ActionType;

/**
 * Single escalation rule triggered when a check's violation level reaches {@link #vlThreshold()}.
 */
public record EscalationStep(
        double vlThreshold,
        ActionType actionType,
        String command,
        String reason
) {
    public EscalationStep {
        command = command == null ? "" : command;
        reason = reason == null ? "" : reason;
    }
}
