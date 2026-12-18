package com.stride.anticheat.api;

import org.jetbrains.annotations.Nullable;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Static service locator for {@link StrideAPI}.
 */
public final class StrideProvider {
    private static final AtomicReference<StrideAPI> INSTANCE = new AtomicReference<>();

    private StrideProvider() {
    }

    public static void register(@Nullable StrideAPI api) {
        INSTANCE.set(api);
    }

    @Nullable
    public static StrideAPI getOrNull() {
        return INSTANCE.get();
    }

    public static StrideAPI get() {
        StrideAPI api = INSTANCE.get();
        if (api == null) {
            throw new IllegalStateException("Stride Anticheat API is not initialized yet.");
        }
        return api;
    }
}
