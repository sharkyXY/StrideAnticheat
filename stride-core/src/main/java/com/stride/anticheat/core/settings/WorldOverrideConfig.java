package com.stride.anticheat.core.settings;

import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;

import java.util.Map;

/**
 * Per-world overrides for modules, checks, thresholds, and custom parameters.
 */
public record WorldOverrideConfig(
        String worldName,
        Map<ModuleId, Boolean> moduleOverrides,
        Map<String, CheckMode> checkModeOverrides,
        Map<String, Double> checkMaxVlOverrides,
        Map<String, Map<String, Object>> checkParamOverrides
) {
    public WorldOverrideConfig {
        moduleOverrides = moduleOverrides == null ? Map.of() : Map.copyOf(moduleOverrides);
        checkModeOverrides = checkModeOverrides == null ? Map.of() : Map.copyOf(checkModeOverrides);
        checkMaxVlOverrides = checkMaxVlOverrides == null ? Map.of() : Map.copyOf(checkMaxVlOverrides);
        checkParamOverrides = checkParamOverrides == null ? Map.of() : Map.copyOf(checkParamOverrides);
    }

    public static WorldOverrideConfig empty(String worldName) {
        return new WorldOverrideConfig(worldName, Map.of(), Map.of(), Map.of(), Map.of());
    }
}
