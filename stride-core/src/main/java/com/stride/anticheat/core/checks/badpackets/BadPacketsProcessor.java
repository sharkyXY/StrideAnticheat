package com.stride.anticheat.core.checks.badpackets;

import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.core.player.ModuleState;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.violations.FlagService;

/**
 * Validates packet invariants, bounds, and vanilla protocol ordering.
 */
public final class BadPacketsProcessor {
    public static final class BadPacketsState implements ModuleState {
        public int lastHeldSlot = -1;
        public boolean diggingActive;
        public int activeDigX, activeDigY, activeDigZ;
    }

    private final SettingsService settingsService;
    private final FlagService flagService;

    public BadPacketsProcessor(SettingsService settingsService, FlagService flagService) {
        this.settingsService = settingsService;
        this.flagService = flagService;
    }

    public boolean checkFlyingBounds(
            StridePlayer player,
            double x, double y, double z,
            float yaw, float pitch,
            boolean hasPos, boolean hasRot
    ) {
        if (!isEnabled(player)) return false;

        if (hasPos && (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z))) {
            flagService.flag(player, "badpackets.nan_position", 1.0, 1.0, "non-finite position");
            return true;
        }
        if (hasRot) {
            if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) {
                flagService.flag(player, "badpackets.nan_position", 1.0, 1.0, "non-finite rotation");
                return true;
            }
            if (Math.abs(pitch) > 90.0f) {
                flagService.flag(player, "badpackets.invalid_pitch", 1.0, 1.0, "pitch=" + pitch);
                return true;
            }
        }
        if (player.isAwaitingTeleportConfirm() && hasPos && !hasRot) {
            flagService.flag(player, "badpackets.teleport_order", 1.0, 0.5, "position packet before teleport confirm");
        }
        return false;
    }

    public boolean checkHeldSlot(StridePlayer player, int slot) {
        if (!isEnabled(player)) return false;
        if (slot < 0 || slot > 8) {
            flagService.flag(player, "badpackets.invalid_slot", 1.0, 1.0, "slot=" + slot);
            return true;
        }
        BadPacketsState st = player.getOrCreateModuleState(ModuleId.BAD_PACKETS, BadPacketsState::new);
        if (st.lastHeldSlot == slot) {
            flagService.flag(player, "badpackets.invalid_slot", 1.0, 0.5, "duplicate held slot=" + slot);
            return false;
        }
        st.lastHeldSlot = slot;
        flagService.rewardLegitTick(player, "badpackets.invalid_slot");
        return false;
    }

    public boolean checkSelfAttack(StridePlayer player, int selfEntityId, int targetEntityId) {
        if (!isEnabled(player)) return false;
        if (selfEntityId > 0 && targetEntityId == selfEntityId) {
            flagService.flag(player, "badpackets.invalid_action", 1.0, 1.0, "self-attack entityId=" + targetEntityId);
            return true;
        }
        return false;
    }

    public boolean checkSpoofedFlightAbility(StridePlayer player, boolean clientClaimsFlying) {
        if (!isEnabled(player)) return false;
        if (clientClaimsFlying && !player.exemptions().isAllowFlight() && !player.exemptions().isCreative() && !player.exemptions().isSpectator()) {
            flagService.flag(player, "badpackets.invalid_action", 1.0, 1.0, "flying ability packet without allowFlight");
            return true;
        }
        return false;
    }

    public boolean checkClickWindowBounds(StridePlayer player, int slot, int button) {
        if (!isEnabled(player)) return false;
        // -999 is valid outside-window drop slot in vanilla; anything < -1 (except -999) or > 256 is invalid
        if ((slot < -1 && slot != -999) || slot > 256 || button < 0 || button > 40) {
            flagService.flag(player, "badpackets.invalid_action", 1.0, 1.0, "invalid click slot=" + slot + " btn=" + button);
            return true;
        }
        return false;
    }

    public void onStartDig(StridePlayer player, int x, int y, int z) {
        if (!isEnabled(player)) return;
        BadPacketsState st = player.getOrCreateModuleState(ModuleId.BAD_PACKETS, BadPacketsState::new);
        st.diggingActive = true;
        st.activeDigX = x;
        st.activeDigY = y;
        st.activeDigZ = z;
    }

    public void onAbortOrFinishDig(StridePlayer player, int x, int y, int z, boolean finish) {
        if (!isEnabled(player)) return;
        BadPacketsState st = player.getOrCreateModuleState(ModuleId.BAD_PACKETS, BadPacketsState::new);
        if (finish && st.diggingActive && (st.activeDigX != x || st.activeDigY != y || st.activeDigZ != z)) {
            flagService.flag(player, "badpackets.packet_order", 1.0, 0.75, "finish dig mismatch vs start dig");
        } else {
            flagService.rewardLegitTick(player, "badpackets.packet_order");
        }
        st.diggingActive = false;
    }

    private boolean isEnabled(StridePlayer player) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        return snap.isModuleEnabled(ModuleId.BAD_PACKETS, player.worldName());
    }
}
