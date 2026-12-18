package com.stride.anticheat.core.combat;

import com.stride.anticheat.core.player.ModuleState;

/**
 * Per-player combat tracking state (purged immediately when COMBAT module is disabled).
 */
public final class CombatState implements ModuleState {
    public static final int ROT_HISTORY = 40;
    public static final int CLICK_HISTORY = 48;

    // 1.21.4 transaction-synced interaction attributes
    public volatile double entityInteractionRange = 3.0;
    public volatile double blockInteractionRange = 4.5;

    // Held item flags (synced on HeldItemChange / SetSlot / Bukkit bridge)
    public volatile boolean holdingBow;
    public volatile boolean holdingEndCrystal;
    public volatile boolean holdingRespawnAnchor;
    public volatile boolean holdingGlowstone;
    public volatile long bowDrawStartMillis;

    // Swing tracking (NoSwing)
    public volatile long lastSwingMillis;
    public volatile boolean swingPendingForTick;
    public volatile boolean pendingAttackSwingCheck;
    public volatile long pendingAttackSwingMillis;

    // Rotation history ring buffer
    public float lastYaw, lastPitch;
    public boolean hasRotation;
    public final float[] deltaYaws = new float[ROT_HISTORY];
    public final float[] deltaPitches = new float[ROT_HISTORY];
    public int rotIndex;
    public int rotCount;

    // TriggerBot & AimLock tracking
    public boolean wasAimingAtLastTarget;
    public int lastTargetEntityId = -1;
    public long lastTargetHitMillis;
    public int zeroTickCrosshairHits;
    public int aimLockTicks;

    // Click interval ring buffer (ms)
    public long lastClickMillis;
    public final long[] clickIntervals = new long[CLICK_HISTORY];
    public int clickIndex;
    public int clickCount;

    // CrystalAura & AnchorAura tracking
    public final long[] crystalActionTimestamps = new long[24];
    public int crystalActionIdx;
    public int crystalActionCount;
    public long lastAnchorPlaceMillis;
    public long lastAnchorChargeMillis;
    public int fastAnchorChainCount;

    // Reusable sample buffer for lag-compensated Reach/Hitbox checks (zero allocation)
    public final EntityPositionSample[] sampleScratch = new EntityPositionSample[8];
    public final double[] lookScratch = new double[3];

    // Mitigation suspicion score
    public volatile double suspicionScore;
    public volatile long lastSuspicionUpdateMillis;
    public volatile double lastEstimatedGcd = -1.0;
    public volatile long lastClickIntervalMs;

    public void recordRotation(float yaw, float pitch) {
        if (!hasRotation) {
            lastYaw = yaw;
            lastPitch = pitch;
            hasRotation = true;
            return;
        }
        float dy = wrapAngle180(yaw - lastYaw);
        float dp = pitch - lastPitch;
        lastYaw = yaw;
        lastPitch = pitch;
        deltaYaws[rotIndex] = dy;
        deltaPitches[rotIndex] = dp;
        rotIndex = (rotIndex + 1) % ROT_HISTORY;
        if (rotCount < ROT_HISTORY) {
            rotCount++;
        }
    }

    public void recordClickInterval(long intervalMs) {
        clickIntervals[clickIndex] = intervalMs;
        clickIndex = (clickIndex + 1) % CLICK_HISTORY;
        if (clickCount < CLICK_HISTORY) {
            clickCount++;
        }
    }

    public void recordCrystalAction(long nowMillis) {
        crystalActionTimestamps[crystalActionIdx] = nowMillis;
        crystalActionIdx = (crystalActionIdx + 1) % crystalActionTimestamps.length;
        if (crystalActionCount < crystalActionTimestamps.length) {
            crystalActionCount++;
        }
    }

    public int countCrystalActionsInWindow(long nowMillis, long windowMillis) {
        int c = 0;
        for (int i = 0; i < crystalActionCount; i++) {
            if (nowMillis - crystalActionTimestamps[i] <= windowMillis) {
                c++;
            }
        }
        return c;
    }

    public static float wrapAngle180(float angle) {
        float a = angle % 360.0f;
        if (a >= 180.0f) a -= 360.0f;
        if (a < -180.0f) a += 360.0f;
        return a;
    }
}
