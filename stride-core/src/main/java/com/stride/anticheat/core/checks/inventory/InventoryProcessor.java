package com.stride.anticheat.core.checks.inventory;

import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.core.physics.MovementState;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.violations.FlagService;

/**
 * Inventory & item-use checks: ChestStealer, InventoryMove, AutoArmor, AutoTotem, AutoPotion, FastEat, FastUse.
 */
public final class InventoryProcessor {
    private final SettingsService settingsService;
    private final FlagService flagService;

    public InventoryProcessor(SettingsService settingsService, FlagService flagService) {
        this.settingsService = settingsService;
        this.flagService = flagService;
    }

    public void onOpenWindowConfirmed(StridePlayer player, int windowId, long nowMillis) {
        if (!isEnabled(player, nowMillis)) return;
        InventoryState st = player.getOrCreateModuleState(ModuleId.INVENTORY, InventoryState::new);
        st.openWindowId = windowId;
        st.windowOpenConfirmedMillis = nowMillis;
        st.fastContainerClicks = 0;
    }

    public void onCloseWindow(StridePlayer player) {
        if (player.getModuleState(ModuleId.INVENTORY) instanceof InventoryState st) {
            st.openWindowId = 0;
            st.fastContainerClicks = 0;
        }
    }

    public void onTotemPopConfirmed(StridePlayer player, long nowMillis) {
        if (!isEnabled(player, nowMillis)) return;
        InventoryState st = player.getOrCreateModuleState(ModuleId.INVENTORY, InventoryState::new);
        st.lastTotemPopConfirmedMillis = nowMillis;
    }

    public void onHotbarSlotChange(StridePlayer player, int newSlot, long nowMillis) {
        if (!isEnabled(player, nowMillis)) return;
        InventoryState st = player.getOrCreateModuleState(ModuleId.INVENTORY, InventoryState::new);
        st.heldSlot = newSlot;
        st.lastHotbarSwitchMillis = nowMillis;
        st.consumeStartMillis = 0L;
    }

    public void onClickWindow(
            StridePlayer player,
            int windowId,
            int slot,
            int button,
            boolean shiftClick,
            long nowMillis
    ) {
        if (!isEnabled(player, nowMillis)) return;
        InventoryState st = player.getOrCreateModuleState(ModuleId.INVENTORY, InventoryState::new);

        // 1. InventoryMove: clicking slots while actively sprinting/jumping/steering
        if (player.getModuleState(ModuleId.MOVEMENT) instanceof MovementState ms) {
            boolean activeSteering = ms.hasPlayerInput && (ms.inputForward || ms.inputBackward || ms.inputLeft || ms.inputRight || ms.inputJump || ms.inputSprint);
            if (ms.sprinting || activeSteering) {
                flagService.flag(player, "inventory.invmove", 1.0, 1.0, "clicked slot " + slot + " while moving/sprinting");
            } else {
                flagService.rewardLegitTick(player, "inventory.invmove");
            }
        }

        // 2. ChestStealer (in external container windowId > 0)
        if (windowId > 0) {
            long sinceOpen = st.windowOpenConfirmedMillis > 0L ? nowMillis - st.windowOpenConfirmedMillis : Long.MAX_VALUE;
            long dt = st.lastContainerClickMillis > 0L ? nowMillis - st.lastContainerClickMillis : Long.MAX_VALUE;
            if (sinceOpen < 45L || dt < 35L) {
                st.fastContainerClicks++;
                if (st.fastContainerClicks >= 4) {
                    flagService.flag(player, "inventory.cheststealer", 1.0, 1.0, "dt=" + dt + "ms sinceOpen=" + sinceOpen + "ms");
                }
            } else {
                st.fastContainerClicks = Math.max(0, st.fastContainerClicks - 1);
                flagService.rewardLegitTick(player, "inventory.cheststealer");
            }
            st.lastContainerClickMillis = nowMillis;
        }

        // 3. AutoArmor (equipping armor slots 5..8 in player inventory windowId == 0)
        if (windowId == 0 && ((slot >= 5 && slot <= 8) || shiftClick)) {
            long dt = st.lastArmorClickMillis > 0L ? nowMillis - st.lastArmorClickMillis : Long.MAX_VALUE;
            if (dt < 45L) {
                st.fastArmorClicks++;
                if (st.fastArmorClicks >= 1) {
                    flagService.flag(player, "inventory.autoarmor", 1.0, 1.0, "fast armor equip dt=" + dt + "ms");
                }
            } else {
                st.fastArmorClicks = 0;
                flagService.rewardLegitTick(player, "inventory.autoarmor");
            }
            st.lastArmorClickMillis = nowMillis;
        }

        // 4. AutoTotem (moving item into offhand slot 45 or hotbar-swap button 40 right after totem pop or while sprinting)
        if (windowId == 0 && (slot == 45 || button == 40)) {
            long sincePop = st.lastTotemPopConfirmedMillis > 0L ? nowMillis - st.lastTotemPopConfirmedMillis : Long.MAX_VALUE;
            boolean movingFast = player.getModuleState(ModuleId.MOVEMENT) instanceof MovementState ms && ms.sprinting;
            if (sincePop < 130L) {
                flagService.flag(player, "inventory.autototem", 1.0, 1.0, "offhand totem refill in " + sincePop + "ms after pop");
            } else if (movingFast) {
                flagService.flag(player, "inventory.autototem", 1.0, 0.75, "offhand slot click while sprinting");
            } else {
                flagService.rewardLegitTick(player, "inventory.autototem");
            }
        }
    }

    public void onUseItem(StridePlayer player, long nowMillis) {
        if (!isEnabled(player, nowMillis)) return;
        InventoryState st = player.getOrCreateModuleState(ModuleId.INVENTORY, InventoryState::new);
        st.recordUse(nowMillis);

        int usesPerSec = st.countUsesInWindow(nowMillis, 1000L);
        if (usesPerSec > 22) {
            flagService.flag(player, "inventory.fastuse", 1.0, 1.0, "useItem/s=" + usesPerSec);
        } else {
            flagService.rewardLegitTick(player, "inventory.fastuse");
        }

        if (st.holdingConsumable) {
            st.consumeStartMillis = nowMillis;
        }

        if (st.holdingSplashPotion) {
            long sinceSwitch = nowMillis - st.lastHotbarSwitchMillis;
            if (sinceSwitch <= 70L && player.pitch() >= 70.0f) {
                st.fastPotionThrows++;
                if (st.fastPotionThrows >= 2) {
                    flagService.flag(player, "inventory.autopotion", 1.0, 1.0, "instant splash throw dt=" + sinceSwitch + "ms pitch=" + player.pitch());
                }
            } else {
                st.fastPotionThrows = 0;
                flagService.rewardLegitTick(player, "inventory.autopotion");
            }
        }
    }

    public void onConsumeFinishConfirmed(StridePlayer player, long nowMillis) {
        if (!isEnabled(player, nowMillis)) return;
        InventoryState st = player.getOrCreateModuleState(ModuleId.INVENTORY, InventoryState::new);
        if (st.consumeStartMillis > 0L) {
            long elapsed = nowMillis - st.consumeStartMillis;
            long minExpectedMs = st.holdingFastFood ? 650L : 1350L;
            if (elapsed < minExpectedMs) {
                flagService.flag(player, "inventory.fasteat", 1.0, 1.0, "consumed in " + elapsed + "ms < " + minExpectedMs + "ms");
            } else {
                flagService.rewardLegitTick(player, "inventory.fasteat");
            }
            st.consumeStartMillis = 0L;
        }
    }

    private boolean isEnabled(StridePlayer player, long nowMillis) {
        StrideSettingsSnapshot snap = settingsService.snapshot();
        return snap.isModuleEnabled(ModuleId.INVENTORY, player.worldName())
                && !player.exemptions().isExempt(snap.exemptions(), nowMillis);
    }
}
