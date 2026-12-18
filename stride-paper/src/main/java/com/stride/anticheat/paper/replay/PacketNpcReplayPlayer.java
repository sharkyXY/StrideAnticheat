package com.stride.anticheat.paper.replay;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.pose.EntityPose;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.player.GameMode;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityAnimation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoRemove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.stride.anticheat.core.replay.ReplayFrame;
import com.stride.anticheat.core.replay.ReplayRecording;
import com.stride.anticheat.paper.scheduler.SchedulerAdapter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Packet-level NPC replay viewer. Spawns and animates a client-side Player NPC directly
 * via PacketEvents without mutating Bukkit/Folia server entities.
 */
public final class PacketNpcReplayPlayer {
    private static final AtomicInteger NEXT_ENTITY_ID = new AtomicInteger(-900_000);

    private static final class PlaybackSession {
        final UUID viewerUuid;
        final UUID npcUuid;
        final int entityId;
        final ReplayRecording recording;
        volatile int frameIndex;
        volatile boolean active = true;

        PlaybackSession(UUID viewerUuid, UUID npcUuid, int entityId, ReplayRecording recording) {
            this.viewerUuid = viewerUuid;
            this.npcUuid = npcUuid;
            this.entityId = entityId;
            this.recording = recording;
        }
    }

    private final SchedulerAdapter scheduler;
    private final ConcurrentHashMap<UUID, PlaybackSession> activeSessions = new ConcurrentHashMap<>();

    public PacketNpcReplayPlayer(SchedulerAdapter scheduler) {
        this.scheduler = scheduler;
        // 20 Hz frame stepper
        scheduler.runAsyncTimer(this::stepAll, 50L, 50L);
    }

    public boolean startReplay(Player viewer, ReplayRecording recording) {
        stopReplay(viewer.getUniqueId());
        if (recording.frames() == null || recording.frames().isEmpty()) {
            return false;
        }
        ReplayFrame first = recording.frames().getFirst();
        World world = Bukkit.getWorld(recording.worldName());
        if (world != null && viewer.getWorld().equals(world)) {
            double distSq = viewer.getLocation().distanceSquared(new Location(world, first.x(), first.y(), first.z()));
            if (distSq > 48.0 * 48.0) {
                scheduler.runForEntity(viewer, () ->
                        viewer.teleportAsync(new Location(world, first.x(), first.y() + 1.5, first.z(), first.yaw(), first.pitch()))
                );
            }
        }

        User user = resolveUser(viewer.getUniqueId());
        if (user == null) {
            return false;
        }

        UUID npcUuid = UUID.randomUUID();
        int entityId = NEXT_ENTITY_ID.decrementAndGet();
        String npcName = ("Replay_" + recording.playerName());
        if (npcName.length() > 16) {
            npcName = npcName.substring(0, 16);
        }

        UserProfile profile = new UserProfile(npcUuid, npcName);
        WrapperPlayServerPlayerInfoUpdate.PlayerInfo info = new WrapperPlayServerPlayerInfoUpdate.PlayerInfo(
                profile,
                true,
                0,
                GameMode.SURVIVAL,
                Component.text("[Replay] " + recording.playerName(), NamedTextColor.AQUA),
                null
        );
        user.writePacketSilently(new WrapperPlayServerPlayerInfoUpdate(
                EnumSet.of(
                        WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER,
                        WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_GAME_MODE,
                        WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_LISTED,
                        WrapperPlayServerPlayerInfoUpdate.Action.UPDATE_DISPLAY_NAME
                ),
                info
        ));
        user.writePacketSilently(new WrapperPlayServerSpawnEntity(
                entityId,
                Optional.of(npcUuid),
                EntityTypes.PLAYER,
                new Vector3d(first.x(), first.y(), first.z()),
                first.pitch(),
                first.yaw(),
                first.yaw(),
                0,
                Optional.empty()
        ));

        PlaybackSession session = new PlaybackSession(viewer.getUniqueId(), npcUuid, entityId, recording);
        activeSessions.put(viewer.getUniqueId(), session);
        return true;
    }

    public boolean stopReplay(UUID viewerUuid) {
        PlaybackSession removed = activeSessions.remove(viewerUuid);
        if (removed == null) {
            return false;
        }
        removed.active = false;
        User user = resolveUser(viewerUuid);
        if (user != null) {
            user.writePacketSilently(new WrapperPlayServerDestroyEntities(removed.entityId));
            user.writePacketSilently(new WrapperPlayServerPlayerInfoRemove(removed.npcUuid));
        }
        return true;
    }

    public boolean isWatching(UUID viewerUuid) {
        return activeSessions.containsKey(viewerUuid);
    }

    private void stepAll() {
        if (activeSessions.isEmpty()) {
            return;
        }
        for (PlaybackSession session : activeSessions.values()) {
            if (!session.active) continue;
            Player viewer = Bukkit.getPlayer(session.viewerUuid);
            User user = resolveUser(session.viewerUuid);
            if (viewer == null || !viewer.isOnline() || user == null) {
                stopReplay(session.viewerUuid);
                continue;
            }
            List<ReplayFrame> frames = session.recording.frames();
            int idx = session.frameIndex++;
            if (idx >= frames.size()) {
                stopReplay(session.viewerUuid);
                viewer.sendMessage(Component.text("[Stride Replay] Playback finished (" + frames.size() + " frames).", NamedTextColor.GREEN));
                continue;
            }

            ReplayFrame f = frames.get(idx);
            user.writePacketSilently(new WrapperPlayServerEntityTeleport(
                    session.entityId,
                    new Vector3d(f.x(), f.y(), f.z()),
                    f.yaw(),
                    f.pitch(),
                    f.onGround()
            ));
            user.writePacketSilently(new WrapperPlayServerEntityHeadLook(session.entityId, f.yaw()));

            byte sharedFlags = 0;
            if (f.sneaking()) sharedFlags |= 0x02;
            if (f.sprinting()) sharedFlags |= 0x08;
            if (f.swimming()) sharedFlags |= 0x10;
            if (f.gliding()) sharedFlags |= (byte) 0x80;

            EntityPose pose = EntityPose.STANDING;
            if (f.gliding()) pose = EntityPose.FALL_FLYING;
            else if (f.swimming()) pose = EntityPose.SWIMMING;
            else if (f.sneaking()) pose = EntityPose.CROUCHING;

            user.writePacketSilently(new WrapperPlayServerEntityMetadata(
                    session.entityId,
                    List.of(
                            new EntityData<>(0, EntityDataTypes.BYTE, sharedFlags),
                            new EntityData<>(6, EntityDataTypes.ENTITY_POSE, pose)
                    )
            ));

            if (f.actionFlag() == ReplayFrame.ACTION_SWING || f.actionFlag() == ReplayFrame.ACTION_ATTACK) {
                user.writePacketSilently(new WrapperPlayServerEntityAnimation(
                        session.entityId,
                        WrapperPlayServerEntityAnimation.EntityAnimationType.SWING_MAIN_ARM
                ));
            }
        }
    }

    private static User resolveUser(UUID uuid) {
        Object channel = PacketEvents.getAPI().getProtocolManager().getChannel(uuid);
        if (channel == null) {
            return null;
        }
        return PacketEvents.getAPI().getProtocolManager().getUser(channel);
    }
}
