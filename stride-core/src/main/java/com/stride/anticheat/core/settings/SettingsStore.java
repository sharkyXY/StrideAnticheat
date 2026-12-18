package com.stride.anticheat.core.settings;

import com.stride.anticheat.api.CheckDescriptor;

import java.util.Collection;

/**
 * Persistence contract for reading and saving the unified settings snapshot.
 */
public interface SettingsStore {
    StrideSettingsSnapshot load(Collection<CheckDescriptor> registeredChecks);

    void save(StrideSettingsSnapshot snapshot);
}
