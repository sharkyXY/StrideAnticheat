package com.stride.anticheat.api;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Logical feature modules in Stride Anticheat that can be toggled independently at runtime.
 */
public enum ModuleId {
    MOVEMENT("movement", "Movement"),
    COMBAT("combat", "Combat"),
    WORLD("world", "World"),
    INVENTORY("inventory", "Inventory"),
    BAD_PACKETS("badpackets", "BadPackets"),
    ANTI_XRAY("antixray", "Anti-Xray"),
    ANTI_ESP("antiesp", "Anti-ESP"),
    ANTI_FREECAM("antifreecam", "Anti-Freecam"),
    EXPLOIT_GUARD("exploitguard", "ExploitGuard"),
    BOT_GUARD("botguard", "BotGuard"),
    ML("ml", "ML"),
    MITIGATION("mitigation", "Mitigation"),
    BAN_WAVES("banwaves", "BanWaves"),
    REPLAY("replay", "Replay"),
    DISCORD_WEBHOOK("discord", "DiscordWebhook");

    private final String key;
    private final String displayName;

    ModuleId(String key, String displayName) {
        this.key = key;
        this.displayName = displayName;
    }

    public String key() {
        return key;
    }

    public String displayName() {
        return displayName;
    }

    @Nullable
    public static ModuleId fromKey(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT)
                .replace("-", "")
                .replace("_", "");
        for (ModuleId value : values()) {
            if (value.key.equals(normalized) || value.name().toLowerCase(Locale.ROOT).replace("_", "").equals(normalized)) {
                return value;
            }
        }
        return null;
    }
}
