package com.stride.anticheat.core.checks.combat;

import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.core.combat.CombatRaycast;
import com.stride.anticheat.core.combat.CombatState;
import com.stride.anticheat.core.combat.EntityPositionSample;
import com.stride.anticheat.core.combat.EntityTracker;
import com.stride.anticheat.core.combat.TrackedEntity;
import com.stride.anticheat.core.mitigation.MitigationService;
import com.stride.anticheat.core.ml.CombatTelemetryListener;
import com.stride.anticheat.core.physics.CollisionWorld;
import com.stride.anticheat.core.physics.MovementState;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.settings.CheckConfig;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.violations.FlagService;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Lag-compensated combat check processor covering Reach, Hitbox, KillAura, Aim/GCD, TriggerBot,
 * AutoClicker, Criticals, Backtrack, NoSwing, FastBow, CrystalAura, and AnchorAura.
 */
public final class CombatProcessor {
    private static final double STANDING_EYE_HEIGHT = 1.62;
    private static final double SNEAKING_EYE_HEIGHT = 1.27;
    private static final double SWIMMING_EYE_HEIGHT = 0.4;
    private static final double HITBOX_PADDING = 0.08; // 0.03 position compression + floating-point grace

    private final SettingsService settingsService;
    private final FlagService flagService;
    private final MitigationService mitigationService;
    private final CopyOnWriteArrayList<CombatTelemetryListener> telemetryListeners = new CopyOnWriteArrayList<>();

    public CombatProcessor(SettingsService settingsService, FlagService flagService, MitigationService mitigationService) {
        this.settingsService = settingsService;
        this.flagService = flagService;
        this.mitigationService = mitigationService;
    }

    public void addTelemetryListener(CombatTelemetryListener listener) {
        if (listener != null) {
            telemetryListeners.addIfAbsent(listener);
        }
    }

    public void onRotationTick(StridePlayer player, @Nullable EntityTracker tracker, float yaw, float pitch, long nowMillis) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.COMBAT, player.worldName())) {
            return;
        }
        if (player.exemptions().isExempt(snap.exemptions(), nowMillis)) {
            return;
        }
        CombatState st = player.getOrCreateModuleState(ModuleId.COMBAT, CombatState::new);
        st.recordRotation(yaw, pitch);
        if (st.swingPendingForTick && nowMillis - st.lastSwingMillis > 80L) {
            st.swingPendingForTick = false;
        }

        boolean recentlyInCombat = st.lastTargetHitMillis > 0L && (nowMillis - st.lastTargetHitMillis) <= 5000L;

        // Track whether player was already aiming at last target before a potential TriggerBot hit
        if (recentlyInCombat && tracker != null && st.lastTargetEntityId != -1) {
            TrackedEntity target = tracker.get(st.lastTargetEntityId);
            if (target != null) {
                double eyeY = player.y() + currentEyeHeight(player);
                CombatRaycast.lookDirection(yaw, pitch, st.lookScratch);
                double hitDist = CombatRaycast.intersectRayAabb(
                        player.x(), eyeY, player.z(),
                        st.lookScratch[0], st.lookScratch[1], st.lookScratch[2],
                        target.confirmedX() - target.halfWidth() - HITBOX_PADDING,
                        target.confirmedY() - HITBOX_PADDING,
                        target.confirmedZ() - target.halfWidth() - HITBOX_PADDING,
                        target.confirmedX() + target.halfWidth() + HITBOX_PADDING,
                        target.confirmedY() + target.height() + HITBOX_PADDING,
                        target.confirmedZ() + target.halfWidth() + HITBOX_PADDING
                );
                boolean aimingNow = Double.isFinite(hitDist) && hitDist <= st.entityInteractionRange + 0.5;
                if (aimingNow && target.isLiving()) {
                    double fov = CombatRaycast.fovAngleDegrees(
                            player.x(), eyeY, player.z(), yaw, pitch,
                            target.confirmedX(), target.confirmedY() + target.height() * 0.5, target.confirmedZ()
                    );
                    if (fov < 3.0 && st.rotCount > 2) {
                        st.aimLockTicks++;
                        if (st.aimLockTicks >= 15 && Math.abs(st.deltaYaws[(st.rotIndex - 1 + CombatState.ROT_HISTORY) % CombatState.ROT_HISTORY]) > 0.5) {
                            flagCombat(player, "combat.aim", 0.5, 0.5, "aimlock ticks=" + st.aimLockTicks, nowMillis);
                        }
                    } else {
                        st.aimLockTicks = Math.max(0, st.aimLockTicks - 1);
                    }
                } else {
                    st.aimLockTicks = 0;
                }
                st.wasAimingAtLastTarget = aimingNow;
            }
        }

        // GCD & synthetic smoothing evaluation every 4 rotations (only while actively fighting)
        if (recentlyInCombat && st.rotCount >= 16 && (st.rotIndex % 4 == 0)) {
            double gcd = AimAnalyzer.estimatePitchGcd(st, 16);
            st.lastEstimatedGcd = gcd;
            if (gcd > 0.0 && gcd < 0.002) {
                flagCombat(player, "combat.aim", 1.0, 0.75, String.format("non-vanilla GCD=%.6f", gcd), nowMillis);
            } else if (AimAnalyzer.hasUnnaturalConstantSmoothness(st, 16)) {
                flagCombat(player, "combat.aim", 1.0, 0.75, "constant-step linear smoothing", nowMillis);
            } else {
                flagService.rewardLegitTick(player, "combat.aim");
            }
        }
        if (!telemetryListeners.isEmpty() && st.rotCount >= 1) {
            int lastIdx = (st.rotIndex - 1 + CombatState.ROT_HISTORY) % CombatState.ROT_HISTORY;
            float dy = st.deltaYaws[lastIdx];
            float dp = st.deltaPitches[lastIdx];
            for (CombatTelemetryListener listener : telemetryListeners) {
                listener.onRotationTick(player, dy, dp, st.lastEstimatedGcd, st.aimLockTicks, nowMillis);
            }
        }
    }

    public void onArmSwing(StridePlayer player, long nowMillis) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.COMBAT, player.worldName())) {
            return;
        }
        CombatState st = player.getOrCreateModuleState(ModuleId.COMBAT, CombatState::new);
        st.lastSwingMillis = nowMillis;
        st.swingPendingForTick = true;
        if (st.pendingAttackSwingCheck) {
            st.pendingAttackSwingCheck = false;
            flagService.rewardLegitTick(player, "combat.noswing");
        }

        if (st.lastClickMillis > 0L) {
            long interval = nowMillis - st.lastClickMillis;
            if (interval >= 10L && interval <= 500L) {
                st.lastClickIntervalMs = interval;
                st.recordClickInterval(interval);
                if (st.clickCount >= 24 && (st.clickIndex % 4 == 0)) {
                    AutoClickerAnalyzer.Stats stats = AutoClickerAnalyzer.analyze(st);
                    if (stats.suspicious()) {
                        flagCombat(player, "combat.autoclicker", 1.0, 1.0, stats.reason(), nowMillis);
                    } else {
                        flagService.rewardLegitTick(player, "combat.autoclicker");
                    }
                }
            }
        }
        st.lastClickMillis = nowMillis;
    }

    public void onClientTickEnd(StridePlayer player, long nowMillis) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.COMBAT, player.worldName())) {
            return;
        }
        if (player.exemptions().isExempt(snap.exemptions(), nowMillis)) {
            return;
        }
        if (player.getModuleState(ModuleId.COMBAT) instanceof CombatState st
                && st.pendingAttackSwingCheck
                && nowMillis - st.pendingAttackSwingMillis >= 60L) {
            st.pendingAttackSwingCheck = false;
            flagCombat(player, "combat.noswing", 1.0, 1.0,
                    "attack without arm swing (" + (nowMillis - st.lastSwingMillis) + "ms)", nowMillis);
        }
    }

    /**
     * Validates an entity attack packet.
     *
     * @return true if MitigationService silently cancels this hit.
     */
    public boolean onAttackEntity(
            StridePlayer player,
            @Nullable EntityTracker tracker,
            @Nullable CollisionWorld world,
            int targetEntityId,
            long nowNanos,
            long nowMillis
    ) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.COMBAT, player.worldName())) {
            return false;
        }
        if (player.exemptions().isExempt(snap.exemptions(), nowMillis)) {
            return false;
        }
        CombatState st = player.getOrCreateModuleState(ModuleId.COMBAT, CombatState::new);

        // 1. NoSwing (1.8 sends ANIMATION before INTERACT_ENTITY; 1.9–1.21.11 sends INTERACT_ENTITY before ANIMATION)
        if (st.pendingAttackSwingCheck) {
            st.pendingAttackSwingCheck = false;
            flagCombat(player, "combat.noswing", 1.0, 1.0,
                    "attack without arm swing (" + (nowMillis - st.lastSwingMillis) + "ms)", nowMillis);
        }
        if (st.swingPendingForTick || nowMillis - st.lastSwingMillis <= 80L) {
            st.swingPendingForTick = false;
            flagService.rewardLegitTick(player, "combat.noswing");
        } else {
            st.pendingAttackSwingCheck = true;
            st.pendingAttackSwingMillis = nowMillis;
        }

        // 2. Criticals
        if (!player.onGround() && player.getModuleState(ModuleId.MOVEMENT) instanceof MovementState ms) {
            double dy = ms.currentY - ms.lastY;
            if (ms.serverOnGround || (dy >= -0.01 && dy < 0.08 && ms.airTicks <= 1 && !ms.wasInWater && !ms.wasOnClimbable)) {
                flagCombat(player, "combat.criticals", 1.0, 1.0, String.format("dy=%.4f airTicks=%d srvGround=%s", dy, ms.airTicks, ms.serverOnGround), nowMillis);
            } else {
                flagService.rewardLegitTick(player, "combat.criticals");
            }
        }

        if (tracker != null) {
            TrackedEntity target = tracker.get(targetEntityId);
            if (target != null) {
                validateTargetAttack(player, st, snap, world, target, nowNanos, nowMillis);
                if (target.isCrystal()) {
                    validateCrystalAction(player, st, world, target.confirmedX(), target.confirmedY() + 0.5, target.confirmedZ(), nowMillis, "break");
                }
            }
        }

        return mitigationService.shouldCancelHit(player, nowMillis);
    }

    private void validateTargetAttack(
            StridePlayer player,
            CombatState st,
            StrideSettingsSnapshot snap,
            @Nullable CollisionWorld world,
            TrackedEntity target,
            long nowNanos,
            long nowMillis
    ) {
        double eyeX = player.x();
        double eyeY = player.y() + currentEyeHeight(player);
        double eyeZ = player.z();

        double maxReach = resolveMaxReach(snap, player.worldName(), st.entityInteractionRange);
        int sampleCount = target.copyRecentSamples(st.sampleScratch);
        int windowCount = Math.min(sampleCount, 6);

        double bestPointDist = Double.MAX_VALUE;
        double bestRayDist = Double.MAX_VALUE;
        int matchedIndex = -1;

        CombatRaycast.lookDirection(player.yaw(), player.pitch(), st.lookScratch);
        double lx = st.lookScratch[0], ly = st.lookScratch[1], lz = st.lookScratch[2];

        // Also test previous tick's rotation in case Attack arrived before Look in the same tick
        CombatRaycast.lookDirection(st.lastYaw, st.lastPitch, st.lookScratch);
        double prevLx = st.lookScratch[0], prevLy = st.lookScratch[1], prevLz = st.lookScratch[2];

        for (int i = 0; i < windowCount; i++) {
            EntityPositionSample s = st.sampleScratch[i];
            if (s == null) continue;
            double minX = s.x() - s.halfWidth() - HITBOX_PADDING;
            double minY = s.y() - HITBOX_PADDING;
            double minZ = s.z() - s.halfWidth() - HITBOX_PADDING;
            double maxX = s.x() + s.halfWidth() + HITBOX_PADDING;
            double maxY = s.y() + s.height() + HITBOX_PADDING;
            double maxZ = s.z() + s.halfWidth() + HITBOX_PADDING;

            double pDist = CombatRaycast.pointToAabbDistance(eyeX, eyeY, eyeZ, minX, minY, minZ, maxX, maxY, maxZ);
            if (pDist < bestPointDist) {
                bestPointDist = pDist;
            }

            double rDist = CombatRaycast.intersectRayAabb(eyeX, eyeY, eyeZ, lx, ly, lz, minX, minY, minZ, maxX, maxY, maxZ);
            double prevRDist = st.hasRotation
                    ? CombatRaycast.intersectRayAabb(eyeX, eyeY, eyeZ, prevLx, prevLy, prevLz, minX, minY, minZ, maxX, maxY, maxZ)
                    : Double.POSITIVE_INFINITY;
            double minRay = Math.min(rDist, prevRDist);
            if (minRay < bestRayDist) {
                bestRayDist = minRay;
                matchedIndex = i;
            }
        }

        // Reach & Hitbox
        if (bestPointDist > maxReach) {
            flagCombat(player, "combat.reach", 1.0, 1.0, String.format("dist=%.3f > %.3f", bestPointDist, maxReach), nowMillis);
        } else {
            flagService.rewardLegitTick(player, "combat.reach");
            if (bestRayDist > maxReach) {
                flagCombat(player, "combat.hitbox", 1.0, 1.0, "ray missed expanded hitbox at dist=" + String.format("%.3f", bestPointDist), nowMillis);
            } else {
                flagService.rewardLegitTick(player, "combat.hitbox");
            }
        }

        // Backtrack: client stalls transaction pongs to keep target pinned at older sample
        if (sampleCount >= 2 && st.sampleScratch[0] != null && matchedIndex >= 2) {
            EntityPositionSample newest = st.sampleScratch[0];
            EntityPositionSample matched = st.sampleScratch[matchedIndex];
            double newestDist = CombatRaycast.pointToAabbDistance(
                    eyeX, eyeY, eyeZ,
                    newest.x() - newest.halfWidth() - HITBOX_PADDING, newest.y() - HITBOX_PADDING, newest.z() - newest.halfWidth() - HITBOX_PADDING,
                    newest.x() + newest.halfWidth() + HITBOX_PADDING, newest.y() + newest.height() + HITBOX_PADDING, newest.z() + newest.halfWidth() + HITBOX_PADDING
            );
            long oldestTxAge = player.transactions().getOldestPendingAgeMs(nowNanos);
            long smoothedRtt = Math.max(100L, player.transactions().getSmoothedRttMs());
            if (newestDist > maxReach && player.transactions().getPendingCount() >= 4 && oldestTxAge > Math.max(600L, smoothedRtt * 3L)) {
                double shift = Math.hypot(newest.x() - matched.x(), newest.z() - matched.z());
                if (shift > 0.3) {
                    flagCombat(player, "combat.backtrack", 1.0, 1.0, String.format("shift=%.3f oldestTx=%dms", shift, oldestTxAge), nowMillis);
                }
            }
        }

        // KillAura: FOV, Wall LOS, and multi-target switch speed
        double fov = CombatRaycast.fovAngleDegrees(
                eyeX, eyeY, eyeZ, player.yaw(), player.pitch(),
                target.confirmedX(), target.confirmedY() + target.height() * 0.5, target.confirmedZ()
        );
        if (fov > 65.0 && bestPointDist > 1.1) {
            flagCombat(player, "combat.killaura", 1.0, 1.0, String.format("fov=%.1f dist=%.2f", fov, bestPointDist), nowMillis);
        } else if (isCompletelyBehindWall(world, eyeX, eyeY, eyeZ, target)) {
            flagCombat(player, "combat.killaura", 1.0, 1.0, "attack through solid wall", nowMillis);
        } else if (st.lastTargetEntityId != -1 && st.lastTargetEntityId != target.entityId()
                && (nowMillis - st.lastTargetHitMillis) < 100L && fov > 45.0) {
            flagCombat(player, "combat.killaura", 1.0, 0.75, "multi-target switch dt=" + (nowMillis - st.lastTargetHitMillis) + "ms", nowMillis);
        } else {
            flagService.rewardLegitTick(player, "combat.killaura");
        }

        // Aim snap & TriggerBot
        if (st.rotCount >= 2) {
            int lastIdx = (st.rotIndex - 1 + CombatState.ROT_HISTORY) % CombatState.ROT_HISTORY;
            float dy = Math.abs(st.deltaYaws[lastIdx]);
            float dp = Math.abs(st.deltaPitches[lastIdx]);
            if (dy > 45.0f || dp > 35.0f) {
                flagCombat(player, "combat.aim", 1.0, 0.75, String.format("snap dy=%.1f dp=%.1f", dy, dp), nowMillis);
            }
        }
        boolean zeroTickEntry = false;
        if (target.isLiving()) {
            if (!st.wasAimingAtLastTarget && bestRayDist <= maxReach) {
                zeroTickEntry = true;
                st.zeroTickCrosshairHits++;
                if (st.zeroTickCrosshairHits >= 3) {
                    flagCombat(player, "combat.triggerbot", 1.0, 1.0, "0-tick entry hits=" + st.zeroTickCrosshairHits, nowMillis);
                }
            } else if (st.wasAimingAtLastTarget) {
                st.zeroTickCrosshairHits = Math.max(0, st.zeroTickCrosshairHits - 1);
                flagService.rewardLegitTick(player, "combat.triggerbot");
            }
        }

        if (!telemetryListeners.isEmpty()) {
            boolean rayHit = bestRayDist <= maxReach;
            for (CombatTelemetryListener listener : telemetryListeners) {
                listener.onAttack(
                        player,
                        bestPointDist,
                        fov,
                        rayHit,
                        zeroTickEntry,
                        st.lastClickIntervalMs,
                        st.aimLockTicks,
                        st.lastEstimatedGcd,
                        nowMillis
                );
            }
        }

        st.lastTargetEntityId = target.entityId();
        st.lastTargetHitMillis = nowMillis;
    }

    public void onBlockPlacement(
            StridePlayer player,
            @Nullable CollisionWorld world,
            int bx, int by, int bz,
            long nowMillis
    ) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.COMBAT, player.worldName())) {
            return;
        }
        if (player.exemptions().isExempt(snap.exemptions(), nowMillis)) {
            return;
        }
        CombatState st = player.getOrCreateModuleState(ModuleId.COMBAT, CombatState::new);
        double eyeX = player.x();
        double eyeY = player.y() + currentEyeHeight(player);
        double eyeZ = player.z();

        if (st.holdingEndCrystal) {
            validateCrystalAction(player, st, world, bx + 0.5, by + 1.0, bz + 0.5, nowMillis, "place");
        }

        if (st.holdingRespawnAnchor) {
            st.lastAnchorPlaceMillis = nowMillis;
            validateAnchorAction(player, st, world, eyeX, eyeY, eyeZ, bx + 0.5, by + 0.5, bz + 0.5, nowMillis, "place");
        } else if (st.holdingGlowstone) {
            st.lastAnchorChargeMillis = nowMillis;
            validateAnchorAction(player, st, world, eyeX, eyeY, eyeZ, bx + 0.5, by + 0.5, bz + 0.5, nowMillis, "charge");
        } else if (st.lastAnchorChargeMillis > 0L && nowMillis - st.lastAnchorChargeMillis <= 150L) {
            // Detonating anchor right after place + charge
            if (nowMillis - st.lastAnchorPlaceMillis <= 120L) {
                st.fastAnchorChainCount++;
                if (st.fastAnchorChainCount >= 2) {
                    flagCombat(player, "combat.anchoraura", 1.0, 1.0, "macro anchor chain dt=" + (nowMillis - st.lastAnchorPlaceMillis) + "ms", nowMillis);
                }
            }
            validateAnchorAction(player, st, world, eyeX, eyeY, eyeZ, bx + 0.5, by + 0.5, bz + 0.5, nowMillis, "detonate");
        }
    }

    public void onBowRelease(StridePlayer player, long nowMillis) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        if (!snap.isModuleEnabled(ModuleId.COMBAT, player.worldName())) {
            return;
        }
        CombatState st = player.getOrCreateModuleState(ModuleId.COMBAT, CombatState::new);
        if (st.holdingBow && st.bowDrawStartMillis > 0L) {
            long drawMs = nowMillis - st.bowDrawStartMillis;
            if (drawMs < 130L) {
                flagCombat(player, "combat.fastbow", 1.0, 1.0, "bow release in " + drawMs + "ms", nowMillis);
            } else {
                flagService.rewardLegitTick(player, "combat.fastbow");
            }
        }
        st.bowDrawStartMillis = 0L;
    }

    private void validateCrystalAction(
            StridePlayer player,
            CombatState st,
            @Nullable CollisionWorld world,
            double tx, double ty, double tz,
            long nowMillis,
            String phase
    ) {
        st.recordCrystalAction(nowMillis);
        int actionsPerSec = st.countCrystalActionsInWindow(nowMillis, 1000L);
        double eyeY = player.y() + currentEyeHeight(player);
        double fov = CombatRaycast.fovAngleDegrees(player.x(), eyeY, player.z(), player.yaw(), player.pitch(), tx, ty, tz);

        if (actionsPerSec > 16) {
            flagCombat(player, "combat.crystalaura", 1.0, 1.0, phase + " cps=" + actionsPerSec, nowMillis);
        } else if (fov > 75.0) {
            flagCombat(player, "combat.crystalaura", 1.0, 1.0, String.format("%s out-of-FOV %.1f°", phase, fov), nowMillis);
        } else if (CombatRaycast.isLineBlockedByFullSolid(world, player.x(), eyeY, player.z(), tx, ty, tz)) {
            flagCombat(player, "combat.crystalaura", 1.0, 0.75, phase + " through solid wall", nowMillis);
        } else {
            flagService.rewardLegitTick(player, "combat.crystalaura");
        }
    }

    private void validateAnchorAction(
            StridePlayer player,
            CombatState st,
            @Nullable CollisionWorld world,
            double eyeX, double eyeY, double eyeZ,
            double tx, double ty, double tz,
            long nowMillis,
            String phase
    ) {
        double fov = CombatRaycast.fovAngleDegrees(eyeX, eyeY, eyeZ, player.yaw(), player.pitch(), tx, ty, tz);
        if (fov > 75.0) {
            flagCombat(player, "combat.anchoraura", 1.0, 1.0, String.format("%s out-of-FOV %.1f°", phase, fov), nowMillis);
        } else if (CombatRaycast.isLineBlockedByFullSolid(world, eyeX, eyeY, eyeZ, tx, ty, tz)) {
            flagCombat(player, "combat.anchoraura", 1.0, 0.75, phase + " through solid wall", nowMillis);
        } else {
            flagService.rewardLegitTick(player, "combat.anchoraura");
        }
    }

    private static boolean isCompletelyBehindWall(@Nullable CollisionWorld world, double eyeX, double eyeY, double eyeZ, TrackedEntity target) {
        if (world == null) {
            return false;
        }
        double cx = target.confirmedX();
        double cz = target.confirmedZ();
        double minY = target.confirmedY() + 0.1;
        double midY = target.confirmedY() + target.height() * 0.5;
        double topY = target.confirmedY() + Math.max(0.2, target.height() - 0.1);
        return CombatRaycast.isLineBlockedByFullSolid(world, eyeX, eyeY, eyeZ, cx, midY, cz)
                && CombatRaycast.isLineBlockedByFullSolid(world, eyeX, eyeY, eyeZ, cx, topY, cz)
                && CombatRaycast.isLineBlockedByFullSolid(world, eyeX, eyeY, eyeZ, cx, minY, cz);
    }

    private void flagCombat(StridePlayer player, String checkId, double buf, double vl, String details, long nowMillis) {
        if (flagService.flag(player, checkId, buf, vl, details)) {
            mitigationService.addSuspicion(player, vl, nowMillis);
            for (CombatTelemetryListener listener : telemetryListeners) {
                listener.onDeterministicCombatFlag(player, nowMillis);
            }
        }
    }

    private static double currentEyeHeight(StridePlayer player) {
        if (player.getModuleState(ModuleId.MOVEMENT) instanceof MovementState ms) {
            if (ms.gliding) return SWIMMING_EYE_HEIGHT;
            if (ms.sneaking) return SNEAKING_EYE_HEIGHT;
        }
        return STANDING_EYE_HEIGHT;
    }

    private static double resolveMaxReach(StrideSettingsSnapshot snap, String worldName, double attrRange) {
        CheckConfig cfg = snap.effectiveCheck("combat.reach", worldName);
        double base = cfg != null ? cfg.getDoubleParam("max-reach", attrRange) : attrRange;
        return Math.max(attrRange, base) + HITBOX_PADDING;
    }
}
