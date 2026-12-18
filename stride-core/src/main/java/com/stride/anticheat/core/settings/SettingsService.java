package com.stride.anticheat.core.settings;

import com.stride.anticheat.api.CheckDescriptor;
import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;
import com.stride.anticheat.api.StrideEventBridge;
import com.stride.anticheat.api.StrideSettingsChangeData;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Single source of truth for all Stride settings.
 * Config reload, /ac commands, GUI, Redis sync, and Web Panel mutate state exclusively through this class.
 */
public final class SettingsService {
    private static final int MAX_AUDIT_HISTORY = 256;

    private final SettingsStore store;
    private final ModuleDependencyGraph dependencyGraph;
    private final StrideEventBridge eventBridge;
    private final AtomicReference<StrideSettingsSnapshot> snapshotRef = new AtomicReference<>();
    private final CopyOnWriteArrayList<ModuleLifecycleListener> lifecycleListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<SettingsPersistenceHook> persistenceHooks = new CopyOnWriteArrayList<>();
    private final Deque<SettingsAuditEntry> auditHistory = new ArrayDeque<>();
    private final Object writeLock = new Object();

    private Collection<CheckDescriptor> registeredChecks = List.of();

    public interface SettingsPersistenceHook {
        void onSettingChanged(SettingsAuditEntry auditEntry, StrideSettingsSnapshot newSnapshot, boolean propagateToCluster);
    }

    public SettingsService(SettingsStore store, ModuleDependencyGraph dependencyGraph, StrideEventBridge eventBridge) {
        this.store = store;
        this.dependencyGraph = dependencyGraph;
        this.eventBridge = eventBridge;
        this.snapshotRef.set(StrideSettingsSnapshot.defaults());
    }

    public void initialize(Collection<CheckDescriptor> checks) {
        synchronized (writeLock) {
            this.registeredChecks = List.copyOf(checks);
            StrideSettingsSnapshot loaded = store.load(this.registeredChecks);
            snapshotRef.set(loaded);
            notifyAllModuleStates(null, loaded);
        }
    }

    public StrideSettingsSnapshot snapshot() {
        return snapshotRef.get();
    }

    public ModuleDependencyGraph dependencyGraph() {
        return dependencyGraph;
    }

    public void addLifecycleListener(ModuleLifecycleListener listener) {
        lifecycleListeners.addIfAbsent(listener);
    }

    public void addPersistenceHook(SettingsPersistenceHook hook) {
        persistenceHooks.addIfAbsent(hook);
    }

    public MutationOutcome reloadFromStore(ActorContext actor) {
        synchronized (writeLock) {
            StrideSettingsSnapshot oldSnap = snapshotRef.get();
            StrideSettingsSnapshot loaded = store.load(registeredChecks).withRevision(oldSnap.revision() + 1);
            snapshotRef.set(loaded);
            SettingsAuditEntry entry = recordAudit(
                    loaded.revision(), actor, "reload", null,
                    "rev:" + oldSnap.revision(), "rev:" + loaded.revision(), oldSnap
            );
            notifyAllModuleStates(oldSnap, loaded);
            for (ModuleLifecycleListener listener : lifecycleListeners) {
                listener.onSettingsReloaded(loaded);
            }
            for (SettingsPersistenceHook hook : persistenceHooks) {
                hook.onSettingChanged(entry, loaded, actor.propagateToCluster());
            }
            eventBridge.fireSettingsChange(new StrideSettingsChangeData(
                    loaded.revision(), "reload", null, entry.oldValue(), entry.newValue(), actor.actorName(), actor.source()
            ));
            return new MutationOutcome(true, "Reloaded settings (revision " + loaded.revision() + ")", List.of(), loaded.revision());
        }
    }

    public MutationOutcome applyMutation(SettingsMutation mutation, ActorContext actor) {
        synchronized (writeLock) {
            StrideSettingsSnapshot oldSnap = snapshotRef.get();
            long nextRev = oldSnap.revision() + 1;

            String targetKey;
            @Nullable String worldName = null;
            String oldValue;
            String newValue;
            List<ModuleId> affectedDependents = List.of();
            StrideSettingsSnapshot nextSnap;

            switch (mutation) {
                case SettingsMutation.SetModuleEnabled m -> {
                    final String targetWorld = m.worldName();
                    worldName = targetWorld;
                    targetKey = "module." + m.module().key();
                    boolean prev = oldSnap.isModuleEnabled(m.module(), targetWorld);
                    oldValue = Boolean.toString(prev);
                    newValue = Boolean.toString(m.enabled());
                    if (!m.enabled()) {
                        affectedDependents = dependencyGraph.getTransitiveDependents(m.module()).stream()
                                .filter(dep -> oldSnap.isModuleEnabled(dep, targetWorld))
                                .toList();
                    }
                    nextSnap = applyModuleToggle(oldSnap, m.module(), m.enabled(), targetWorld).withRevision(nextRev);
                }
                case SettingsMutation.SetCheckMode m -> {
                    worldName = m.worldName();
                    CheckConfig existing = oldSnap.checks().get(m.checkId());
                    if (existing == null) {
                        return new MutationOutcome(false, "Unknown check: " + m.checkId(), List.of(), oldSnap.revision());
                    }
                    targetKey = "check." + m.checkId() + ".mode";
                    oldValue = oldSnap.effectiveCheckMode(m.checkId(), worldName).token();
                    newValue = m.mode().token();
                    nextSnap = applyCheckMode(oldSnap, m.checkId(), m.mode(), worldName).withRevision(nextRev);
                }
                case SettingsMutation.SetCheckThresholds m -> {
                    worldName = m.worldName();
                    CheckConfig existing = oldSnap.checks().get(m.checkId());
                    if (existing == null) {
                        return new MutationOutcome(false, "Unknown check: " + m.checkId(), List.of(), oldSnap.revision());
                    }
                    targetKey = "check." + m.checkId() + ".thresholds";
                    oldValue = "maxVl=" + existing.maxVl() + ",buf=" + existing.bufferThreshold();
                    nextSnap = applyCheckThresholds(oldSnap, m).withRevision(nextRev);
                    CheckConfig updated = nextSnap.effectiveCheck(m.checkId(), worldName);
                    newValue = "maxVl=" + updated.maxVl() + ",buf=" + updated.bufferThreshold();
                }
                case SettingsMutation.SetCheckParameter m -> {
                    worldName = m.worldName();
                    CheckConfig existing = oldSnap.checks().get(m.checkId());
                    if (existing == null) {
                        return new MutationOutcome(false, "Unknown check: " + m.checkId(), List.of(), oldSnap.revision());
                    }
                    targetKey = "check." + m.checkId() + ".param." + m.paramKey();
                    Object prevParam = existing.parameters().get(m.paramKey());
                    oldValue = prevParam != null ? prevParam.toString() : "<unset>";
                    newValue = String.valueOf(m.value());
                    nextSnap = applyCheckParam(oldSnap, m).withRevision(nextRev);
                }
                case SettingsMutation.ReplaceSnapshot m -> {
                    targetKey = "snapshot.replace";
                    oldValue = "rev:" + oldSnap.revision();
                    newValue = "rev:" + nextRev;
                    nextSnap = m.snapshot().withRevision(nextRev);
                }
            }

            snapshotRef.set(nextSnap);
            store.save(nextSnap);
            SettingsAuditEntry entry = recordAudit(nextRev, actor, targetKey, worldName, oldValue, newValue, oldSnap);
            notifyAllModuleStates(oldSnap, nextSnap);
            for (SettingsPersistenceHook hook : persistenceHooks) {
                hook.onSettingChanged(entry, nextSnap, actor.propagateToCluster());
            }
            eventBridge.fireSettingsChange(new StrideSettingsChangeData(
                    nextRev, targetKey, worldName, oldValue, newValue, actor.actorName(), actor.source()
            ));

            String msg = "Updated " + targetKey + (worldName != null ? " [" + worldName + "]" : "") + " -> " + newValue;
            return new MutationOutcome(true, msg, affectedDependents, nextRev);
        }
    }

    public MutationOutcome rollbackToRevision(long targetRevision, ActorContext actor) {
        synchronized (writeLock) {
            for (SettingsAuditEntry entry : auditHistory) {
                if (entry.revision() == targetRevision) {
                    return applyMutation(new SettingsMutation.ReplaceSnapshot(entry.previousSnapshot()), actor);
                }
            }
            return new MutationOutcome(false, "Revision " + targetRevision + " not found in audit history.", List.of(), snapshotRef.get().revision());
        }
    }

    public List<SettingsAuditEntry> getAuditHistory() {
        synchronized (writeLock) {
            return List.copyOf(auditHistory);
        }
    }

    private SettingsAuditEntry recordAudit(
            long revision, ActorContext actor, String targetKey,
            @Nullable String worldName, String oldValue, String newValue,
            StrideSettingsSnapshot previousSnapshot
    ) {
        SettingsAuditEntry entry = new SettingsAuditEntry(
                revision, System.currentTimeMillis(), actor.actorName(), actor.source(),
                targetKey, worldName, oldValue, newValue, previousSnapshot
        );
        auditHistory.addFirst(entry);
        while (auditHistory.size() > MAX_AUDIT_HISTORY) {
            auditHistory.removeLast();
        }
        return entry;
    }

    private void notifyAllModuleStates(@Nullable StrideSettingsSnapshot oldSnap, StrideSettingsSnapshot newSnap) {
        for (ModuleId module : ModuleId.values()) {
            boolean wasActive = oldSnap != null && oldSnap.isModuleActiveAnywhere(module);
            boolean isActive = newSnap.isModuleActiveAnywhere(module);
            if (oldSnap == null || wasActive != isActive) {
                for (ModuleLifecycleListener listener : lifecycleListeners) {
                    listener.onModuleActivityChanged(module, isActive);
                }
            }
        }
    }

    private static StrideSettingsSnapshot applyModuleToggle(StrideSettingsSnapshot snap, ModuleId module, boolean enabled, @Nullable String worldName) {
        if (worldName == null || worldName.isBlank()) {
            Map<ModuleId, Boolean> mods = new EnumMap<>(ModuleId.class);
            mods.putAll(snap.modules());
            mods.put(module, enabled);
            return snap.withContent(mods, snap.checks(), snap.worldOverrides());
        }
        Map<String, WorldOverrideConfig> worlds = new LinkedHashMap<>(snap.worldOverrides());
        WorldOverrideConfig prev = worlds.getOrDefault(worldName, WorldOverrideConfig.empty(worldName));
        Map<ModuleId, Boolean> modOverrides = new EnumMap<>(ModuleId.class);
        modOverrides.putAll(prev.moduleOverrides());
        modOverrides.put(module, enabled);
        worlds.put(worldName, new WorldOverrideConfig(worldName, modOverrides, prev.checkModeOverrides(), prev.checkMaxVlOverrides(), prev.checkParamOverrides()));
        return snap.withContent(snap.modules(), snap.checks(), worlds);
    }

    private static StrideSettingsSnapshot applyCheckMode(StrideSettingsSnapshot snap, String checkId, CheckMode mode, @Nullable String worldName) {
        if (worldName == null || worldName.isBlank()) {
            Map<String, CheckConfig> checks = new LinkedHashMap<>(snap.checks());
            checks.computeIfPresent(checkId, (k, v) -> v.withMode(mode));
            return snap.withContent(snap.modules(), checks, snap.worldOverrides());
        }
        Map<String, WorldOverrideConfig> worlds = new LinkedHashMap<>(snap.worldOverrides());
        WorldOverrideConfig prev = worlds.getOrDefault(worldName, WorldOverrideConfig.empty(worldName));
        Map<String, CheckMode> checkModes = new LinkedHashMap<>(prev.checkModeOverrides());
        checkModes.put(checkId, mode);
        worlds.put(worldName, new WorldOverrideConfig(worldName, prev.moduleOverrides(), checkModes, prev.checkMaxVlOverrides(), prev.checkParamOverrides()));
        return snap.withContent(snap.modules(), snap.checks(), worlds);
    }

    private static StrideSettingsSnapshot applyCheckThresholds(StrideSettingsSnapshot snap, SettingsMutation.SetCheckThresholds m) {
        if (m.worldName() == null || m.worldName().isBlank()) {
            Map<String, CheckConfig> checks = new LinkedHashMap<>(snap.checks());
            checks.computeIfPresent(m.checkId(), (k, v) -> v.withThresholds(m.maxVl(), m.bufferThreshold(), m.bufferDecay(), m.vlDecayPerSecond()));
            return snap.withContent(snap.modules(), checks, snap.worldOverrides());
        }
        Map<String, WorldOverrideConfig> worlds = new LinkedHashMap<>(snap.worldOverrides());
        WorldOverrideConfig prev = worlds.getOrDefault(m.worldName(), WorldOverrideConfig.empty(m.worldName()));
        Map<String, Double> maxVlOverrides = new LinkedHashMap<>(prev.checkMaxVlOverrides());
        if (m.maxVl() != null) {
            maxVlOverrides.put(m.checkId(), m.maxVl());
        }
        worlds.put(m.worldName(), new WorldOverrideConfig(m.worldName(), prev.moduleOverrides(), prev.checkModeOverrides(), maxVlOverrides, prev.checkParamOverrides()));
        return snap.withContent(snap.modules(), snap.checks(), worlds);
    }

    private static StrideSettingsSnapshot applyCheckParam(StrideSettingsSnapshot snap, SettingsMutation.SetCheckParameter m) {
        if (m.worldName() == null || m.worldName().isBlank()) {
            Map<String, CheckConfig> checks = new LinkedHashMap<>(snap.checks());
            checks.computeIfPresent(m.checkId(), (k, v) -> v.withParameter(m.paramKey(), m.value()));
            return snap.withContent(snap.modules(), checks, snap.worldOverrides());
        }
        Map<String, WorldOverrideConfig> worlds = new LinkedHashMap<>(snap.worldOverrides());
        WorldOverrideConfig prev = worlds.getOrDefault(m.worldName(), WorldOverrideConfig.empty(m.worldName()));
        Map<String, Map<String, Object>> paramOverrides = new LinkedHashMap<>(prev.checkParamOverrides());
        Map<String, Object> checkParams = new LinkedHashMap<>(paramOverrides.getOrDefault(m.checkId(), Map.of()));
        checkParams.put(m.paramKey(), m.value());
        paramOverrides.put(m.checkId(), Map.copyOf(checkParams));
        worlds.put(m.worldName(), new WorldOverrideConfig(m.worldName(), prev.moduleOverrides(), prev.checkModeOverrides(), prev.checkMaxVlOverrides(), paramOverrides));
        return snap.withContent(snap.modules(), snap.checks(), worlds);
    }

    public record MutationOutcome(
            boolean success,
            String message,
            List<ModuleId> affectedDependents,
            long revision
    ) {
    }
}
