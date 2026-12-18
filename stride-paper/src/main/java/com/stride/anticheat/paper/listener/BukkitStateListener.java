package com.stride.anticheat.paper.listener;

import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.core.checks.inventory.InventoryState;
import com.stride.anticheat.core.combat.CombatState;
import com.stride.anticheat.core.exploit.BotGuardService;
import com.stride.anticheat.core.mitigation.MitigationService;
import com.stride.anticheat.core.ml.DatasetRecorder;
import com.stride.anticheat.paper.replay.PacketNpcReplayPlayer;
import com.stride.anticheat.core.physics.MovementState;
import com.stride.anticheat.core.player.PlayerRegistry;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.paper.packet.StridePacketListener;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRiptideEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.event.vehicle.VehicleExitEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Synchronizes Bukkit player lifecycle, world context, held combat items, mitigation scaling, and exemptions.
 */
public final class BukkitStateListener implements Listener {
    private final PlayerRegistry playerRegistry;
    private final MitigationService mitigationService;
    private final BotGuardService botGuardService;
    private final DatasetRecorder datasetRecorder;
    private final PacketNpcReplayPlayer replayPlayer;

    public BukkitStateListener(
            PlayerRegistry playerRegistry,
            MitigationService mitigationService,
            BotGuardService botGuardService,
            DatasetRecorder datasetRecorder,
            PacketNpcReplayPlayer replayPlayer
    ) {
        this.playerRegistry = playerRegistry;
        this.mitigationService = mitigationService;
        this.botGuardService = botGuardService;
        this.datasetRecorder = datasetRecorder;
        this.replayPlayer = replayPlayer;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        String ip = event.getAddress() != null ? event.getAddress().getHostAddress() : "";
        BotGuardService.JoinDecision decision = botGuardService.evaluateLogin(
                event.getUniqueId(),
                ip,
                System.currentTimeMillis()
        );
        if (!decision.allowed()) {
            event.disallow(
                    AsyncPlayerPreLoginEvent.Result.KICK_OTHER,
                    Component.text(decision.kickReason(), NamedTextColor.RED)
            );
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        StridePlayer sp = playerRegistry.getOrCreate(
                p.getUniqueId(),
                p.getName(),
                769,
                p.getWorld().getName(),
                txId -> StridePacketListener.sendPingToOnlinePlayer(p.getUniqueId(), txId)
        );
        sp.setWorldName(p.getWorld().getName());
        sp.exemptions().markJoined(System.currentTimeMillis());
        sp.exemptions().setBypassPermission(p.hasPermission("ac.bypass"));
        sp.exemptions().setAllowFlight(p.getAllowFlight());
        sp.exemptions().setCreative(p.getGameMode() == GameMode.CREATIVE);
        sp.exemptions().setSpectator(p.getGameMode() == GameMode.SPECTATOR);
        if (p.hasPermission("ac.alerts")) {
            sp.setAlertsEnabled(true);
        }
        if (p.isInsideVehicle() && p.getVehicle() != null) {
            MovementState st = sp.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
            st.vehicleKind = classifyBukkitVehicle(p.getVehicle().getType().name());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        if (datasetRecorder != null) {
            datasetRecorder.stopRecording(event.getPlayer().getUniqueId());
        }
        if (replayPlayer != null) {
            replayPlayer.stopReplay(event.getPlayer().getUniqueId());
        }
        playerRegistry.remove(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        StridePlayer sp = playerRegistry.get(event.getPlayer().getUniqueId());
        if (sp != null) {
            sp.setWorldName(event.getPlayer().getWorld().getName());
            sp.exemptions().markTeleported(System.currentTimeMillis());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGameModeChange(PlayerGameModeChangeEvent event) {
        StridePlayer sp = playerRegistry.get(event.getPlayer().getUniqueId());
        if (sp != null) {
            sp.exemptions().setCreative(event.getNewGameMode() == GameMode.CREATIVE);
            sp.exemptions().setSpectator(event.getNewGameMode() == GameMode.SPECTATOR);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onToggleFlight(PlayerToggleFlightEvent event) {
        StridePlayer sp = playerRegistry.get(event.getPlayer().getUniqueId());
        if (sp != null) {
            sp.exemptions().setAllowFlight(event.getPlayer().getAllowFlight());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        StridePlayer sp = playerRegistry.get(event.getPlayer().getUniqueId());
        if (sp != null) {
            long now = System.currentTimeMillis();
            if (!sp.isExpectedSetbackWindow(now)) {
                sp.exemptions().markTeleported(now);
            }
            if (event.getTo() != null && event.getTo().getWorld() != null) {
                sp.setWorldName(event.getTo().getWorld().getName());
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleEnter(VehicleEnterEvent event) {
        if (event.getEntered() instanceof Player p) {
            StridePlayer sp = playerRegistry.get(p.getUniqueId());
            if (sp != null) {
                MovementState st = sp.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
                st.vehicleKind = classifyBukkitVehicle(event.getVehicle().getType().name());
                st.vehicleAirTicks = 0;
                st.vehicleVelX = 0.0;
                st.vehicleVelY = 0.0;
                st.vehicleVelZ = 0.0;
                Location vLoc = event.getVehicle().getLocation();
                st.setPosition(vLoc.getX(), vLoc.getY(), vLoc.getZ(), vLoc.getYaw(), vLoc.getPitch(), event.getVehicle().isOnGround());
                if (event.getVehicle().isOnGround() || event.getVehicle().isInWater()) {
                    st.markSafePosition(vLoc.getX(), vLoc.getY(), vLoc.getZ(), vLoc.getYaw(), vLoc.getPitch());
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleExit(VehicleExitEvent event) {
        if (event.getExited() instanceof Player p) {
            StridePlayer sp = playerRegistry.get(p.getUniqueId());
            if (sp != null && sp.getModuleState(ModuleId.MOVEMENT) instanceof MovementState st) {
                st.vehicleKind = MovementState.VehicleKind.NONE;
                st.vehicleAirTicks = 0;
                st.vehicleVelX = 0.0;
                st.vehicleVelY = 0.0;
                st.vehicleVelZ = 0.0;
                st.wasExemptLastTick = true;
            }
        }
    }

    private static MovementState.VehicleKind classifyBukkitVehicle(String typeName) {
        String lower = typeName.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("boat") || lower.contains("raft")) {
            return MovementState.VehicleKind.BOAT;
        }
        if (lower.contains("horse") || lower.contains("donkey") || lower.contains("mule")
                || lower.contains("camel") || lower.contains("strider") || lower.equals("pig")) {
            return MovementState.VehicleKind.HORSE;
        }
        return MovementState.VehicleKind.NONE;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onToggleGlide(EntityToggleGlideEvent event) {
        if (event.getEntity() instanceof Player p) {
            StridePlayer sp = playerRegistry.get(p.getUniqueId());
            if (sp != null && sp.getModuleState(ModuleId.MOVEMENT) instanceof MovementState st) {
                st.gliding = event.isGliding();
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRiptide(PlayerRiptideEvent event) {
        StridePlayer sp = playerRegistry.get(event.getPlayer().getUniqueId());
        if (sp != null && sp.getModuleState(ModuleId.MOVEMENT) instanceof MovementState st) {
            int lvl = event.getItem().getEnchantmentLevel(Enchantment.RIPTIDE);
            st.riptideLevel = Math.max(1, lvl);
            st.riptideTicks = 20;
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onFireworkBoost(PlayerInteractEvent event) {
        Player p = event.getPlayer();
        StridePlayer sp = playerRegistry.get(p.getUniqueId());
        if (sp == null) {
            return;
        }
        syncHeldItems(sp, p.getInventory().getItemInMainHand(), p.getInventory().getItemInOffHand());
        if (p.isGliding() && event.getItem() != null && event.getItem().getType() == Material.FIREWORK_ROCKET) {
            if (sp.getModuleState(ModuleId.MOVEMENT) instanceof MovementState st) {
                st.fireworkBoostTicks = 40;
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemHeld(PlayerItemHeldEvent event) {
        Player p = event.getPlayer();
        StridePlayer sp = playerRegistry.get(p.getUniqueId());
        if (sp != null) {
            syncHeldItems(sp, p.getInventory().getItem(event.getNewSlot()), p.getInventory().getItemInOffHand());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        StridePlayer sp = playerRegistry.get(event.getPlayer().getUniqueId());
        if (sp != null) {
            syncHeldItems(sp, event.getMainHandItem(), event.getOffHandItem());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onAsyncChat(AsyncChatEvent event) {
        if (botGuardService.isAwaitingFirstJoinVerification(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(
                    Component.text("[Stride] Verifying client connection before chat is enabled.", NamedTextColor.YELLOW)
            );
        }
    }

    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommandPreprocess(PlayerCommandPreprocessEvent event) {
        if (botGuardService.isAwaitingFirstJoinVerification(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
            event.getPlayer().sendMessage(
                    Component.text("[Stride] Verifying client connection before commands are enabled.", NamedTextColor.YELLOW)
            );
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player attacker) {
            StridePlayer sp = playerRegistry.get(attacker.getUniqueId());
            if (sp != null) {
                double mult = mitigationService.getDamageMultiplier(sp, System.currentTimeMillis());
                if (mult < 1.0) {
                    event.setDamage(event.getDamage() * mult);
                }
            }
        }
    }

    private static void syncHeldItems(StridePlayer sp, ItemStack main, ItemStack off) {
        Material m1 = main != null ? main.getType() : Material.AIR;
        Material m2 = off != null ? off.getType() : Material.AIR;

        if (sp.getModuleState(ModuleId.COMBAT) instanceof CombatState cst) {
            cst.holdingBow = m1 == Material.BOW || m2 == Material.BOW;
            cst.holdingEndCrystal = m1 == Material.END_CRYSTAL || m2 == Material.END_CRYSTAL;
            cst.holdingRespawnAnchor = m1 == Material.RESPAWN_ANCHOR || m2 == Material.RESPAWN_ANCHOR;
            cst.holdingGlowstone = m1 == Material.GLOWSTONE || m2 == Material.GLOWSTONE;
        }
        if (sp.getModuleState(ModuleId.INVENTORY) instanceof InventoryState ist) {
            ist.holdingBlock = m1.isBlock() || m2.isBlock();
            ist.holdingConsumable = m1.isEdible() || m2.isEdible()
                    || m1 == Material.POTION || m2 == Material.POTION
                    || m1 == Material.MILK_BUCKET || m2 == Material.MILK_BUCKET;
            ist.holdingFastFood = m1 == Material.DRIED_KELP || m2 == Material.DRIED_KELP;
            ist.holdingSplashPotion = m1 == Material.SPLASH_POTION || m1 == Material.LINGERING_POTION
                    || m2 == Material.SPLASH_POTION || m2 == Material.LINGERING_POTION;
        }
    }
}
