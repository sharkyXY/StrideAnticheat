package com.stride.anticheat.paper.gui;

import com.stride.anticheat.api.CheckDescriptor;
import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.core.i18n.MessageService;
import com.stride.anticheat.core.player.PlayerRegistry;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.registry.CheckRegistry;
import com.stride.anticheat.core.replay.ReplayRecording;
import com.stride.anticheat.core.replay.ReplayService;
import com.stride.anticheat.core.settings.ActorContext;
import com.stride.anticheat.core.settings.SettingsMutation;
import com.stride.anticheat.core.settings.SettingsService;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.violations.BanWaveEntry;
import com.stride.anticheat.core.violations.BanWaveService;
import com.stride.anticheat.paper.replay.PacketNpcReplayPlayer;
import com.stride.anticheat.paper.scheduler.SchedulerAdapter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Folia-safe inventory GUI menus for moderators and administrators (/ac gui).
 * Uses custom InventoryHolder state and EntityScheduler/async-safe interactions only.
 */
public final class ModeratorGuiManager implements Listener {
    private enum Page {
        MAIN,
        MODULES,
        CHECKS,
        PLAYER_DETAIL,
        BAN_WAVES
    }

    private static final class StrideGuiHolder implements InventoryHolder {
        final Page page;
        final @Nullable ModuleId selectedModule;
        final @Nullable UUID targetPlayer;
        final Map<Integer, String> slotTargets = new HashMap<>();
        Inventory inventory;

        StrideGuiHolder(Page page, @Nullable ModuleId selectedModule, @Nullable UUID targetPlayer) {
            this.page = page;
            this.selectedModule = selectedModule;
            this.targetPlayer = targetPlayer;
        }

        @Override
        public @NotNull Inventory getInventory() {
            return inventory;
        }
    }

    private final SettingsService settingsService;
    private final CheckRegistry checkRegistry;
    private final PlayerRegistry playerRegistry;
    private final BanWaveService banWaveService;
    private final ReplayService replayService;
    private final PacketNpcReplayPlayer replayPlayer;
    private final SchedulerAdapter scheduler;
    private final MessageService messages;

    public ModeratorGuiManager(
            SettingsService settingsService,
            CheckRegistry checkRegistry,
            PlayerRegistry playerRegistry,
            BanWaveService banWaveService,
            ReplayService replayService,
            PacketNpcReplayPlayer replayPlayer,
            SchedulerAdapter scheduler,
            MessageService messages
    ) {
        this.settingsService = settingsService;
        this.checkRegistry = checkRegistry;
        this.playerRegistry = playerRegistry;
        this.banWaveService = banWaveService;
        this.replayService = replayService;
        this.replayPlayer = replayPlayer;
        this.scheduler = scheduler;
        this.messages = messages;
    }

    public void openMainMenu(Player viewer) {
        StrideGuiHolder holder = new StrideGuiHolder(Page.MAIN, null, null);
        Inventory inv = Bukkit.createInventory(holder, 54, Component.text("Stride Anticheat — Dashboard", NamedTextColor.AQUA));
        holder.inventory = inv;

        StrideSettingsSnapshot snap = settingsService.snapshot();
        long now = System.currentTimeMillis();
        List<StridePlayer> sorted = new ArrayList<>(playerRegistry.all());
        sorted.sort(Comparator.comparingDouble((StridePlayer sp) -> sp.violations().getTotalVl(snap.checks(), now)).reversed());

        int slot = 0;
        for (StridePlayer sp : sorted) {
            if (slot >= 45) break;
            double vl = sp.violations().getTotalVl(snap.checks(), now);
            Material mat = vl >= 10.0 ? Material.RED_CONCRETE : (vl > 0.0 ? Material.YELLOW_CONCRETE : Material.PLAYER_HEAD);
            inv.setItem(slot, item(mat,
                    Component.text(sp.name(), vl >= 10.0 ? NamedTextColor.RED : NamedTextColor.WHITE),
                    List.of(
                            Component.text("World: " + sp.worldName(), NamedTextColor.GRAY),
                            Component.text("Ping: " + sp.transactions().getSmoothedRttMs() + "ms | VL: " + String.format("%.1f", vl), NamedTextColor.YELLOW),
                            Component.text("Brand: " + sp.clientBrand(), NamedTextColor.DARK_GRAY),
                            Component.text("Click for player actions", NamedTextColor.AQUA)
                    )));
            holder.slotTargets.put(slot, sp.uuid().toString());
            slot++;
        }

        // Bottom toolbar
        inv.setItem(46, item(Material.COMPARATOR, Component.text("Modules & Checks", NamedTextColor.GREEN),
                List.of(Component.text("Toggle modules and per-check modes", NamedTextColor.GRAY))));
        holder.slotTargets.put(46, "NAV_MODULES");

        int waveCount = banWaveService.listPending().size();
        inv.setItem(49, item(Material.IRON_AXE, Component.text("Ban Wave Queue (" + waveCount + ")", NamedTextColor.GOLD),
                List.of(Component.text("Review, cancel, or trigger ban wave", NamedTextColor.GRAY))));
        holder.slotTargets.put(49, "NAV_BANWAVES");

        inv.setItem(52, item(Material.NETHER_STAR, Component.text("Reload Settings", NamedTextColor.AQUA),
                List.of(Component.text("Revision #" + snap.revision(), NamedTextColor.GRAY))));
        holder.slotTargets.put(52, "ACTION_RELOAD");

        scheduler.runForEntity(viewer, () -> viewer.openInventory(inv));
    }

    public void openModulesMenu(Player viewer) {
        StrideGuiHolder holder = new StrideGuiHolder(Page.MODULES, null, null);
        Inventory inv = Bukkit.createInventory(holder, 36, Component.text("Stride — Modules", NamedTextColor.AQUA));
        holder.inventory = inv;

        StrideSettingsSnapshot snap = settingsService.snapshot();
        int slot = 0;
        for (ModuleId mod : ModuleId.values()) {
            boolean enabled = snap.isModuleEnabled(mod, null);
            inv.setItem(slot, item(
                    enabled ? Material.LIME_STAINED_GLASS_PANE : Material.RED_STAINED_GLASS_PANE,
                    Component.text(mod.displayName() + " [" + (enabled ? "ON" : "OFF") + "]", enabled ? NamedTextColor.GREEN : NamedTextColor.RED),
                    List.of(
                            Component.text("Left-click: toggle ON/OFF", NamedTextColor.YELLOW),
                            Component.text("Right-click: inspect checks", NamedTextColor.AQUA)
                    )));
            holder.slotTargets.put(slot, mod.name());
            slot++;
        }

        inv.setItem(31, item(Material.ARROW, Component.text("Back to Dashboard", NamedTextColor.WHITE), List.of()));
        holder.slotTargets.put(31, "NAV_MAIN");
        scheduler.runForEntity(viewer, () -> viewer.openInventory(inv));
    }

    public void openChecksMenu(Player viewer, ModuleId module) {
        StrideGuiHolder holder = new StrideGuiHolder(Page.CHECKS, module, null);
        Inventory inv = Bukkit.createInventory(holder, 54, Component.text("Checks: " + module.displayName(), NamedTextColor.AQUA));
        holder.inventory = inv;

        StrideSettingsSnapshot snap = settingsService.snapshot();
        int slot = 0;
        for (CheckDescriptor desc : checkRegistry.byModule(module)) {
            if (slot >= 45) break;
            var cfg = snap.effectiveCheck(desc.id(), null);
            CheckMode mode = cfg != null ? cfg.mode() : desc.defaultMode();
            Material mat = switch (mode) {
                case OFF -> Material.RED_DYE;
                case ALERTS_ONLY -> Material.YELLOW_DYE;
                case ALERTS_AND_PUNISH -> Material.LIME_DYE;
            };
            inv.setItem(slot, item(mat,
                    Component.text(desc.displayName(), NamedTextColor.WHITE),
                    List.of(
                            Component.text("ID: " + desc.id(), NamedTextColor.DARK_GRAY),
                            Component.text("Mode: " + mode.token(), NamedTextColor.AQUA),
                            Component.text("Click to cycle: OFF -> ALERTS -> PUNISH", NamedTextColor.GRAY)
                    )));
            holder.slotTargets.put(slot, desc.id());
            slot++;
        }

        inv.setItem(49, item(Material.ARROW, Component.text("Back to Modules", NamedTextColor.WHITE), List.of()));
        holder.slotTargets.put(49, "NAV_MODULES");
        scheduler.runForEntity(viewer, () -> viewer.openInventory(inv));
    }

    public void openPlayerDetailMenu(Player viewer, UUID targetUuid) {
        StridePlayer target = playerRegistry.get(targetUuid);
        if (target == null) {
            openMainMenu(viewer);
            return;
        }
        StrideGuiHolder holder = new StrideGuiHolder(Page.PLAYER_DETAIL, null, targetUuid);
        Inventory inv = Bukkit.createInventory(holder, 27, Component.text("Player: " + target.name(), NamedTextColor.AQUA));
        holder.inventory = inv;

        StrideSettingsSnapshot snap = settingsService.snapshot();
        double totalVl = target.violations().getTotalVl(snap.checks(), System.currentTimeMillis());
        List<String> replays = replayService.listReplays(target.name());

        inv.setItem(10, item(Material.PAPER, Component.text(target.name(), NamedTextColor.WHITE),
                List.of(
                        Component.text("World: " + target.worldName(), NamedTextColor.GRAY),
                        Component.text("Ping: " + target.transactions().getSmoothedRttMs() + "ms", NamedTextColor.YELLOW),
                        Component.text("Total VL: " + String.format("%.1f", totalVl), NamedTextColor.RED),
                        Component.text("Saved Replays: " + replays.size(), NamedTextColor.AQUA)
                )));

        inv.setItem(12, item(Material.ENDER_PEARL, Component.text("Teleport to Player", NamedTextColor.GREEN), List.of()));
        holder.slotTargets.put(12, "TP_PLAYER");

        inv.setItem(14, item(Material.SPYGLASS, Component.text("Play Latest Replay (NPC)", NamedTextColor.AQUA),
                List.of(Component.text(replays.isEmpty() ? "No saved replays yet" : "ID: " + replays.getFirst(), NamedTextColor.GRAY))));
        holder.slotTargets.put(14, "PLAY_REPLAY");

        inv.setItem(16, item(Material.DIAMOND_PICKAXE, Component.text("Run /ac xray", NamedTextColor.YELLOW), List.of()));
        holder.slotTargets.put(16, "CMD_XRAY");

        inv.setItem(22, item(Material.ARROW, Component.text("Back", NamedTextColor.WHITE), List.of()));
        holder.slotTargets.put(22, "NAV_MAIN");

        scheduler.runForEntity(viewer, () -> viewer.openInventory(inv));
    }

    public void openBanWavesMenu(Player viewer) {
        StrideGuiHolder holder = new StrideGuiHolder(Page.BAN_WAVES, null, null);
        Inventory inv = Bukkit.createInventory(holder, 54, Component.text("Stride — Ban Wave Queue", NamedTextColor.GOLD));
        holder.inventory = inv;

        List<BanWaveEntry> pending = banWaveService.listPending();
        int slot = 0;
        for (BanWaveEntry e : pending) {
            if (slot >= 45) break;
            inv.setItem(slot, item(Material.PAPER,
                    Component.text("#" + e.id() + " " + e.playerName(), NamedTextColor.RED),
                    List.of(
                            Component.text("Check: " + e.checkId(), NamedTextColor.GRAY),
                            Component.text("Reason: " + e.reason(), NamedTextColor.YELLOW),
                            Component.text("Click to CANCEL from wave", NamedTextColor.GREEN)
                    )));
            holder.slotTargets.put(slot, "CANCEL:" + e.id());
            slot++;
        }

        inv.setItem(47, item(Material.ARROW, Component.text("Back to Dashboard", NamedTextColor.WHITE), List.of()));
        holder.slotTargets.put(47, "NAV_MAIN");

        inv.setItem(51, item(Material.TNT, Component.text("Execute Ban Wave Now (" + pending.size() + ")", NamedTextColor.RED),
                List.of(Component.text("Requires ac.admin", NamedTextColor.GRAY))));
        holder.slotTargets.put(51, "EXEC_WAVE");

        scheduler.runForEntity(viewer, () -> viewer.openInventory(inv));
    }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player clicker)) {
            return;
        }
        if (!(event.getView().getTopInventory().getHolder() instanceof StrideGuiHolder holder)) {
            return;
        }
        event.setCancelled(true);
        String token = holder.slotTargets.get(event.getRawSlot());
        if (token == null) {
            return;
        }

        switch (token) {
            case "NAV_MAIN" -> openMainMenu(clicker);
            case "NAV_MODULES" -> openModulesMenu(clicker);
            case "NAV_BANWAVES" -> openBanWavesMenu(clicker);
            case "ACTION_RELOAD" -> {
                if (clicker.hasPermission("ac.admin")) {
                    var outcome = settingsService.reloadFromStore(ActorContext.of(clicker.getName(), "GUI"));
                    messages.load(settingsService.snapshot().network().locale());
                    clicker.sendMessage(Component.text("[Stride] Reloaded settings (rev #" + outcome.revision() + ").", NamedTextColor.GREEN));
                    openMainMenu(clicker);
                }
            }
            case "EXEC_WAVE" -> {
                if (clicker.hasPermission("ac.admin")) {
                    int count = banWaveService.executeWave();
                    clicker.sendMessage(Component.text("[Stride] Executed ban wave (" + count + " bans).", NamedTextColor.GOLD));
                    openBanWavesMenu(clicker);
                }
            }
            default -> handleContextClick(clicker, holder, token, event.isRightClick());
        }
    }

    private void handleContextClick(Player clicker, StrideGuiHolder holder, String token, boolean rightClick) {
        switch (holder.page) {
            case MAIN -> {
                try {
                    openPlayerDetailMenu(clicker, UUID.fromString(token));
                } catch (IllegalArgumentException ignored) {
                }
            }
            case MODULES -> {
                ModuleId mod = ModuleId.valueOf(token);
                if (rightClick) {
                    openChecksMenu(clicker, mod);
                } else if (clicker.hasPermission("ac.admin")) {
                    boolean next = !settingsService.snapshot().isModuleEnabled(mod, null);
                    var outcome = settingsService.applyMutation(
                            new SettingsMutation.SetModuleEnabled(mod, next, null),
                            ActorContext.of(clicker.getName(), "GUI")
                    );
                    if (!outcome.affectedDependents().isEmpty()) {
                        clicker.sendMessage(Component.text("[Stride] Affected dependents: " + outcome.affectedDependents(), NamedTextColor.GOLD));
                    }
                    openModulesMenu(clicker);
                }
            }
            case CHECKS -> {
                if (clicker.hasPermission("ac.admin") && holder.selectedModule != null) {
                    var cfg = settingsService.snapshot().effectiveCheck(token, null);
                    CheckMode cur = cfg != null ? cfg.mode() : CheckMode.OFF;
                    CheckMode next = switch (cur) {
                        case OFF -> CheckMode.ALERTS_ONLY;
                        case ALERTS_ONLY -> CheckMode.ALERTS_AND_PUNISH;
                        case ALERTS_AND_PUNISH -> CheckMode.OFF;
                    };
                    settingsService.applyMutation(
                            new SettingsMutation.SetCheckMode(token, next, null),
                            ActorContext.of(clicker.getName(), "GUI")
                    );
                    openChecksMenu(clicker, holder.selectedModule);
                }
            }
            case PLAYER_DETAIL -> handlePlayerDetailClick(clicker, holder.targetPlayer, token);
            case BAN_WAVES -> {
                if (token.startsWith("CANCEL:") && clicker.hasPermission("ac.admin")) {
                    long id = Long.parseLong(token.substring("CANCEL:".length()));
                    if (banWaveService.cancelById(id)) {
                        clicker.sendMessage(Component.text("[Stride] Cancelled ban wave entry #" + id + ".", NamedTextColor.GREEN));
                    }
                    openBanWavesMenu(clicker);
                }
            }
        }
    }

    private void handlePlayerDetailClick(Player clicker, @Nullable UUID targetUuid, String token) {
        if (targetUuid == null) return;
        StridePlayer sp = playerRegistry.get(targetUuid);
        switch (token) {
            case "TP_PLAYER" -> {
                Player online = Bukkit.getPlayer(targetUuid);
                if (online != null) {
                    scheduler.runForEntity(clicker, () -> {
                        clicker.closeInventory();
                        clicker.teleportAsync(online.getLocation());
                    });
                }
            }
            case "PLAY_REPLAY" -> {
                if (sp != null) {
                    ReplayRecording rec = replayService.loadReplay(sp.name());
                    if (rec == null) {
                        clicker.sendMessage(Component.text("[Stride] No saved replay found for " + sp.name(), NamedTextColor.YELLOW));
                    } else {
                        scheduler.runForEntity(clicker, clicker::closeInventory);
                        replayPlayer.startReplay(clicker, rec);
                    }
                }
            }
            case "CMD_XRAY" -> {
                if (sp != null) {
                    scheduler.runForEntity(clicker, () -> {
                        clicker.closeInventory();
                        clicker.performCommand("ac xray " + sp.name());
                    });
                }
            }
        }
    }

    private static ItemStack item(Material mat, Component title, List<Component> lore) {
        ItemStack stack = new ItemStack(mat);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(title);
            if (!lore.isEmpty()) {
                meta.lore(lore);
            }
            stack.setItemMeta(meta);
        }
        return stack;
    }
}
