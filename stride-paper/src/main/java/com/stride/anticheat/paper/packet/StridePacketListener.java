package com.stride.anticheat.paper.packet;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.event.UserDisconnectEvent;
import com.github.retrooper.packetevents.event.UserLoginEvent;
import com.github.retrooper.packetevents.protocol.component.ComponentTypes;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.potion.PotionType;
import com.github.retrooper.packetevents.protocol.potion.PotionTypes;
import com.github.retrooper.packetevents.protocol.world.chunk.BaseChunk;
import com.github.retrooper.packetevents.protocol.world.chunk.Column;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientClickWindow;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientCreativeInventoryAction;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientEditBook;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientEntityAction;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientHeldItemChange;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerAbilities;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerBlockPlacement;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerInput;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPluginMessage;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPong;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientTabComplete;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientTeleportConfirm;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientUpdateSign;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientVehicleMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockAction;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChunkData;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityPositionSync;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMoveAndRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerExplosion;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerOpenWindow;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPing;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerAbilities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerPositionAndLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRemoveEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUnloadChunk;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.core.checks.badpackets.BadPacketsProcessor;
import com.stride.anticheat.core.checks.badpackets.ClientBrandTracker;
import com.stride.anticheat.core.checks.combat.CombatProcessor;
import com.stride.anticheat.core.checks.inventory.InventoryProcessor;
import com.stride.anticheat.core.checks.inventory.InventoryState;
import com.stride.anticheat.core.checks.movement.MovementProcessor;
import com.stride.anticheat.core.checks.world.WorldProcessor;
import com.stride.anticheat.core.combat.CombatState;
import com.stride.anticheat.core.combat.EntityTracker;
import com.stride.anticheat.core.combat.TrackedEntity;
import com.stride.anticheat.core.exploit.BotGuardService;
import com.stride.anticheat.core.exploit.ExploitGuardProcessor;
import com.stride.anticheat.core.occlusion.AntiEspService;
import com.stride.anticheat.core.occlusion.AntiFreecamService;
import com.stride.anticheat.core.occlusion.AntiXrayService;
import com.stride.anticheat.core.occlusion.XrayState;
import com.stride.anticheat.core.physics.MovementState;
import com.stride.anticheat.core.player.PlayerRegistry;
import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.raytrace.RayTraceEngine;
import com.stride.anticheat.core.replay.ReplayFrame;
import com.stride.anticheat.core.replay.ReplayService;
import com.stride.anticheat.core.settings.ModuleLifecycleListener;
import com.stride.anticheat.core.settings.StrideSettingsSnapshot;
import com.stride.anticheat.core.sync.TransactionTracker;
import com.stride.anticheat.core.violations.FlagService;
import com.stride.anticheat.paper.world.BlockClassifier;
import com.stride.anticheat.paper.world.EntityDimensions;
import com.stride.anticheat.paper.world.TrackedClientWorld;
import io.netty.buffer.ByteBuf;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Netty-thread PacketEvents listener routing packets only to currently enabled modules.
 */
public final class StridePacketListener extends PacketListenerAbstract implements ModuleLifecycleListener {
    private final PlayerRegistry playerRegistry;
    private final FlagService flagService;
    private final MovementProcessor movementProcessor;
    private final CombatProcessor combatProcessor;
    private final WorldProcessor worldProcessor;
    private final InventoryProcessor inventoryProcessor;
    private final BadPacketsProcessor badPacketsProcessor;
    private final ClientBrandTracker clientBrandTracker;
    private final AntiXrayService antiXrayService;
    private final AntiEspService antiEspService;
    private final AntiFreecamService antiFreecamService;
    private final ExploitGuardProcessor exploitGuardProcessor;
    private final BotGuardService botGuardService;
    private final ReplayService replayService;

    private final Map<UUID, Map<Integer, MovementState.VehicleKind>> playerEntityTypes = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> playerMoveTickCounter = new ConcurrentHashMap<>();

    private volatile boolean badPacketsActive;
    private volatile boolean movementActive;
    private volatile boolean combatActive;
    private volatile boolean worldActive;
    private volatile boolean inventoryActive;
    private volatile boolean antiXrayActive;
    private volatile boolean antiEspActive;
    private volatile boolean antiFreecamActive;
    private volatile boolean exploitGuardActive;
    private volatile boolean botGuardActive;
    private volatile boolean replayActive;
    private volatile boolean worldCacheRequired;
    private volatile boolean entityTrackerRequired;

    public StridePacketListener(
            PlayerRegistry playerRegistry,
            FlagService flagService,
            MovementProcessor movementProcessor,
            CombatProcessor combatProcessor,
            WorldProcessor worldProcessor,
            InventoryProcessor inventoryProcessor,
            BadPacketsProcessor badPacketsProcessor,
            ClientBrandTracker clientBrandTracker,
            AntiXrayService antiXrayService,
            AntiEspService antiEspService,
            AntiFreecamService antiFreecamService,
            ExploitGuardProcessor exploitGuardProcessor,
            BotGuardService botGuardService,
            ReplayService replayService
    ) {
        super(PacketListenerPriority.LOWEST);
        this.playerRegistry = playerRegistry;
        this.flagService = flagService;
        this.movementProcessor = movementProcessor;
        this.combatProcessor = combatProcessor;
        this.worldProcessor = worldProcessor;
        this.inventoryProcessor = inventoryProcessor;
        this.badPacketsProcessor = badPacketsProcessor;
        this.clientBrandTracker = clientBrandTracker;
        this.antiXrayService = antiXrayService;
        this.antiEspService = antiEspService;
        this.antiFreecamService = antiFreecamService;
        this.exploitGuardProcessor = exploitGuardProcessor;
        this.botGuardService = botGuardService;
        this.replayService = replayService;
    }

    @Override
    public void onModuleActivityChanged(ModuleId module, boolean activeAnywhere) {
        switch (module) {
            case BAD_PACKETS -> this.badPacketsActive = activeAnywhere;
            case MOVEMENT -> this.movementActive = activeAnywhere;
            case COMBAT -> this.combatActive = activeAnywhere;
            case WORLD -> this.worldActive = activeAnywhere;
            case INVENTORY -> this.inventoryActive = activeAnywhere;
            case ANTI_XRAY -> this.antiXrayActive = activeAnywhere;
            case ANTI_ESP -> this.antiEspActive = activeAnywhere;
            case ANTI_FREECAM -> this.antiFreecamActive = activeAnywhere;
            case EXPLOIT_GUARD -> this.exploitGuardActive = activeAnywhere;
            case BOT_GUARD -> {
                this.botGuardActive = activeAnywhere;
                if (!activeAnywhere) botGuardService.clearCache();
            }
            case REPLAY -> this.replayActive = activeAnywhere;
            default -> {
            }
        }
        this.worldCacheRequired = movementActive || combatActive || worldActive || antiXrayActive || antiEspActive || antiFreecamActive;
        this.entityTrackerRequired = movementActive || combatActive || antiEspActive;

        if (!activeAnywhere) {
            playerRegistry.purgeModuleState(module);
            if (!worldCacheRequired) {
                for (StridePlayer sp : playerRegistry.all()) {
                    if (sp.collisionWorld() instanceof TrackedClientWorld tcw) {
                        tcw.clear();
                    }
                    sp.setCollisionWorld(null);
                }
            }
            if (!entityTrackerRequired) {
                for (StridePlayer sp : playerRegistry.all()) {
                    if (sp.entityTracker() != null) {
                        sp.entityTracker().clear();
                    }
                    sp.setEntityTracker(null);
                }
            }
        }
    }

    @Override
    public void onSettingsReloaded(StrideSettingsSnapshot snapshot) {
        this.badPacketsActive = snapshot.isModuleActiveAnywhere(ModuleId.BAD_PACKETS);
        this.movementActive = snapshot.isModuleActiveAnywhere(ModuleId.MOVEMENT);
        this.combatActive = snapshot.isModuleActiveAnywhere(ModuleId.COMBAT);
        this.worldActive = snapshot.isModuleActiveAnywhere(ModuleId.WORLD);
        this.inventoryActive = snapshot.isModuleActiveAnywhere(ModuleId.INVENTORY);
        this.antiXrayActive = snapshot.isModuleActiveAnywhere(ModuleId.ANTI_XRAY);
        this.antiEspActive = snapshot.isModuleActiveAnywhere(ModuleId.ANTI_ESP);
        this.antiFreecamActive = snapshot.isModuleActiveAnywhere(ModuleId.ANTI_FREECAM);
        this.exploitGuardActive = snapshot.isModuleActiveAnywhere(ModuleId.EXPLOIT_GUARD);
        this.botGuardActive = snapshot.isModuleActiveAnywhere(ModuleId.BOT_GUARD);
        this.replayActive = snapshot.isModuleActiveAnywhere(ModuleId.REPLAY);
        this.worldCacheRequired = movementActive || combatActive || worldActive || antiXrayActive || antiEspActive || antiFreecamActive;
        this.entityTrackerRequired = movementActive || combatActive || antiEspActive;
    }

    @Override
    public void onUserLogin(UserLoginEvent event) {
        User user = event.getUser();
        if (user == null || user.getUUID() == null) {
            return;
        }
        String name = user.getName() != null ? user.getName() : user.getUUID().toString();
        int protocol = user.getClientVersion() != null ? user.getClientVersion().getProtocolVersion() : 769;
        StridePlayer sp = playerRegistry.getOrCreate(
                user.getUUID(),
                name,
                protocol,
                "world",
                txId -> sendSilentPing(user, txId)
        );
        if (worldCacheRequired && sp.collisionWorld() == null) {
            sp.setCollisionWorld(new TrackedClientWorld());
        }
        if (entityTrackerRequired && sp.entityTracker() == null) {
            sp.setEntityTracker(new EntityTracker());
        }
    }

    @Override
    public void onUserDisconnect(UserDisconnectEvent event) {
        User user = event.getUser();
        if (user != null && user.getUUID() != null) {
            playerEntityTypes.remove(user.getUUID());
            playerMoveTickCounter.remove(user.getUUID());
            StridePlayer removed = playerRegistry.remove(user.getUUID());
            if (removed != null) {
                if (removed.collisionWorld() instanceof TrackedClientWorld tcw) {
                    tcw.clear();
                }
                if (removed.entityTracker() != null) {
                    removed.entityTracker().clear();
                }
            }
        }
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        User user = event.getUser();
        if (user == null || user.getUUID() == null) {
            return;
        }
        StridePlayer player = playerRegistry.get(user.getUUID());
        if (player == null) {
            return;
        }

        long nowMillis = System.currentTimeMillis();
        var type = event.getPacketType();
        if (exploitGuardActive
                && type != PacketType.Play.Client.PONG
                && type != PacketType.Play.Client.CHUNK_BATCH_ACK
                && type != PacketType.Play.Client.KEEP_ALIVE
                && type != PacketType.Play.Client.CLIENT_TICK_END) {
            int rawBytes = event.getByteBuf() instanceof ByteBuf buf ? buf.readableBytes() : 0;
            if (exploitGuardProcessor.checkPacketRateAndSize(player, rawBytes, nowMillis)) {
                event.setCancelled(true);
                return;
            }
        }
        if (type == PacketType.Play.Client.CLIENT_TICK_END) {
            if (combatActive) {
                combatProcessor.onClientTickEnd(player, nowMillis);
            }
            return;
        }
        if (type == PacketType.Play.Client.PONG) {
            WrapperPlayClientPong pong = new WrapperPlayClientPong(event);
            int id = pong.getId();
            if (TransactionTracker.isStridePingId(id)) {
                event.setCancelled(true);
                if (botGuardActive) {
                    botGuardService.markClientVerified(player);
                }
                TransactionTracker.PongResult result = player.transactions().onPongReceived(id, System.nanoTime());
                if (badPacketsActive && result instanceof TransactionTracker.PongResult.OutOfOrder ooo) {
                    flagService.flag(
                            player,
                            "badpackets.transaction_order",
                            1.0,
                            1.0,
                            "expected=" + ooo.expectedHeadId() + ", got=" + ooo.receivedId()
                    );
                }
            }
            return;
        }

        if (type == PacketType.Play.Client.TELEPORT_CONFIRM) {
            WrapperPlayClientTeleportConfirm tc = new WrapperPlayClientTeleportConfirm(event);
            StridePlayer.PendingTeleport tp = player.confirmTeleport(tc.getTeleportId());
            if (tp != null && movementActive) {
                MovementState st = player.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
                byte mask = tp.relativeMask();
                double tx = (mask & 0x01) != 0 ? st.currentX + tp.x() : tp.x();
                double ty = (mask & 0x02) != 0 ? st.currentY + tp.y() : tp.y();
                double tz = (mask & 0x04) != 0 ? st.currentZ + tp.z() : tp.z();
                float tyaw = (mask & 0x08) != 0 ? st.yaw + tp.yaw() : tp.yaw();
                float tpitch = (mask & 0x10) != 0 ? st.pitch + tp.pitch() : tp.pitch();
                boolean keepSafe = tp.isSetback() && st.hasSafePosition;
                double prevSafeX = st.safeX, prevSafeY = st.safeY, prevSafeZ = st.safeZ;
                float prevSafeYaw = st.safeYaw, prevSafePitch = st.safePitch;
                boolean grounded = ensureWorld(player).hasGroundSupport(tx, ty, tz);
                st.initialized = false;
                st.setPosition(tx, ty, tz, tyaw, tpitch, grounded);
                st.serverOnGround = grounded;
                st.velX = 0.0;
                st.velY = 0.0;
                st.velZ = 0.0;
                st.wasExemptLastTick = false;
                if (keepSafe) {
                    st.markSafePosition(prevSafeX, prevSafeY, prevSafeZ, prevSafeYaw, prevSafePitch);
                } else {
                    st.markSafePosition(tx, ty, tz, tyaw, tpitch);
                }
                player.updatePosition(tx, ty, tz, grounded);
                player.updateRotation(tyaw, tpitch);
            }
            return;
        }

        if (type == PacketType.Play.Client.PLUGIN_MESSAGE) {
            WrapperPlayClientPluginMessage msg = new WrapperPlayClientPluginMessage(event);
            if (exploitGuardActive && exploitGuardProcessor.checkPluginMessage(player, msg.getChannelName(), msg.getData(), nowMillis)) {
                event.setCancelled(true);
                return;
            }
            clientBrandTracker.handlePluginMessage(player, msg.getChannelName(), msg.getData());
            return;
        }

        if (exploitGuardActive) {
            if (type == PacketType.Play.Client.TAB_COMPLETE) {
                WrapperPlayClientTabComplete tc = new WrapperPlayClientTabComplete(event);
                if (exploitGuardProcessor.checkTabComplete(player, tc.getText(), nowMillis)) {
                    event.setCancelled(true);
                    return;
                }
            } else if (type == PacketType.Play.Client.EDIT_BOOK) {
                WrapperPlayClientEditBook eb = new WrapperPlayClientEditBook(event);
                if (exploitGuardProcessor.checkEditBook(player, eb.getTitle(), eb.getPages(), nowMillis)) {
                    event.setCancelled(true);
                    return;
                }
            } else if (type == PacketType.Play.Client.UPDATE_SIGN) {
                WrapperPlayClientUpdateSign us = new WrapperPlayClientUpdateSign(event);
                var pos = us.getBlockPosition();
                if (exploitGuardProcessor.checkUpdateSign(player, us.getTextLines(), pos.getX(), pos.getY(), pos.getZ(), nowMillis)) {
                    event.setCancelled(true);
                    return;
                }
            } else if (type == PacketType.Play.Client.CREATIVE_INVENTORY_ACTION) {
                WrapperPlayClientCreativeInventoryAction ca = new WrapperPlayClientCreativeInventoryAction(event);
                ItemStack item = ca.getItemStack();
                boolean badNbt = false;
                String reason = null;
                if (item != null && !item.isEmpty()) {
                    if (item.getAmount() > 99 || item.getAmount() < 0) {
                        badNbt = true;
                        reason = "illegal stack amount=" + item.getAmount();
                    } else if (item.getEnchantments(ClientVersion.V_1_21_4).stream().anyMatch(e -> e.getLevel() > 10 || e.getLevel() < 0)) {
                        badNbt = true;
                        reason = "illegal creative enchantment level";
                    }
                }
                if (exploitGuardProcessor.checkCreativeAction(player, ca.getSlot(), badNbt, reason, nowMillis)) {
                    event.setCancelled(true);
                    return;
                }
            }
        }

        if (type == PacketType.Play.Client.HELD_ITEM_CHANGE) {
            WrapperPlayClientHeldItemChange held = new WrapperPlayClientHeldItemChange(event);
            int slot = held.getSlot();
            if (badPacketsActive && badPacketsProcessor.checkHeldSlot(player, slot)) {
                event.setCancelled(true);
                return;
            }
            if (inventoryActive) {
                inventoryProcessor.onHotbarSlotChange(player, slot, nowMillis);
            }
            return;
        }

        if (type == PacketType.Play.Client.PLAYER_ABILITIES) {
            WrapperPlayClientPlayerAbilities ab = new WrapperPlayClientPlayerAbilities(event);
            if (badPacketsActive && badPacketsProcessor.checkSpoofedFlightAbility(player, ab.isFlying())) {
                event.setCancelled(true);
            }
            return;
        }

        if (type == PacketType.Play.Client.CLICK_WINDOW) {
            if (exploitGuardActive && exploitGuardProcessor.checkWindowClickRate(player, nowMillis)) {
                event.setCancelled(true);
                return;
            }
            WrapperPlayClientClickWindow cw = new WrapperPlayClientClickWindow(event);
            if (badPacketsActive && badPacketsProcessor.checkClickWindowBounds(player, cw.getSlot(), cw.getButton())) {
                event.setCancelled(true);
                return;
            }
            if (inventoryActive) {
                boolean shiftClick = cw.getWindowClickType() == WrapperPlayClientClickWindow.WindowClickType.QUICK_MOVE;
                inventoryProcessor.onClickWindow(player, cw.getWindowId(), cw.getSlot(), cw.getButton(), shiftClick, nowMillis);
            }
            return;
        }

        if (type == PacketType.Play.Client.CLOSE_WINDOW) {
            if (inventoryActive) {
                inventoryProcessor.onCloseWindow(player);
            }
            return;
        }

        if (type == PacketType.Play.Client.ANIMATION) {
            if (combatActive) {
                combatProcessor.onArmSwing(player, nowMillis);
            }
            if (replayActive) {
                recordPlayerReplayFrame(player, ReplayFrame.ACTION_SWING, nowMillis);
            }
            return;
        }

        if (type == PacketType.Play.Client.INTERACT_ENTITY) {
            WrapperPlayClientInteractEntity interact = new WrapperPlayClientInteractEntity(event);
            if (badPacketsActive && badPacketsProcessor.checkSelfAttack(player, user.getEntityId(), interact.getEntityId())) {
                event.setCancelled(true);
                return;
            }
            if (interact.getAction() == WrapperPlayClientInteractEntity.InteractAction.ATTACK) {
                if (replayActive) {
                    recordPlayerReplayFrame(player, ReplayFrame.ACTION_ATTACK, nowMillis);
                }
                if (combatActive) {
                    boolean cancel = combatProcessor.onAttackEntity(
                            player,
                            entityTrackerRequired ? ensureEntities(player) : null,
                            worldCacheRequired ? ensureWorld(player) : null,
                            interact.getEntityId(),
                            System.nanoTime(),
                            nowMillis
                    );
                    if (cancel) {
                        event.setCancelled(true);
                    }
                }
            }
            return;
        }

        if (type == PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT) {
            WrapperPlayClientPlayerBlockPlacement place = new WrapperPlayClientPlayerBlockPlacement(event);
            var pos = place.getBlockPosition();
            if (exploitGuardActive && exploitGuardProcessor.checkFarChunkCoordinate(player, pos.getX(), pos.getY(), pos.getZ(), "place")) {
                event.setCancelled(true);
                return;
            }
            TrackedClientWorld world = worldCacheRequired ? ensureWorld(player) : null;
            if (combatActive) {
                combatProcessor.onBlockPlacement(player, world, pos.getX(), pos.getY(), pos.getZ(), nowMillis);
            }
            if (worldActive) {
                boolean holdingBlock = player.getModuleState(ModuleId.INVENTORY) instanceof InventoryState ist && ist.holdingBlock;
                worldProcessor.onPlaceBlock(player, world, pos.getX(), pos.getY(), pos.getZ(), place.getFaceId(), holdingBlock, nowMillis);
            }
            return;
        }

        if (type == PacketType.Play.Client.USE_ITEM) {
            if (movementActive) {
                MovementState st = player.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
                st.usingItem = true;
                st.usingItemTicks = 0;
            }
            if (combatActive) {
                CombatState cst = player.getOrCreateModuleState(ModuleId.COMBAT, CombatState::new);
                if (cst.holdingBow) {
                    cst.bowDrawStartMillis = nowMillis;
                }
            }
            if (inventoryActive) {
                inventoryProcessor.onUseItem(player, nowMillis);
            }
            return;
        }

        if (type == PacketType.Play.Client.PLAYER_DIGGING) {
            WrapperPlayClientPlayerDigging dig = new WrapperPlayClientPlayerDigging(event);
            DiggingAction action = dig.getAction();
            if (action == DiggingAction.RELEASE_USE_ITEM) {
                if (movementActive) {
                    player.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new).usingItem = false;
                }
                if (combatActive) {
                    combatProcessor.onBowRelease(player, nowMillis);
                }
                return;
            }
            var pos = dig.getBlockPosition();
            if (exploitGuardActive && exploitGuardProcessor.checkFarChunkCoordinate(player, pos.getX(), pos.getY(), pos.getZ(), "dig")) {
                event.setCancelled(true);
                return;
            }
            if (action == DiggingAction.START_DIGGING) {
                if (badPacketsActive) {
                    badPacketsProcessor.onStartDig(player, pos.getX(), pos.getY(), pos.getZ());
                }
                if (worldActive) {
                    TrackedClientWorld world = ensureWorld(player);
                    worldProcessor.onStartDigging(
                            player, world, pos.getX(), pos.getY(), pos.getZ(),
                            world.getHardness(pos.getX(), pos.getY(), pos.getZ()), nowMillis
                    );
                }
            } else if (action == DiggingAction.FINISHED_DIGGING || action == DiggingAction.CANCELLED_DIGGING) {
                boolean finished = action == DiggingAction.FINISHED_DIGGING;
                if (badPacketsActive) {
                    badPacketsProcessor.onAbortOrFinishDig(player, pos.getX(), pos.getY(), pos.getZ(), finished);
                }
                if (finished && (worldActive || antiXrayActive)) {
                    TrackedClientWorld world = ensureWorld(player);
                    if (worldActive) {
                        worldProcessor.onFinishDigging(
                                player, world, pos.getX(), pos.getY(), pos.getZ(),
                                world.getHardness(pos.getX(), pos.getY(), pos.getZ()), nowMillis
                        );
                    }
                    if (antiXrayActive) {
                        int globalId = world.getGlobalBlockId(pos.getX(), pos.getY(), pos.getZ());
                        var meta = BlockClassifier.classify(globalId);
                        int fallback = BlockClassifier.replacementIdFor(pos.getY(), meta.name());
                        boolean honeypot = antiXrayService.onBlockMined(
                                player, world, pos.getX(), pos.getY(), pos.getZ(),
                                meta.name(), meta.stoneLike(), meta.valuableHidden(), fallback, nowMillis
                        );
                        if (honeypot) {
                            event.setCancelled(true);
                        }
                    }
                }
            }
            return;
        }

        if (movementActive || antiFreecamActive) {
            if (type == PacketType.Play.Client.PLAYER_INPUT) {
                WrapperPlayClientPlayerInput input = new WrapperPlayClientPlayerInput(event);
                MovementState st = player.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
                st.hasPlayerInput = true;
                st.inputForward = input.isForward();
                st.inputBackward = input.isBackward();
                st.inputLeft = input.isLeft();
                st.inputRight = input.isRight();
                st.inputJump = input.isJump();
                st.inputShift = input.isShift();
                st.sneaking = input.isShift();
                st.inputSprint = input.isSprint();
                return;
            }
        }

        if (movementActive) {
            if (type == PacketType.Play.Client.ENTITY_ACTION) {
                WrapperPlayClientEntityAction action = new WrapperPlayClientEntityAction(event);
                MovementState st = player.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
                switch (action.getAction()) {
                    case START_SPRINTING -> st.sprinting = true;
                    case STOP_SPRINTING -> st.sprinting = false;
                    case START_SNEAKING -> st.sneaking = true;
                    case STOP_SNEAKING -> st.sneaking = false;
                    case START_FLYING_WITH_ELYTRA -> st.gliding = true;
                    default -> {
                    }
                }
                return;
            }
            if (type == PacketType.Play.Client.VEHICLE_MOVE) {
                WrapperPlayClientVehicleMove vm = new WrapperPlayClientVehicleMove(event);
                TrackedClientWorld world = ensureWorld(player);
                var pos = vm.getPosition();
                player.updatePosition(pos.getX(), pos.getY(), pos.getZ(), vm.isOnGround());
                movementProcessor.processVehicleMove(
                        player, world, pos.getX(), pos.getY(), pos.getZ(),
                        vm.getYaw(), vm.getPitch(), vm.isOnGround(), nowMillis
                );
                return;
            }
        }

        if (WrapperPlayClientPlayerFlying.isFlying(type)) {
            WrapperPlayClientPlayerFlying flying = new WrapperPlayClientPlayerFlying(event);
            boolean hasPos = flying.hasPositionChanged();
            boolean hasRot = flying.hasRotationChanged();
            var loc = flying.getLocation();

            if (badPacketsActive && badPacketsProcessor.checkFlyingBounds(
                    player, loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), loc.getPitch(), hasPos, hasRot)) {
                event.setCancelled(true);
                return;
            }
            if (exploitGuardActive && hasPos && exploitGuardProcessor.checkMoveCoordsBounds(player, loc.getX(), loc.getY(), loc.getZ())) {
                event.setCancelled(true);
                return;
            }

            double nextX = hasPos ? loc.getX() : player.x();
            double nextY = hasPos ? loc.getY() : player.y();
            double nextZ = hasPos ? loc.getZ() : player.z();
            float nextYaw = hasRot ? loc.getYaw() : player.yaw();
            float nextPitch = hasRot ? loc.getPitch() : player.pitch();

            if (hasPos) {
                player.updatePosition(nextX, nextY, nextZ, flying.isOnGround());
            } else {
                player.updatePosition(player.x(), player.y(), player.z(), flying.isOnGround());
            }
            if (hasRot) {
                player.updateRotation(nextYaw, nextPitch);
                if (combatActive) {
                    combatProcessor.onRotationTick(
                            player,
                            entityTrackerRequired ? ensureEntities(player) : null,
                            nextYaw,
                            nextPitch,
                            nowMillis
                    );
                }
            }
            if (combatActive) {
                combatProcessor.onClientTickEnd(player, nowMillis);
            }

            if (movementActive) {
                TrackedClientWorld world = ensureWorld(player);
                if (entityTrackerRequired) {
                    EntityTracker et = ensureEntities(player);
                    world.setNearbyEntityPush(et.hasPushableEntityNear(nextX, nextY, nextZ, 0.85));
                    world.updateNearbyBoats(et, nextX, nextY, nextZ);
                }
                movementProcessor.processPlayerMove(
                        player, world,
                        nextX, nextY, nextZ,
                        nextYaw, nextPitch,
                        flying.isOnGround(),
                        hasPos, hasRot,
                        System.nanoTime(), nowMillis
                );
            }

            if (antiFreecamActive) {
                antiFreecamService.onMovementTick(player, nowMillis);
            }
            if (replayActive) {
                recordPlayerReplayFrame(player, ReplayFrame.ACTION_NONE, nowMillis);
            }

            // Throttle async raytrace scheduling to once every 3 movement ticks per player
            if (antiXrayActive || antiEspActive || antiFreecamActive) {
                int tick = playerMoveTickCounter.merge(user.getUUID(), 1, Integer::sum);
                if (tick % 3 == 0) {
                    TrackedClientWorld world = ensureWorld(player);
                    if (antiXrayActive) {
                        antiXrayService.scheduleVisibilityUpdate(player, world, 24);
                    }
                    if (antiEspActive) {
                        antiEspService.scheduleVisibilityUpdate(player, world, 48.0);
                    }
                    if (antiFreecamActive) {
                        antiFreecamService.scheduleEnclosedRoomRefresh(
                                player, world, world, 20,
                                BlockClassifier.STONE_GLOBAL_ID,
                                BlockClassifier.DEEPSLATE_GLOBAL_ID
                        );
                    }
                }
            }
        }
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        User user = event.getUser();
        if (user == null || user.getUUID() == null) {
            return;
        }
        StridePlayer player = playerRegistry.get(user.getUUID());
        if (player == null) {
            return;
        }

        var type = event.getPacketType();
        if (type == PacketType.Play.Server.PING) {
            return;
        }

        if (inventoryActive) {
            if (type == PacketType.Play.Server.OPEN_WINDOW) {
                WrapperPlayServerOpenWindow open = new WrapperPlayServerOpenWindow(event);
                int cid = open.getContainerId();
                player.transactions().sendTransaction(TransactionTracker.TransactionKind.PRE_MUTATION, null);
                event.getTasksAfterSend().add(() ->
                        player.transactions().sendTransaction(TransactionTracker.TransactionKind.GENERIC, () ->
                                inventoryProcessor.onOpenWindowConfirmed(player, cid, System.currentTimeMillis())
                        )
                );
                return;
            }
            if (type == PacketType.Play.Server.ENTITY_STATUS) {
                WrapperPlayServerEntityStatus status = new WrapperPlayServerEntityStatus(event);
                if (status.getEntityId() == user.getEntityId()) {
                    int code = status.getStatus();
                    if (code == 35 || code == 9) {
                        player.transactions().sendTransaction(TransactionTracker.TransactionKind.PRE_MUTATION, null);
                        event.getTasksAfterSend().add(() ->
                                player.transactions().sendTransaction(TransactionTracker.TransactionKind.GENERIC, () -> {
                                    long now = System.currentTimeMillis();
                                    if (code == 35) {
                                        inventoryProcessor.onTotemPopConfirmed(player, now);
                                    } else {
                                        inventoryProcessor.onConsumeFinishConfirmed(player, now);
                                    }
                                })
                        );
                    }
                }
                return;
            }
        }

        // Anti-ESP metadata & equipment stripping + hidden entity suppression
        if (antiEspActive) {
            if (type == PacketType.Play.Server.ENTITY_METADATA) {
                WrapperPlayServerEntityMetadata meta = new WrapperPlayServerEntityMetadata(event);
                int eid = meta.getEntityId();
                if (eid != user.getEntityId()) {
                    if (antiEspService.isEntityHidden(player, eid)) {
                        event.setCancelled(true);
                        return;
                    }
                    // Strip exact LivingEntity health (index 9 Float in 1.21.4) while preserving alive/dead state
                    List<EntityData<?>> list = meta.getEntityMetadata();
                    if (list != null) {
                        boolean modified = false;
                        for (int i = 0; i < list.size(); i++) {
                            EntityData<?> ed = list.get(i);
                            if (ed.getIndex() == 9 && ed.getValue() instanceof Float hp && hp > 0.0f && hp != 20.0f) {
                                list.set(i, new EntityData<>(9, (com.github.retrooper.packetevents.protocol.entity.data.EntityDataType<Float>) ed.getType(), 20.0f));
                                modified = true;
                            }
                        }
                        if (modified) {
                            meta.setEntityMetadata(list);
                        }
                    }
                }
                return;
            }
            if (type == PacketType.Play.Server.ENTITY_EQUIPMENT) {
                WrapperPlayServerEntityEquipment eq = new WrapperPlayServerEntityEquipment(event);
                int eid = eq.getEntityId();
                if (eid != user.getEntityId()) {
                    if (antiEspService.isEntityHidden(player, eid)) {
                        event.setCancelled(true);
                        return;
                    }
                    List<Equipment> items = eq.getEquipment();
                    if (items != null && !items.isEmpty()) {
                        List<Equipment> stripped = new ArrayList<>(items.size());
                        for (Equipment e : items) {
                            ItemStack stack = e.getItem();
                            if (stack != null && !stack.isEmpty()) {
                                ItemStack copy = stack.copy();
                                copy.unsetComponent(ComponentTypes.ENCHANTMENTS);
                                copy.unsetComponent(ComponentTypes.DAMAGE);
                                copy.setComponent(ComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, false);
                                stripped.add(new Equipment(e.getSlot(), copy));
                            } else {
                                stripped.add(e);
                            }
                        }
                        eq.setEquipment(stripped);
                    }
                }
                return;
            }
        }

        // Entity tracking (transaction-synced for Combat/Movement + Anti-ESP)
        if (entityTrackerRequired) {
            if (type == PacketType.Play.Server.SPAWN_ENTITY) {
                WrapperPlayServerSpawnEntity spawn = new WrapperPlayServerSpawnEntity(event);
                int eid = spawn.getEntityId();
                EntityType entityType = spawn.getEntityType();
                Vector3d pos = spawn.getPosition();
                String entityKey = entityType != null ? entityType.getName().getKey() : "";
                MovementState.VehicleKind vk = classifyVehicle(entityKey);
                if (vk != MovementState.VehicleKind.NONE) {
                    playerEntityTypes.computeIfAbsent(user.getUUID(), ignored -> new ConcurrentHashMap<>()).put(eid, vk);
                }
                EntityDimensions.Dim dim = EntityDimensions.forType(entityType);
                if (antiEspActive && dim.living() && eid != user.getEntityId()) {
                    int typeId = entityType != null ? entityType.getId(ClientVersion.V_1_21_4) : 0;
                    antiEspService.trackSpawn(
                            player, eid, spawn.getUUID().orElse(null), typeId,
                            dim.halfWidth(), dim.height(),
                            pos.getX(), pos.getY(), pos.getZ(),
                            spawn.getYaw(), spawn.getPitch(), spawn.getHeadYaw(), spawn.getData()
                    );
                }
                EntityTracker tracker = ensureEntities(player);
                event.getTasksAfterSend().add(() ->
                        player.transactions().enqueueDeferred(() ->
                                tracker.spawn(eid, dim.crystal(), dim.living(), dim.pushable(), dim.halfWidth(), dim.height(), pos.getX(), pos.getY(), pos.getZ())
                        )
                );
                return;
            }
            if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE) {
                WrapperPlayServerEntityRelativeMove move = new WrapperPlayServerEntityRelativeMove(event);
                int eid = move.getEntityId();
                if (antiEspActive) {
                    antiEspService.updatePositionDelta(player, eid, move.getDeltaX(), move.getDeltaY(), move.getDeltaZ());
                    if (antiEspService.isEntityHidden(player, eid)) {
                        event.setCancelled(true);
                    }
                }
                EntityTracker tracker = ensureEntities(player);
                TrackedEntity te = tracker.get(eid);
                if (te != null) {
                    te.addServerDelta(move.getDeltaX(), move.getDeltaY(), move.getDeltaZ());
                    double tx = te.serverX(), ty = te.serverY(), tz = te.serverZ();
                    event.getTasksAfterSend().add(() ->
                            player.transactions().enqueueDeferred(() ->
                                    te.confirmPosition(tx, ty, tz, System.nanoTime())
                            )
                    );
                }
                return;
            }
            if (type == PacketType.Play.Server.ENTITY_RELATIVE_MOVE_AND_ROTATION) {
                WrapperPlayServerEntityRelativeMoveAndRotation move = new WrapperPlayServerEntityRelativeMoveAndRotation(event);
                int eid = move.getEntityId();
                if (antiEspActive) {
                    antiEspService.updatePositionDelta(player, eid, move.getDeltaX(), move.getDeltaY(), move.getDeltaZ());
                    if (antiEspService.isEntityHidden(player, eid)) {
                        event.setCancelled(true);
                    }
                }
                EntityTracker tracker = ensureEntities(player);
                TrackedEntity te = tracker.get(eid);
                if (te != null) {
                    te.addServerDelta(move.getDeltaX(), move.getDeltaY(), move.getDeltaZ());
                    double tx = te.serverX(), ty = te.serverY(), tz = te.serverZ();
                    event.getTasksAfterSend().add(() ->
                            player.transactions().enqueueDeferred(() ->
                                    te.confirmPosition(tx, ty, tz, System.nanoTime())
                            )
                    );
                }
                return;
            }
            if (type == PacketType.Play.Server.ENTITY_TELEPORT) {
                WrapperPlayServerEntityTeleport tp = new WrapperPlayServerEntityTeleport(event);
                int eid = tp.getEntityId();
                Vector3d pos = tp.getPosition();
                if (antiEspActive) {
                    antiEspService.updatePositionAbsolute(player, eid, pos.getX(), pos.getY(), pos.getZ(), tp.getYaw(), tp.getPitch());
                    if (antiEspService.isEntityHidden(player, eid)) {
                        event.setCancelled(true);
                    }
                }
                EntityTracker tracker = ensureEntities(player);
                TrackedEntity te = tracker.get(eid);
                if (te != null) {
                    te.setServerAbsolute(pos.getX(), pos.getY(), pos.getZ());
                    double tx = pos.getX(), ty = pos.getY(), tz = pos.getZ();
                    event.getTasksAfterSend().add(() ->
                            player.transactions().enqueueDeferred(() ->
                                    te.confirmPosition(tx, ty, tz, System.nanoTime())
                            )
                    );
                }
                return;
            }
            if (type == PacketType.Play.Server.ENTITY_POSITION_SYNC) {
                WrapperPlayServerEntityPositionSync sync = new WrapperPlayServerEntityPositionSync(event);
                int eid = sync.getId();
                if (sync.getValues() != null) {
                    Vector3d pos = sync.getValues().getPosition();
                    if (antiEspActive) {
                        antiEspService.updatePositionAbsolute(player, eid, pos.getX(), pos.getY(), pos.getZ(), sync.getYRot(), sync.getXRot());
                        if (antiEspService.isEntityHidden(player, eid)) {
                            event.setCancelled(true);
                        }
                    }
                    EntityTracker tracker = ensureEntities(player);
                    TrackedEntity te = tracker.get(eid);
                    if (te != null) {
                        te.setServerAbsolute(pos.getX(), pos.getY(), pos.getZ());
                        double tx = pos.getX(), ty = pos.getY(), tz = pos.getZ();
                        event.getTasksAfterSend().add(() ->
                                player.transactions().enqueueDeferred(() ->
                                        te.confirmPosition(tx, ty, tz, System.nanoTime())
                                )
                        );
                    }
                }
                return;
            }
            if (type == PacketType.Play.Server.DESTROY_ENTITIES) {
                WrapperPlayServerDestroyEntities destroy = new WrapperPlayServerDestroyEntities(event);
                int[] ids = destroy.getEntityIds();
                if (antiEspActive) {
                    antiEspService.untrack(player, ids);
                }
                EntityTracker tracker = ensureEntities(player);
                event.getTasksAfterSend().add(() ->
                        player.transactions().enqueueDeferred(() -> tracker.destroy(ids))
                );
                return;
            }
        }

        // World cache + Anti-Xray chunk/block occlusion
        if (worldCacheRequired) {
            if (type == PacketType.Play.Server.CHUNK_DATA) {
                WrapperPlayServerChunkData chunk = new WrapperPlayServerChunkData(event);
                Column column = chunk.getColumn();
                TrackedClientWorld world = ensureWorld(player);
                world.loadColumn(column);
                if (antiXrayActive) {
                    maskUnexposedValuablesInColumn(player, column);
                }
                if (antiFreecamActive && antiFreecamService.isEnclosedRoomHidingActive(player)) {
                    double chunkCenterX = (column.getX() << 4) + 8.0;
                    double chunkCenterZ = (column.getZ() << 4) + 8.0;
                    if (Math.abs(chunkCenterX - player.x()) > 22.0 || Math.abs(chunkCenterZ - player.z()) > 22.0) {
                        maskUndergroundCavesInColumn(player, column);
                    }
                }
                return;
            }
            if (type == PacketType.Play.Server.UNLOAD_CHUNK) {
                WrapperPlayServerUnloadChunk unload = new WrapperPlayServerUnloadChunk(event);
                ensureWorld(player).unloadColumn(unload.getChunkX(), unload.getChunkZ());
                if (antiFreecamActive) {
                    antiFreecamService.onChunkUnloaded(player, unload.getChunkX(), unload.getChunkZ());
                }
                return;
            }
            if (type == PacketType.Play.Server.BLOCK_CHANGE) {
                WrapperPlayServerBlockChange bc = new WrapperPlayServerBlockChange(event);
                var pos = bc.getBlockPosition();
                int blockId = bc.getBlockId();
                TrackedClientWorld world = ensureWorld(player);
                if (antiXrayActive) {
                    var meta = BlockClassifier.classify(blockId);
                    if (meta.valuableHidden() && !RayTraceEngine.isBlockVisibleWithPingPadding(
                            world, player.x(), player.y() + 1.62, player.z(), 0, 0, 0,
                            player.transactions().getSmoothedRttMs(), pos.getX(), pos.getY(), pos.getZ())) {
                        antiXrayService.registerHiddenBlock(player, pos.getX(), pos.getY(), pos.getZ(), blockId);
                        bc.setBlockID(BlockClassifier.replacementIdFor(pos.getY(), meta.name()));
                    }
                }
                event.getTasksAfterSend().add(() ->
                        player.transactions().enqueueDeferred(() ->
                                world.setBlock(pos.getX(), pos.getY(), pos.getZ(), blockId)
                        )
                );
                return;
            }
            if (type == PacketType.Play.Server.MULTI_BLOCK_CHANGE) {
                WrapperPlayServerMultiBlockChange mbc = new WrapperPlayServerMultiBlockChange(event);
                var encoded = mbc.getBlocks();
                TrackedClientWorld world = ensureWorld(player);
                event.getTasksAfterSend().add(() ->
                        player.transactions().enqueueDeferred(() -> {
                            for (var eb : encoded) {
                                world.setBlock(eb.getX(), eb.getY(), eb.getZ(), eb.getBlockId());
                            }
                        })
                );
                return;
            }
            if (type == PacketType.Play.Server.BLOCK_ACTION) {
                WrapperPlayServerBlockAction ba = new WrapperPlayServerBlockAction(event);
                String name = ba.getStateType() != null ? ba.getStateType().getName() : "";
                if (name.contains("piston")) {
                    var pos = ba.getBlockPosition();
                    ensureWorld(player).markPistonActivity(pos.getX(), pos.getY(), pos.getZ(), System.currentTimeMillis());
                }
                return;
            }
        }

        if (type == PacketType.Play.Server.PLAYER_POSITION_AND_LOOK) {
            WrapperPlayServerPlayerPositionAndLook posLook = new WrapperPlayServerPlayerPositionAndLook(event);
            double tx = posLook.getX();
            double ty = posLook.getY();
            double tz = posLook.getZ();
            float tyaw = posLook.getYaw();
            float tpitch = posLook.getPitch();

            long tpNow = System.currentTimeMillis();
            boolean isSetbackTp = player.isExpectedSetbackWindow(tpNow);
            player.queuePendingTeleport(new StridePlayer.PendingTeleport(
                    posLook.getTeleportId(), tx, ty, tz, tyaw, tpitch, posLook.getRelativeMask(), isSetbackTp
            ));
            if (!isSetbackTp) {
                player.exemptions().markTeleported(tpNow);
            }
            return;
        }

        if (type == PacketType.Play.Server.ENTITY_VELOCITY) {
            WrapperPlayServerEntityVelocity vel = new WrapperPlayServerEntityVelocity(event);
            if (vel.getEntityId() == user.getEntityId()) {
                var v = vel.getVelocity();
                double vx = v.getX();
                double vy = v.getY();
                double vz = v.getZ();
                // Ignore negligible non-knockback entity velocity nudges (e.g. (0, -0.025, 0))
                if (Math.abs(vx) > 0.08 || vy > 0.12 || Math.abs(vz) > 0.08) {
                    player.transactions().sendTransaction(TransactionTracker.TransactionKind.PRE_MUTATION, null);
                    event.getTasksAfterSend().add(() ->
                            player.transactions().sendTransaction(TransactionTracker.TransactionKind.VELOCITY, () -> {
                                if (movementActive) {
                                    player.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new)
                                            .queueConfirmedVelocity(vx, vy, vz);
                                }
                            })
                    );
                }
            }
            return;
        }

        if (type == PacketType.Play.Server.EXPLOSION) {
            WrapperPlayServerExplosion exp = new WrapperPlayServerExplosion(event);
            var kb = exp.getKnockback();
            double kx = kb != null ? kb.getX() : (exp.getPlayerMotion() != null ? exp.getPlayerMotion().getX() : 0.0);
            double ky = kb != null ? kb.getY() : (exp.getPlayerMotion() != null ? exp.getPlayerMotion().getY() : 0.0);
            double kz = kb != null ? kb.getZ() : (exp.getPlayerMotion() != null ? exp.getPlayerMotion().getZ() : 0.0);
            player.transactions().sendTransaction(TransactionTracker.TransactionKind.PRE_MUTATION, null);
            event.getTasksAfterSend().add(() ->
                    player.transactions().sendTransaction(TransactionTracker.TransactionKind.VELOCITY, () -> {
                        if (movementActive && (kx != 0.0 || ky != 0.0 || kz != 0.0)) {
                            MovementState st = player.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
                            st.queueConfirmedVelocity(st.velX + kx, st.velY + ky, st.velZ + kz);
                        }
                    })
            );
            return;
        }

        if (type == PacketType.Play.Server.PLAYER_ABILITIES) {
            WrapperPlayServerPlayerAbilities ab = new WrapperPlayServerPlayerAbilities(event);
            boolean flightAllowed = ab.isFlightAllowed() || ab.isFlying() || ab.isInCreativeMode();
            player.transactions().sendTransaction(TransactionTracker.TransactionKind.PRE_MUTATION, null);
            event.getTasksAfterSend().add(() ->
                    player.transactions().sendTransaction(TransactionTracker.TransactionKind.ABILITIES, () ->
                            player.exemptions().setAllowFlight(flightAllowed)
                    )
            );
            return;
        }

        if (type == PacketType.Play.Server.ENTITY_EFFECT) {
            WrapperPlayServerEntityEffect eff = new WrapperPlayServerEntityEffect(event);
            if (eff.getEntityId() == user.getEntityId()) {
                PotionType pt = eff.getPotionType();
                int amp = eff.getEffectAmplifier() + 1;
                player.transactions().sendTransaction(TransactionTracker.TransactionKind.PRE_MUTATION, null);
                event.getTasksAfterSend().add(() ->
                        player.transactions().sendTransaction(TransactionTracker.TransactionKind.EFFECT, () -> {
                            if (movementActive) {
                                applyEffect(player.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new), pt, amp);
                            }
                        })
                );
            }
            return;
        }

        if (type == PacketType.Play.Server.REMOVE_ENTITY_EFFECT) {
            WrapperPlayServerRemoveEntityEffect eff = new WrapperPlayServerRemoveEntityEffect(event);
            if (eff.getEntityId() == user.getEntityId()) {
                PotionType pt = eff.getPotionType();
                player.transactions().sendTransaction(TransactionTracker.TransactionKind.PRE_MUTATION, null);
                event.getTasksAfterSend().add(() ->
                        player.transactions().sendTransaction(TransactionTracker.TransactionKind.EFFECT, () -> {
                            if (movementActive) {
                                applyEffect(player.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new), pt, 0);
                            }
                        })
                );
            }
            return;
        }

        if (type == PacketType.Play.Server.UPDATE_ATTRIBUTES) {
            WrapperPlayServerUpdateAttributes attr = new WrapperPlayServerUpdateAttributes(event);
            if (attr.getEntityId() == user.getEntityId()) {
                var props = attr.getProperties();
                player.transactions().sendTransaction(TransactionTracker.TransactionKind.PRE_MUTATION, null);
                event.getTasksAfterSend().add(() ->
                        player.transactions().sendTransaction(TransactionTracker.TransactionKind.ABILITIES, () -> {
                            for (var p : props) {
                                String key = p.getAttribute() != null ? p.getAttribute().getName().getKey() : p.getKey();
                                if (key == null) continue;
                                double val = p.calcValue();
                                if (movementActive) {
                                    MovementState st = player.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
                                    if (key.endsWith("movement_speed")) {
                                        st.movementSpeed = calcBaseMovementSpeed(p);
                                    }
                                    else if (key.endsWith("gravity")) st.gravity = val;
                                    else if (key.endsWith("step_height")) st.stepHeight = val;
                                    else if (key.endsWith("jump_strength")) st.jumpStrength = val;
                                    else if (key.endsWith("sneaking_speed")) st.sneakingSpeedFactor = val;
                                    else if (key.endsWith("water_movement_efficiency")) st.waterMovementEfficiency = val;
                                }
                                if (combatActive) {
                                    CombatState cst = player.getOrCreateModuleState(ModuleId.COMBAT, CombatState::new);
                                    if (key.endsWith("entity_interaction_range")) cst.entityInteractionRange = val;
                                    else if (key.endsWith("block_interaction_range")) cst.blockInteractionRange = val;
                                }
                            }
                        })
                );
            }
            return;
        }

        if (movementActive && type == PacketType.Play.Server.SET_PASSENGERS) {
            WrapperPlayServerSetPassengers passengers = new WrapperPlayServerSetPassengers(event);
            int entityId = passengers.getEntityId();
            boolean playerIsPassenger = false;
            for (int pid : passengers.getPassengers()) {
                if (pid == user.getEntityId()) {
                    playerIsPassenger = true;
                    break;
                }
            }
            boolean finalPassenger = playerIsPassenger;
            var map = playerEntityTypes.get(user.getUUID());
            MovementState.VehicleKind vk = (finalPassenger && map != null)
                    ? map.getOrDefault(entityId, MovementState.VehicleKind.OTHER)
                    : MovementState.VehicleKind.NONE;
            player.transactions().sendTransaction(TransactionTracker.TransactionKind.ABILITIES, () -> {
                MovementState st = player.getOrCreateModuleState(ModuleId.MOVEMENT, MovementState::new);
                st.vehicleKind = vk;
            });
        }
    }

    /**
     * Masks unexposed valuable blocks (all 6 neighbors opaque) inside outgoing chunk sections.
     */
    private void maskUnexposedValuablesInColumn(StridePlayer player, Column column) {
        BaseChunk[] sections = column.getChunks();
        if (sections == null) return;
        int minY = sections.length == 24 ? -64 : 0;
        int baseX = column.getX() << 4;
        int baseZ = column.getZ() << 4;

        for (int sIdx = 0; sIdx < sections.length; sIdx++) {
            BaseChunk sec = sections[sIdx];
            if (sec == null || sec.isEmpty()) continue;
            int secY = minY + (sIdx << 4);
            for (int x = 1; x < 15; x++) {
                for (int y = 1; y < 15; y++) {
                    for (int z = 1; z < 15; z++) {
                        int id = sec.getBlockId(x, y, z);
                        if (id == 0) continue;
                        var meta = BlockClassifier.classify(id);
                        if (!meta.valuableHidden()) continue;
                        if (isOpaqueInSection(sec, x + 1, y, z)
                                && isOpaqueInSection(sec, x - 1, y, z)
                                && isOpaqueInSection(sec, x, y + 1, z)
                                && isOpaqueInSection(sec, x, y - 1, z)
                                && isOpaqueInSection(sec, x, y, z + 1)
                                && isOpaqueInSection(sec, x, y, z - 1)) {
                            int wx = baseX + x;
                            int wy = secY + y;
                            int wz = baseZ + z;
                            antiXrayService.registerHiddenBlock(player, wx, wy, wz, id);
                            sec.set(x, y, z, BlockClassifier.replacementIdFor(wy, meta.name()));
                        }
                    }
                }
            }
        }
    }

    private static boolean isOpaqueInSection(BaseChunk sec, int x, int y, int z) {
        int id = sec.getBlockId(x, y, z);
        return id != 0 && BlockClassifier.classify(id).opaqueOccluder();
    }

    /**
     * Masks underground caves and sealed bases (air cavities + non-terrain blocks under a >=4-block solid roof)
     * in distant chunks as stone/deepslate so Freecam & Cave-ESP cannot inspect them.
     */
    private void maskUndergroundCavesInColumn(StridePlayer player, Column column) {
        BaseChunk[] sections = column.getChunks();
        if (sections == null) return;
        int minY = sections.length == 24 ? -64 : 0;
        int baseX = column.getX() << 4;
        int baseZ = column.getZ() << 4;

        for (int lx = 0; lx < 16; lx++) {
            for (int lz = 0; lz < 16; lz++) {
                int solidStreak = 0;
                boolean underRoof = false;
                for (int sIdx = sections.length - 1; sIdx >= 0; sIdx--) {
                    BaseChunk sec = sections[sIdx];
                    int secY = minY + (sIdx << 4);
                    if (sec == null) {
                        solidStreak = 0;
                        continue;
                    }
                    if (!underRoof && sec.isEmpty()) {
                        solidStreak = 0;
                        continue;
                    }
                    for (int ly = 15; ly >= 0; ly--) {
                        int wy = secY + ly;
                        int id = sec.getBlockId(lx, ly, lz);
                        if (!underRoof) {
                            if (id != 0 && BlockClassifier.classify(id).opaqueOccluder()) {
                                solidStreak++;
                                if (solidStreak >= 4) {
                                    underRoof = true;
                                }
                            } else {
                                solidStreak = 0;
                            }
                            continue;
                        }
                        if (id == 0 || !BlockClassifier.classify(id).naturalTerrain()) {
                            int fallback = wy < 0 ? BlockClassifier.DEEPSLATE_GLOBAL_ID : BlockClassifier.STONE_GLOBAL_ID;
                            sec.set(lx, ly, lz, fallback);
                            antiFreecamService.markMasked(player, baseX + lx, wy, baseZ + lz);
                        }
                    }
                }
            }
        }
    }

    public static void sendBlockChangeToPlayer(StridePlayer player, int x, int y, int z, int blockStateId) {
        Object channel = PacketEvents.getAPI().getProtocolManager().getChannel(player.uuid());
        if (channel == null) return;
        User user = PacketEvents.getAPI().getProtocolManager().getUser(channel);
        if (user != null) {
            user.writePacketSilently(new WrapperPlayServerBlockChange(new Vector3i(x, y, z), blockStateId));
        }
    }

    public static void hideEntityFromPlayer(StridePlayer observer, int entityId) {
        Object channel = PacketEvents.getAPI().getProtocolManager().getChannel(observer.uuid());
        if (channel == null) return;
        User user = PacketEvents.getAPI().getProtocolManager().getUser(channel);
        if (user != null) {
            user.writePacketSilently(new WrapperPlayServerDestroyEntities(entityId));
        }
    }

    public static void showEntityToPlayer(StridePlayer observer, AntiEspService.EspEntityEntry entry) {
        Object channel = PacketEvents.getAPI().getProtocolManager().getChannel(observer.uuid());
        if (channel == null) return;
        User user = PacketEvents.getAPI().getProtocolManager().getUser(channel);
        if (user != null) {
            EntityType et = EntityTypes.getById(ClientVersion.V_1_21_4, entry.rawEntityTypeId);
            if (et == null) et = EntityTypes.PLAYER;
            user.writePacketSilently(new WrapperPlayServerSpawnEntity(
                    entry.entityId,
                    Optional.ofNullable(entry.uuid),
                    et,
                    new Vector3d(entry.x, entry.y, entry.z),
                    entry.pitch,
                    entry.yaw,
                    entry.headYaw,
                    entry.data,
                    Optional.empty()
            ));
        }
    }

    private void recordPlayerReplayFrame(StridePlayer player, int actionFlag, long nowMillis) {
        boolean sneak = false, sprint = false, swim = false, glide = false;
        if (player.getModuleState(ModuleId.MOVEMENT) instanceof MovementState ms) {
            sneak = ms.sneaking;
            sprint = ms.sprinting;
            swim = ms.wasInWater && ms.sprinting;
            glide = ms.gliding;
        }
        replayService.recordFrame(
                player,
                player.x(), player.y(), player.z(),
                player.yaw(), player.pitch(),
                sneak, sprint, player.onGround(), swim, glide,
                actionFlag,
                nowMillis
        );
    }

    private TrackedClientWorld ensureWorld(StridePlayer player) {
        if (player.collisionWorld() instanceof TrackedClientWorld tcw) {
            return tcw;
        }
        TrackedClientWorld created = new TrackedClientWorld();
        player.setCollisionWorld(created);
        return created;
    }

    private EntityTracker ensureEntities(StridePlayer player) {
        EntityTracker existing = player.entityTracker();
        if (existing != null) {
            return existing;
        }
        EntityTracker created = new EntityTracker();
        player.setEntityTracker(created);
        return created;
    }

    private static MovementState.VehicleKind classifyVehicle(String key) {
        if (key.contains("boat") || key.contains("raft")) {
            return MovementState.VehicleKind.BOAT;
        }
        if (key.contains("horse") || key.contains("donkey") || key.contains("mule")
                || key.contains("camel") || key.contains("strider") || key.equals("pig")) {
            return MovementState.VehicleKind.HORSE;
        }
        return MovementState.VehicleKind.NONE;
    }

    private static void applyEffect(MovementState st, PotionType pt, int level) {
        if (pt == null) return;
        if (pt.equals(PotionTypes.SPEED)) st.speedAmp = level;
        else if (pt.equals(PotionTypes.SLOWNESS)) st.slownessAmp = level;
        else if (pt.equals(PotionTypes.JUMP_BOOST)) st.jumpBoostAmp = level;
        else if (pt.equals(PotionTypes.LEVITATION)) st.levitationAmp = level;
        else if (pt.equals(PotionTypes.SLOW_FALLING)) st.slowFalling = level > 0;
        else if (pt.equals(PotionTypes.DOLPHINS_GRACE)) st.dolphinsGrace = level > 0;
    }

    public static void sendPingToOnlinePlayer(UUID uuid, int txId) {
        Object channel = PacketEvents.getAPI().getProtocolManager().getChannel(uuid);
        if (channel == null) {
            return;
        }
        User user = PacketEvents.getAPI().getProtocolManager().getUser(channel);
        if (user != null) {
            sendSilentPing(user, txId);
        }
    }

    public static void runOnPlayerEventLoop(UUID uuid, Runnable task) {
        Object channelObj = PacketEvents.getAPI().getProtocolManager().getChannel(uuid);
        if (channelObj instanceof io.netty.channel.Channel ch) {
            if (ch.eventLoop().inEventLoop()) {
                task.run();
            } else {
                ch.eventLoop().execute(task);
            }
        }
    }

    private static void sendSilentPing(User user, int txId) {
        user.writePacketSilently(new WrapperPlayServerPing(txId));
    }

    /**
     * Evaluates movement_speed excluding client-simulated sprinting and Speed/Slowness potion modifiers
     * so PhysicsEngine never double-applies sprint (1.3x) or potion factors.
     */
    private static double calcBaseMovementSpeed(
            com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes.Property prop
    ) {
        double base = prop.getValue();
        var mods = prop.getModifiers();
        if (mods == null || mods.isEmpty()) {
            return base;
        }
        double addSum = base;
        for (var mod : mods) {
            if (isSimulatedClientSpeedModifier(mod)) continue;
            if (mod.getOperation() == com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes.PropertyModifier.Operation.ADDITION) {
                addSum += mod.getAmount();
            }
        }
        double result = addSum;
        for (var mod : mods) {
            if (isSimulatedClientSpeedModifier(mod)) continue;
            if (mod.getOperation() == com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes.PropertyModifier.Operation.MULTIPLY_BASE) {
                result += addSum * mod.getAmount();
            }
        }
        for (var mod : mods) {
            if (isSimulatedClientSpeedModifier(mod)) continue;
            if (mod.getOperation() == com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes.PropertyModifier.Operation.MULTIPLY_TOTAL) {
                result *= (1.0 + mod.getAmount());
            }
        }
        return result;
    }

    private static boolean isSimulatedClientSpeedModifier(
            com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes.PropertyModifier mod
    ) {
        if (mod.getName() != null) {
            String key = mod.getName().getKey();
            if (key.contains("sprinting") || key.equals("effect.speed") || key.equals("effect.slowness")) {
                return true;
            }
        }
        return mod.getUUID() != null && "662a6b8d-da3e-4c1c-8813-96ea6097278d".equalsIgnoreCase(mod.getUUID().toString());
    }
}
