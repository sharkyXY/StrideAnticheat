package com.stride.anticheat.core.settings;

import com.stride.anticheat.api.ModuleId;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tracks inter-module dependencies so toggling a module warns about downstream impact.
 */
public final class ModuleDependencyGraph {
    private final Map<ModuleId, Set<ModuleId>> dependencies = new EnumMap<>(ModuleId.class);
    private final Map<ModuleId, Set<ModuleId>> reverseDependents = new EnumMap<>(ModuleId.class);

    public ModuleDependencyGraph() {
        for (ModuleId id : ModuleId.values()) {
            dependencies.put(id, EnumSet.noneOf(ModuleId.class));
            reverseDependents.put(id, EnumSet.noneOf(ModuleId.class));
        }
        // Anti-Freecam visibility/occlusion relies on Anti-ESP (entity LOS) and Anti-Xray (block/container LOS).
        declareDependency(ModuleId.ANTI_FREECAM, ModuleId.ANTI_ESP);
        declareDependency(ModuleId.ANTI_FREECAM, ModuleId.ANTI_XRAY);
        // Mitigation dampens suspected Combat cheats.
        declareDependency(ModuleId.MITIGATION, ModuleId.COMBAT);
        // ML augments Combat checks.
        declareDependency(ModuleId.ML, ModuleId.COMBAT);
    }

    public void declareDependency(ModuleId module, ModuleId requiredModule) {
        if (module == requiredModule) {
            return;
        }
        dependencies.get(module).add(requiredModule);
        reverseDependents.get(requiredModule).add(module);
    }

    public Set<ModuleId> getDirectDependencies(ModuleId module) {
        return Collections.unmodifiableSet(dependencies.get(module));
    }

    /**
     * Returns all modules that directly or transitively depend on {@code module}.
     */
    public List<ModuleId> getTransitiveDependents(ModuleId module) {
        EnumSet<ModuleId> visited = EnumSet.noneOf(ModuleId.class);
        Deque<ModuleId> queue = new ArrayDeque<>(reverseDependents.get(module));
        List<ModuleId> ordered = new ArrayList<>();
        while (!queue.isEmpty()) {
            ModuleId current = queue.poll();
            if (visited.add(current)) {
                ordered.add(current);
                queue.addAll(reverseDependents.get(current));
            }
        }
        return ordered;
    }
}
