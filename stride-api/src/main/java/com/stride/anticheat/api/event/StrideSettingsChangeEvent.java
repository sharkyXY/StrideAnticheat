package com.stride.anticheat.api.event;

import com.stride.anticheat.api.StrideSettingsChangeData;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

/**
 * Fired after a setting, module state, or check mode is mutated through SettingsService.
 */
public final class StrideSettingsChangeEvent extends Event {
    private static final HandlerList HANDLERS = new HandlerList();

    private final StrideSettingsChangeData data;

    public StrideSettingsChangeEvent(StrideSettingsChangeData data, boolean isAsync) {
        super(isAsync);
        this.data = data;
    }

    public StrideSettingsChangeData getData() {
        return data;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static @NotNull HandlerList getHandlerList() {
        return HANDLERS;
    }
}
