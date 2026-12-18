package com.stride.anticheat.api;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Execution mode for an individual check or module.
 */
public enum CheckMode {
    OFF("off"),
    ALERTS_ONLY("alerts"),
    ALERTS_AND_PUNISH("on");

    private final String token;

    CheckMode(String token) {
        this.token = token;
    }

    public String token() {
        return token;
    }

    public boolean isEnabled() {
        return this != OFF;
    }

    public boolean allowsPunishment() {
        return this == ALERTS_AND_PUNISH;
    }

    @Nullable
    public static CheckMode fromToken(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "off", "false", "disable", "disabled" -> OFF;
            case "alerts", "alert", "alerts_only", "alertsonly", "dry", "test" -> ALERTS_ONLY;
            case "on", "true", "enable", "enabled", "punish", "alerts_and_punish" -> ALERTS_AND_PUNISH;
            default -> null;
        };
    }
}
