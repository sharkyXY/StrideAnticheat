package com.stride.anticheat.paper.bridge;

import com.stride.anticheat.api.StrideEventBridge;
import com.stride.anticheat.api.StrideFlagData;
import com.stride.anticheat.api.StridePunishData;
import com.stride.anticheat.api.StrideSettingsChangeData;
import com.stride.anticheat.api.event.StrideFlagEvent;
import com.stride.anticheat.api.event.StridePunishEvent;
import com.stride.anticheat.api.event.StrideSettingsChangeEvent;
import org.bukkit.Bukkit;

/**
 * Bridges pure-Java core events to Bukkit/Paper/Folia event listeners.
 */
public final class PaperEventBridge implements StrideEventBridge {
    @Override
    public boolean fireFlag(StrideFlagData data) {
        StrideFlagEvent event = new StrideFlagEvent(data, !Bukkit.isPrimaryThread());
        Bukkit.getPluginManager().callEvent(event);
        return !event.isCancelled();
    }

    @Override
    public boolean firePunish(StridePunishData data) {
        StridePunishEvent event = new StridePunishEvent(data, !Bukkit.isPrimaryThread());
        Bukkit.getPluginManager().callEvent(event);
        return !event.isCancelled();
    }

    @Override
    public void fireSettingsChange(StrideSettingsChangeData data) {
        StrideSettingsChangeEvent event = new StrideSettingsChangeEvent(data, !Bukkit.isPrimaryThread());
        Bukkit.getPluginManager().callEvent(event);
    }
}
