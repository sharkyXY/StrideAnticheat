package com.stride.anticheat.api.event;

import com.stride.anticheat.api.StridePunishData;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

/**
 * Fired before Stride Anticheat executes an escalation action (setback, kick, ban, ban-wave, command).
 */
public final class StridePunishEvent extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();

    private final StridePunishData data;
    private boolean cancelled;

    public StridePunishEvent(StridePunishData data, boolean isAsync) {
        super(isAsync);
        this.data = data;
    }

    public StridePunishData getData() {
        return data;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancel) {
        this.cancelled = cancel;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static @NotNull HandlerList getHandlerList() {
        return HANDLERS;
    }
}
