package com.stride.anticheat.core.registry;

import com.stride.anticheat.api.CheckDescriptor;
import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Central registry of all check descriptors across Stride modules.
 */
public final class CheckRegistry {
    private final Map<String, CheckDescriptor> descriptors = new LinkedHashMap<>();

    public void register(CheckDescriptor descriptor) {
        descriptors.put(descriptor.id(), descriptor);
    }

    public void registerDefaults() {
        // Stage 2 active BadPackets checks
        register(new CheckDescriptor(
                "badpackets.invalid_pitch",
                ModuleId.BAD_PACKETS,
                "BadPackets (Invalid Pitch)",
                CheckMode.ALERTS_AND_PUNISH,
                5.0, 1.0, 0.0, 0.05,
                Set.of()
        ));
        register(new CheckDescriptor(
                "badpackets.nan_position",
                ModuleId.BAD_PACKETS,
                "BadPackets (NaN/Infinity)",
                CheckMode.ALERTS_AND_PUNISH,
                3.0, 1.0, 0.0, 0.05,
                Set.of()
        ));
        register(new CheckDescriptor(
                "badpackets.transaction_order",
                ModuleId.BAD_PACKETS,
                "BadPackets (Transaction Order)",
                CheckMode.ALERTS_ONLY,
                10.0, 2.0, 0.25, 0.1,
                Set.of()
        ));
        register(new CheckDescriptor(
                "badpackets.teleport_order",
                ModuleId.BAD_PACKETS,
                "BadPackets (Teleport Order)",
                CheckMode.ALERTS_ONLY,
                10.0, 2.0, 0.25, 0.1,
                Set.of()
        ));
        register(new CheckDescriptor(
                "badpackets.invalid_slot",
                ModuleId.BAD_PACKETS,
                "BadPackets (Invalid Slot)",
                CheckMode.ALERTS_AND_PUNISH,
                8.0, 1.5, 0.25, 0.1,
                Set.of()
        ));
        register(new CheckDescriptor(
                "badpackets.invalid_action",
                ModuleId.BAD_PACKETS,
                "BadPackets (Invalid Action)",
                CheckMode.ALERTS_AND_PUNISH,
                6.0, 1.0, 0.0, 0.1,
                Set.of()
        ));
        register(new CheckDescriptor(
                "badpackets.packet_order",
                ModuleId.BAD_PACKETS,
                "BadPackets (Packet Order)",
                CheckMode.ALERTS_ONLY,
                10.0, 2.0, 0.25, 0.1,
                Set.of()
        ));
        register(new CheckDescriptor(
                "badpackets.client_info",
                ModuleId.BAD_PACKETS,
                "Client Brand / Mods",
                CheckMode.ALERTS_ONLY,
                9999.0, 1.0, 0.0, 0.0,
                Set.of()
        ));

        // Stage 3 Movement checks (prediction-driven, buffered, setback punishment)
        registerMovementCheck("movement.fly", "Movement (Fly)", CheckMode.ALERTS_AND_PUNISH, 10.0, 2.5, 0.35, 0.15);
        registerMovementCheck("movement.elytrafly", "Movement (ElytraFly)", CheckMode.ALERTS_AND_PUNISH, 10.0, 3.0, 0.35, 0.15);
        registerMovementCheck("movement.boatfly", "Movement (BoatFly)", CheckMode.ALERTS_AND_PUNISH, 8.0, 2.0, 0.35, 0.15);
        registerMovementCheck("movement.entityfly", "Movement (EntityFly)", CheckMode.ALERTS_AND_PUNISH, 8.0, 2.5, 0.35, 0.15);
        registerMovementCheck("movement.entityspeed", "Movement (EntitySpeed)", CheckMode.ALERTS_AND_PUNISH, 12.0, 3.0, 0.35, 0.15);
        registerMovementCheck("movement.speed", "Movement (Speed)", CheckMode.ALERTS_AND_PUNISH, 14.0, 4.0, 0.4, 0.15);
        registerMovementCheck("movement.strafe", "Movement (Strafe)", CheckMode.ALERTS_AND_PUNISH, 12.0, 3.0, 0.4, 0.15);
        registerMovementCheck("movement.omnisprint", "Movement (OmniSprint)", CheckMode.ALERTS_ONLY, 10.0, 3.0, 0.5, 0.2);
        registerMovementCheck("movement.highjump", "Movement (HighJump)", CheckMode.ALERTS_AND_PUNISH, 8.0, 1.5, 0.25, 0.15);
        registerMovementCheck("movement.longjump", "Movement (LongJump)", CheckMode.ALERTS_AND_PUNISH, 10.0, 2.0, 0.3, 0.15);
        registerMovementCheck("movement.airjump", "Movement (AirJump)", CheckMode.ALERTS_AND_PUNISH, 8.0, 1.5, 0.25, 0.15);
        registerMovementCheck("movement.spider", "Movement (Spider)", CheckMode.ALERTS_AND_PUNISH, 10.0, 2.0, 0.3, 0.15);
        registerMovementCheck("movement.step", "Movement (Step)", CheckMode.ALERTS_AND_PUNISH, 8.0, 1.5, 0.25, 0.15);
        registerMovementCheck("movement.jesus", "Movement (Jesus)", CheckMode.ALERTS_AND_PUNISH, 10.0, 2.5, 0.35, 0.15);
        registerMovementCheck("movement.nofall", "Movement (NoFall)", CheckMode.ALERTS_AND_PUNISH, 10.0, 2.5, 0.35, 0.15);
        registerMovementCheck("movement.noslow", "Movement (NoSlow)", CheckMode.ALERTS_AND_PUNISH, 10.0, 2.5, 0.4, 0.15);
        registerMovementCheck("movement.noweb", "Movement (NoWeb)", CheckMode.ALERTS_AND_PUNISH, 8.0, 2.0, 0.3, 0.15);
        registerMovementCheck("movement.fastladder", "Movement (FastLadder)", CheckMode.ALERTS_AND_PUNISH, 10.0, 2.5, 0.35, 0.15);
        registerMovementCheck("movement.phase", "Movement (Phase)", CheckMode.ALERTS_AND_PUNISH, 8.0, 2.0, 0.25, 0.15);
        registerMovementCheck("movement.velocity", "Movement (Velocity/AntiKB)", CheckMode.ALERTS_AND_PUNISH, 12.0, 2.5, 0.35, 0.15);
        registerMovementCheck("movement.timer", "Movement (Timer)", CheckMode.ALERTS_AND_PUNISH, 12.0, 4.0, 0.5, 0.2);
        registerMovementCheck("movement.blink", "Movement (Blink)", CheckMode.ALERTS_ONLY, 10.0, 2.0, 0.3, 0.15);
        registerMovementCheck("movement.fakelag", "Movement (FakeLag)", CheckMode.ALERTS_ONLY, 10.0, 2.5, 0.3, 0.15);

        // Stage 4 Combat checks
        registerCombatCheck("combat.reach", "Combat (Reach)", CheckMode.ALERTS_AND_PUNISH, 10.0, 2.5, 0.35, 0.15);
        registerCombatCheck("combat.hitbox", "Combat (Hitbox)", CheckMode.ALERTS_AND_PUNISH, 12.0, 3.0, 0.4, 0.15);
        registerCombatCheck("combat.killaura", "Combat (KillAura)", CheckMode.ALERTS_AND_PUNISH, 12.0, 2.5, 0.35, 0.15);
        registerCombatCheck("combat.aim", "Combat (Aim/GCD)", CheckMode.ALERTS_ONLY, 14.0, 3.5, 0.4, 0.15);
        registerCombatCheck("combat.triggerbot", "Combat (TriggerBot)", CheckMode.ALERTS_ONLY, 12.0, 3.0, 0.4, 0.15);
        registerCombatCheck("combat.autoclicker", "Combat (AutoClicker)", CheckMode.ALERTS_ONLY, 12.0, 3.0, 0.4, 0.15);
        registerCombatCheck("combat.criticals", "Combat (Criticals)", CheckMode.ALERTS_AND_PUNISH, 10.0, 2.5, 0.35, 0.15);
        registerCombatCheck("combat.backtrack", "Combat (Backtrack)", CheckMode.ALERTS_ONLY, 10.0, 2.5, 0.35, 0.15);
        registerCombatCheck("combat.noswing", "Combat (NoSwing)", CheckMode.ALERTS_AND_PUNISH, 8.0, 2.0, 0.3, 0.15);
        registerCombatCheck("combat.fastbow", "Combat (FastBow)", CheckMode.ALERTS_AND_PUNISH, 8.0, 2.0, 0.3, 0.15);
        registerCombatCheck("combat.crystalaura", "Combat (CrystalAura)", CheckMode.ALERTS_ONLY, 12.0, 3.0, 0.4, 0.15);
        registerCombatCheck("combat.anchoraura", "Combat (AnchorAura)", CheckMode.ALERTS_ONLY, 12.0, 3.0, 0.4, 0.15);

        // Stage 5 World checks
        registerWorldCheck("world.fastbreak", "World (FastBreak)", CheckMode.ALERTS_AND_PUNISH, 10.0, 2.5, 0.35, 0.15);
        registerWorldCheck("world.fastplace", "World (FastPlace)", CheckMode.ALERTS_AND_PUNISH, 10.0, 2.5, 0.35, 0.15);
        registerWorldCheck("world.nuker", "World (Nuker)", CheckMode.ALERTS_AND_PUNISH, 8.0, 2.0, 0.3, 0.15);
        registerWorldCheck("world.scaffold", "World (Scaffold)", CheckMode.ALERTS_AND_PUNISH, 12.0, 3.0, 0.4, 0.15);
        registerWorldCheck("world.tower", "World (Tower)", CheckMode.ALERTS_AND_PUNISH, 10.0, 2.5, 0.35, 0.15);
        registerWorldCheck("world.airplace", "World (AirPlace)", CheckMode.ALERTS_AND_PUNISH, 10.0, 2.5, 0.35, 0.15);
        registerWorldCheck("world.ghosthand", "World (GhostHand)", CheckMode.ALERTS_ONLY, 10.0, 2.5, 0.35, 0.15);

        // Stage 5 Inventory checks
        registerInventoryCheck("inventory.cheststealer", "Inventory (ChestStealer)", CheckMode.ALERTS_AND_PUNISH, 10.0, 2.5, 0.35, 0.15);
        registerInventoryCheck("inventory.invmove", "Inventory (InventoryMove)", CheckMode.ALERTS_ONLY, 12.0, 3.0, 0.4, 0.15);
        registerInventoryCheck("inventory.autoarmor", "Inventory (AutoArmor)", CheckMode.ALERTS_AND_PUNISH, 10.0, 2.5, 0.35, 0.15);
        registerInventoryCheck("inventory.autototem", "Inventory (AutoTotem)", CheckMode.ALERTS_ONLY, 10.0, 2.0, 0.3, 0.15);
        registerInventoryCheck("inventory.autopotion", "Inventory (AutoPotion)", CheckMode.ALERTS_ONLY, 10.0, 2.0, 0.3, 0.15);
        registerInventoryCheck("inventory.fasteat", "Inventory (FastEat)", CheckMode.ALERTS_AND_PUNISH, 8.0, 2.0, 0.3, 0.15);
        registerInventoryCheck("inventory.fastuse", "Inventory (FastUse)", CheckMode.ALERTS_AND_PUNISH, 10.0, 2.5, 0.35, 0.15);

        // Stage 6 Anti-Xray, Anti-ESP, Anti-Freecam (never auto-ban; alerts only)
        register(new CheckDescriptor("antixray.honeypot", ModuleId.ANTI_XRAY, "Anti-Xray (Honeypot)", CheckMode.ALERTS_ONLY, 10.0, 1.0, 0.0, 0.02, Set.of()));
        register(new CheckDescriptor("antixray.heuristic", ModuleId.ANTI_XRAY, "Anti-Xray (Heuristics)", CheckMode.ALERTS_ONLY, 10.0, 1.0, 0.0, 0.02, Set.of()));
        register(new CheckDescriptor("antiesp.occlusion", ModuleId.ANTI_ESP, "Anti-ESP (Occlusion & Strip)", CheckMode.ALERTS_ONLY, 10.0, 1.0, 0.0, 0.0, Set.of()));
        register(new CheckDescriptor("antifreecam.enclosed_rooms", ModuleId.ANTI_FREECAM, "Anti-Freecam (Enclosed Rooms)", CheckMode.ALERTS_ONLY, 10.0, 1.0, 0.0, 0.0, Set.of(ModuleId.ANTI_ESP, ModuleId.ANTI_XRAY)));
        register(new CheckDescriptor("antifreecam.interaction", ModuleId.ANTI_FREECAM, "Anti-Freecam (Out-of-LOS)", CheckMode.ALERTS_ONLY, 10.0, 2.0, 0.3, 0.1, Set.of(ModuleId.ANTI_ESP, ModuleId.ANTI_XRAY)));
        register(new CheckDescriptor("antifreecam.input_desync", ModuleId.ANTI_FREECAM, "Anti-Freecam (Input Desync)", CheckMode.ALERTS_ONLY, 10.0, 2.0, 0.3, 0.1, Set.of()));

        // Stage 7 ExploitGuard checks (crash/flood protection)
        registerExploitCheck("exploitguard.packet_flood", "ExploitGuard (Packet Flood)", 4.0);
        registerExploitCheck("exploitguard.tab_complete", "ExploitGuard (TabComplete)", 4.0);
        registerExploitCheck("exploitguard.book_nbt", "ExploitGuard (Book/NBT)", 3.0);
        registerExploitCheck("exploitguard.sign_exploit", "ExploitGuard (Sign Exploit)", 3.0);
        registerExploitCheck("exploitguard.creative_nbt", "ExploitGuard (Creative NBT)", 3.0);
        registerExploitCheck("exploitguard.chunk_crash", "ExploitGuard (FarChunk/Crash)", 4.0);

        // Stage 8 ML check (never bans alone; alerts-only by default, reinforces deterministic combat checks)
        register(new CheckDescriptor("ml.combat_assist", ModuleId.ML, "ML (Combat Assist)", CheckMode.ALERTS_ONLY, 20.0, 2.0, 0.2, 0.1, Set.of()));
    }

    private void registerExploitCheck(String id, String displayName, double maxVl) {
        register(new CheckDescriptor(id, ModuleId.EXPLOIT_GUARD, displayName, CheckMode.ALERTS_AND_PUNISH, maxVl, 1.0, 0.25, 0.2, Set.of()));
    }

    private void registerWorldCheck(
            String id, String displayName, CheckMode defaultMode,
            double maxVl, double bufferThreshold, double bufferDecay, double vlDecayPerSec
    ) {
        register(new CheckDescriptor(id, ModuleId.WORLD, displayName, defaultMode, maxVl, bufferThreshold, bufferDecay, vlDecayPerSec, Set.of()));
    }

    private void registerInventoryCheck(
            String id, String displayName, CheckMode defaultMode,
            double maxVl, double bufferThreshold, double bufferDecay, double vlDecayPerSec
    ) {
        register(new CheckDescriptor(id, ModuleId.INVENTORY, displayName, defaultMode, maxVl, bufferThreshold, bufferDecay, vlDecayPerSec, Set.of()));
    }

    private void registerMovementCheck(
            String id, String displayName, CheckMode defaultMode,
            double maxVl, double bufferThreshold, double bufferDecay, double vlDecayPerSec
    ) {
        register(new CheckDescriptor(id, ModuleId.MOVEMENT, displayName, defaultMode, maxVl, bufferThreshold, bufferDecay, vlDecayPerSec, Set.of()));
    }

    private void registerCombatCheck(
            String id, String displayName, CheckMode defaultMode,
            double maxVl, double bufferThreshold, double bufferDecay, double vlDecayPerSec
    ) {
        register(new CheckDescriptor(id, ModuleId.COMBAT, displayName, defaultMode, maxVl, bufferThreshold, bufferDecay, vlDecayPerSec, Set.of()));
    }

    @Nullable
    public CheckDescriptor get(String checkId) {
        return descriptors.get(checkId);
    }

    public Collection<CheckDescriptor> all() {
        return Collections.unmodifiableCollection(descriptors.values());
    }

    public List<CheckDescriptor> byModule(ModuleId module) {
        return descriptors.values().stream()
                .filter(d -> d.module() == module)
                .toList();
    }
}
