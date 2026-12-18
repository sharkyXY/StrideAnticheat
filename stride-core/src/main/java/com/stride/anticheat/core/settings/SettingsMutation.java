package com.stride.anticheat.core.settings;

import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;
import org.jetbrains.annotations.Nullable;

/**
 * Strongly-typed settings mutation routed exclusively through {@link SettingsService}.
 */
public sealed interface SettingsMutation permits
        SettingsMutation.SetModuleEnabled,
        SettingsMutation.SetCheckMode,
        SettingsMutation.SetCheckThresholds,
        SettingsMutation.SetCheckParameter,
        SettingsMutation.ReplaceSnapshot {

    record SetModuleEnabled(ModuleId module, boolean enabled, @Nullable String worldName) implements SettingsMutation {
    }

    record SetCheckMode(String checkId, CheckMode mode, @Nullable String worldName) implements SettingsMutation {
    }

    record SetCheckThresholds(
            String checkId,
            @Nullable Double maxVl,
            @Nullable Double bufferThreshold,
            @Nullable Double bufferDecay,
            @Nullable Double vlDecayPerSecond,
            @Nullable String worldName
    ) implements SettingsMutation {
    }

    record SetCheckParameter(String checkId, String paramKey, Object value, @Nullable String worldName) implements SettingsMutation {
    }

    record ReplaceSnapshot(StrideSettingsSnapshot snapshot) implements SettingsMutation {
    }
}
