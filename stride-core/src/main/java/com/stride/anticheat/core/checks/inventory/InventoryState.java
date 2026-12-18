package com.stride.anticheat.core.checks.inventory;

import com.stride.anticheat.core.player.ModuleState;

/**
 * Per-player inventory and item-use check state (purged when INVENTORY module is disabled).
 */
public final class InventoryState implements ModuleState {
    public volatile int heldSlot;
    public volatile boolean holdingBlock;
    public volatile boolean holdingConsumable;
    public volatile boolean holdingFastFood; // dried kelp = 16 ticks (800ms)
    public volatile boolean holdingSplashPotion;

    // Container / Inventory tracking
    public volatile int openWindowId;
    public volatile long windowOpenConfirmedMillis;
    public long lastContainerClickMillis;
    public int fastContainerClicks;

    // AutoArmor
    public long lastArmorClickMillis;
    public int fastArmorClicks;

    // AutoTotem
    public volatile long lastTotemPopConfirmedMillis;

    // AutoPotion
    public long lastHotbarSwitchMillis;
    public int fastPotionThrows;

    // FastEat / FastUse
    public long consumeStartMillis;
    public final long[] useTimestamps = new long[32];
    public int useIdx;
    public int useCount;

    public void recordUse(long nowMillis) {
        useTimestamps[useIdx] = nowMillis;
        useIdx = (useIdx + 1) % useTimestamps.length;
        if (useCount < useTimestamps.length) {
            useCount++;
        }
    }

    public int countUsesInWindow(long nowMillis, long windowMillis) {
        int c = 0;
        for (int i = 0; i < useCount; i++) {
            if (nowMillis - useTimestamps[i] <= windowMillis) {
                c++;
            }
        }
        return c;
    }
}
