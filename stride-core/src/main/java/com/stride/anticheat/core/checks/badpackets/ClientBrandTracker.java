package com.stride.anticheat.core.checks.badpackets;

import com.stride.anticheat.core.player.StridePlayer;
import com.stride.anticheat.core.violations.FlagService;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Extracts client brand, registered plugin channels, and Forge/Fabric mod signals.
 * Strictly informational (alerts/telemetry only; never triggers bans).
 */
public final class ClientBrandTracker {
    private final FlagService flagService;

    public ClientBrandTracker(FlagService flagService) {
        this.flagService = flagService;
    }

    public void handlePluginMessage(StridePlayer player, String channel, byte[] data) {
        if (channel == null || data == null || data.length == 0) {
            return;
        }
        if ("minecraft:brand".equals(channel) || "MC|Brand".equals(channel)) {
            String brand = readVarIntPrefixedString(data);
            if (!brand.isBlank()) {
                player.setClientBrand(brand);
                String lower = brand.toLowerCase(Locale.ROOT);
                if (!lower.equals("vanilla")) {
                    flagService.flag(player, "badpackets.client_info", 1.0, 0.0, "brand=" + brand);
                }
            }
            return;
        }
        if ("minecraft:register".equals(channel) || "REGISTER".equals(channel)) {
            String raw = new String(data, StandardCharsets.UTF_8);
            StringBuilder modSignals = new StringBuilder();
            for (String ch : raw.split("\0")) {
                if (ch.isBlank()) continue;
                player.addChannel(ch);
                String lower = ch.toLowerCase(Locale.ROOT);
                if (lower.startsWith("fml:") || lower.startsWith("forge:") || lower.startsWith("fabric:")
                        || lower.contains("lunar") || lower.contains("badlion") || lower.contains("feather")
                        || lower.contains("meteor") || lower.contains("wurst") || lower.contains("liquid")) {
                    if (!modSignals.isEmpty()) modSignals.append(",");
                    modSignals.append(ch);
                }
            }
            if (!modSignals.isEmpty()) {
                flagService.flag(player, "badpackets.client_info", 1.0, 0.0, "channels=" + modSignals);
            }
            return;
        }
        if (channel.toLowerCase(Locale.ROOT).startsWith("fml:") || channel.toLowerCase(Locale.ROOT).startsWith("fabric:")) {
            player.addChannel(channel);
        }
    }

    /**
     * Reads a Minecraft VarInt-length-prefixed UTF-8 string safely.
     */
    public static String readVarIntPrefixedString(byte[] data) {
        int idx = 0;
        int len = 0;
        int shift = 0;
        while (idx < data.length && idx < 5) {
            byte b = data[idx++];
            len |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                break;
            }
            shift += 7;
        }
        if (len <= 0 || idx + len > data.length) {
            return new String(data, StandardCharsets.UTF_8).trim();
        }
        return new String(data, idx, len, StandardCharsets.UTF_8).trim();
    }
}
