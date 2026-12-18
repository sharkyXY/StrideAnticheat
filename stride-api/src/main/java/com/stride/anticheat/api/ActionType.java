package com.stride.anticheat.api;

/**
 * Escalation action types triggered by violation thresholds.
 */
public enum ActionType {
    ALERT,
    SETBACK,
    KICK,
    BAN_WAVE,
    BAN,
    COMMAND
}
