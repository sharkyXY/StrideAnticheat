package com.stride.anticheat.api;

import java.util.Set;

/**
 * Static metadata describing a check registered in Stride Anticheat.
 */
public record CheckDescriptor(
        String id,
        ModuleId module,
        String displayName,
        CheckMode defaultMode,
        double defaultMaxVl,
        double defaultBufferThreshold,
        double defaultBufferDecay,
        double defaultVlDecayPerSecond,
        Set<ModuleId> dependencies
) {
    public CheckDescriptor {
        dependencies = dependencies == null ? Set.of() : Set.copyOf(dependencies);
    }
}
