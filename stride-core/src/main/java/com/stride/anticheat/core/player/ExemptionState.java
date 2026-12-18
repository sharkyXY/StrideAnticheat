package com.stride.anticheat.core.player;

import com.stride.anticheat.core.settings.StrideSettingsSnapshot;

/**
 * Thread-safe exemption tracking for creative/spectator, flight, bypass permission, and grace windows.
 */
public final class ExemptionState {
    private volatile boolean creative;
    private volatile boolean spectator;
    private volatile boolean allowFlight;
    private volatile boolean bypassPermission;
    private volatile long joinTimestampMillis;
    private volatile long lastTeleportTimestampMillis;

    public void setCreative(boolean creative) {
        this.creative = creative;
    }

    public void setSpectator(boolean spectator) {
        this.spectator = spectator;
    }

    public void setAllowFlight(boolean allowFlight) {
        this.allowFlight = allowFlight;
    }

    public void setBypassPermission(boolean bypassPermission) {
        this.bypassPermission = bypassPermission;
    }

    public void markJoined(long nowMillis) {
        this.joinTimestampMillis = nowMillis;
    }

    public void markTeleported(long nowMillis) {
        this.lastTeleportTimestampMillis = nowMillis;
    }

    public boolean isBypassPermission() {
        return bypassPermission;
    }

    public boolean isCreative() {
        return creative;
    }

    public boolean isSpectator() {
        return spectator;
    }

    public boolean isAllowFlight() {
        return allowFlight;
    }

    public boolean isExempt(StrideSettingsSnapshot.ExemptionConfig cfg, long nowMillis) {
        if (bypassPermission) {
            return true;
        }
        if (cfg.exemptCreative() && creative) {
            return true;
        }
        if (cfg.exemptSpectator() && spectator) {
            return true;
        }
        if (cfg.exemptAllowFlight() && allowFlight) {
            return true;
        }
        if (nowMillis - joinTimestampMillis < cfg.joinGraceMillis()) {
            return true;
        }
        return nowMillis - lastTeleportTimestampMillis < cfg.teleportGraceMillis();
    }
}
