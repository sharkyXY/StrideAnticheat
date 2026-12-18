package com.stride.anticheat.core.mitigation;

import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.core.combat.CombatState;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;

import java.util.concurrent.ThreadLocalRandom;

/**
 * Silently dampens combat effectiveness (cancels a fraction of hits or reduces damage/knockback)
 * for players suspected of combat cheats prior to a confirmed ban.
 */
public final class MitigationService {
    private static final double DEFAULT_TRIGGER_SUSPICION = 3.0;
    private static final double DEFAULT_CANCEL_PROBABILITY = 0.35;
    private static final double DEFAULT_DAMAGE_MULTIPLIER = 0.65;

    private final SettingsService settingsService;

    public MitigationService(SettingsService settingsService) {
        this.settingsService = settingsService;
    }

    public void addSuspicion(StridePlayer player, double amount, long nowMillis) {
        CombatState st = player.getOrCreateModuleState(ModuleId.COMBAT, CombatState::new);
        decaySuspicion(st, nowMillis);
        st.suspicionScore = Math.min(20.0, st.suspicionScore + amount);
    }

    public double getSuspicion(StridePlayer player, long nowMillis) {
        if (!(player.getModuleState(ModuleId.COMBAT) instanceof CombatState st)) {
            return 0.0;
        }
        decaySuspicion(st, nowMillis);
        return st.suspicionScore;
    }

    public boolean shouldCancelHit(StridePlayer player, long nowMillis) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.MITIGATION, player.worldName())) {
            return false;
        }
        if (player.exemptions().isExempt(snap.exemptions(), nowMillis)) {
            return false;
        }
        double score = getSuspicion(player, nowMillis);
        if (score < DEFAULT_TRIGGER_SUSPICION) {
            return false;
        }
        double scaledProb = Math.min(0.65, DEFAULT_CANCEL_PROBABILITY + (score - DEFAULT_TRIGGER_SUSPICION) * 0.05);
        return ThreadLocalRandom.current().nextDouble() < scaledProb;
    }

    public double getDamageMultiplier(StridePlayer player, long nowMillis) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.MITIGATION, player.worldName())) {
            return 1.0;
        }
        if (player.exemptions().isExempt(snap.exemptions(), nowMillis)) {
            return 1.0;
        }
        double score = getSuspicion(player, nowMillis);
        if (score < DEFAULT_TRIGGER_SUSPICION) {
            return 1.0;
        }
        return DEFAULT_DAMAGE_MULTIPLIER;
    }

    private static void decaySuspicion(CombatState st, long nowMillis) {
        if (st.lastSuspicionUpdateMillis > 0L && nowMillis > st.lastSuspicionUpdateMillis && st.suspicionScore > 0.0) {
            double elapsedSec = (nowMillis - st.lastSuspicionUpdateMillis) / 1000.0;
            st.suspicionScore = Math.max(0.0, st.suspicionScore - elapsedSec * 0.25);
        }
        st.lastSuspicionUpdateMillis = nowMillis;
    }
}
