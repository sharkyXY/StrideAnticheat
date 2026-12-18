package com.stride.anticheat.core.player;

import com.stride.anticheat.api.ModuleId;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntConsumer;

/**
 * Lock-free registry of online {@link StridePlayer} instances.
 */
public final class PlayerRegistry {
    private final ConcurrentHashMap<UUID, StridePlayer> players = new ConcurrentHashMap<>();

    public StridePlayer getOrCreate(UUID uuid, String name, int protocolVersion, String worldName, @Nullable IntConsumer pingSender) {
        return players.compute(uuid, (id, existing) -> {
            if (existing != null) {
                existing.setName(name);
                existing.setProtocolVersion(protocolVersion);
                existing.setWorldName(worldName);
                return existing;
            }
            return new StridePlayer(id, name, protocolVersion, worldName, pingSender);
        });
    }

    @Nullable
    public StridePlayer get(UUID uuid) {
        return players.get(uuid);
    }

    @Nullable
    public StridePlayer getByName(String name) {
        for (StridePlayer player : players.values()) {
            if (player.name().equalsIgnoreCase(name)) {
                return player;
            }
        }
        return null;
    }

    @Nullable
    public StridePlayer remove(UUID uuid) {
        StridePlayer removed = players.remove(uuid);
        if (removed != null) {
            removed.transactions().clear();
        }
        return removed;
    }

    public void purgeModuleState(ModuleId module) {
        for (StridePlayer player : players.values()) {
            player.clearModuleState(module);
        }
    }

    public Collection<StridePlayer> all() {
        return Collections.unmodifiableCollection(players.values());
    }

    public int count() {
        return players.size();
    }
}
