package com.stride.anticheat.core.settings;

import com.stride.anticheat.api.ModuleId;

/**
 * Callback notified whenever a module or check changes active status via {@link SettingsService}.
 */
public interface ModuleLifecycleListener {
    void onModuleActivityChanged(ModuleId module, boolean activeAnywhere);

    void onSettingsReloaded(StrideSettingsSnapshot snapshot);
}
