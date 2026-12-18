package com.stride.anticheat.api.event;

import com.stride.anticheat.api.StrideFlagData;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

/**
 * Fired when a check detects a violation above its buffer threshold.
 * May be fired asynchronously on Netty/worker threads or on a region thread; inspect {@link #isAsynchronous()}.
 */
public final class StrideFlagEvent extends Event implements Cancellable {
    private static final HandlerList HANDLERS = new HandlerList();

    private final StrideFlagData data;
    private boolean cancelled;

    public StrideFlagEvent(StrideFlagData data, boolean isAsync) {
        super(isAsync);
        this.data = data;
    }

    public StrideFlagData getData() {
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
