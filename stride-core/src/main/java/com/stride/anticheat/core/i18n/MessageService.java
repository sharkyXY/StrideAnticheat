package com.stride.anticheat.core.i18n;

import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Localization service supporting Russian (ru) and English (en) messages.
 */
public final class MessageService {
    private final Path dataFolder;
    private final Yaml yaml;
    private final AtomicReference<Map<String, String>> activeBundle = new AtomicReference<>(Map.of());
    private volatile String activeLocale = "ru";

    public MessageService(Path dataFolder) {
        this.dataFolder = dataFolder;
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setPrettyFlow(true);
        this.yaml = new Yaml(new SafeConstructor(new LoaderOptions()), new org.yaml.snakeyaml.representer.Representer(options), options);
    }

    public void load(String locale) {
        this.activeLocale = normalizeLocale(locale);
        ensureDefaultFile("ru", defaultRuMessages());
        ensureDefaultFile("en", defaultEnMessages());

        Map<String, String> defaults = "en".equals(activeLocale) ? defaultEnMessages() : defaultRuMessages();
        Map<String, String> merged = new LinkedHashMap<>(defaults);
        Path file = dataFolder.resolve("messages_" + activeLocale + ".yml");
        if (Files.exists(file)) {
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                Object loaded = yaml.load(reader);
                if (loaded instanceof Map<?, ?> map) {
                    for (Map.Entry<?, ?> entry : map.entrySet()) {
                        if (entry.getKey() != null && entry.getValue() != null) {
                            merged.put(entry.getKey().toString(), entry.getValue().toString());
                        }
                    }
                }
            } catch (IOException ignored) {
            }
        }
        activeBundle.set(Map.copyOf(merged));
    }

    public String format(String key, Map<String, String> placeholders) {
        String template = activeBundle.get().getOrDefault(key, key);
        if (placeholders == null || placeholders.isEmpty()) {
            return template;
        }
        String result = template;
        for (Map.Entry<String, String> entry : placeholders.entrySet()) {
            result = result.replace("{" + entry.getKey() + "}", entry.getValue());
        }
        return result;
    }

    public String getRaw(String key) {
        return activeBundle.get().getOrDefault(key, key);
    }

    public String locale() {
        return activeLocale;
    }

    private void ensureDefaultFile(String locale, Map<String, String> defaults) {
        Path file = dataFolder.resolve("messages_" + locale + ".yml");
        if (Files.exists(file)) {
            return;
        }
        try {
            Files.createDirectories(dataFolder);
            try (Writer writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                yaml.dump(new LinkedHashMap<>(defaults), writer);
            }
        } catch (IOException ignored) {
        }
    }

    private static String normalizeLocale(String locale) {
        if (locale == null) {
            return "ru";
        }
        String lower = locale.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("en") ? "en" : "ru";
    }

    private static Map<String, String> defaultRuMessages() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("prefix", "<gradient:#38bdf8:#6366f1><bold>Stride</bold></gradient> <dark_gray>»</dark_gray> ");
        m.put("no-permission", "<red>Недостаточно прав.</red>");
        m.put("player-only", "<red>Команда доступна только игрокам.</red>");
        m.put("player-not-found", "<red>Игрок <white>{player}</white> не найден.</red>");
        m.put("alerts-enabled", "<green>Оповещения античита <bold>включены</bold>.</green>");
        m.put("alerts-disabled", "<yellow>Оповещения античита <bold>выключены</bold>.</yellow>");
        m.put("alert-format", "<gray>[<aqua>{server}</aqua>]</gray> <white>{player}</white> <gray>провалил</gray> <red>{check}</red> <dark_gray>[{mode}]</dark_gray> <yellow>VL {vl}/{max_vl}</yellow> <gray>({ping}ms)</gray> <dark_gray>- {details}</dark_gray>");
        m.put("reload-success", "<green>Конфигурация и сообщения перезагружены (ревизия #{revision}).</green>");
        m.put("toggle-success", "<green>Настройка <white>{target}</white> изменена на <aqua>{value}</aqua> (ревизия #{revision}).</green>");
        m.put("toggle-dependency-warning", "<gold>Внимание! От этого модуля зависят: <white>{dependents}</white>. Они перестанут работать корректно.</gold>");
        m.put("toggle-invalid", "<red>Неизвестный модуль или проверка: <white>{target}</white>. Использование: /ac toggle <модуль|проверка> <on|off|alerts> [мир]</red>");
        m.put("logs-empty", "<gray>У игрока <white>{player}</white> нет записанных нарушений.</gray>");
        m.put("logs-header", "<aqua>Последние нарушения игрока <white>{player}</white> (стр. {page}):</aqua>");
        m.put("logs-entry", "<gray>• [{time}] <red>{check}</red> VL={vl} ({ping}ms) - {details}</gray>");
        m.put("record-started", "<green>Запись ML-датасета для <white>{player}</white> (<aqua>{label}</aqua>) начата -> <gray>{file}</gray></green>");
        m.put("record-stopped", "<yellow>Запись ML-датасета для <white>{player}</white> остановлена (сохранено событий: <white>{count}</white>).</yellow>");
        m.put("record-not-active", "<gray>Для игрока <white>{player}</white> сейчас не ведётся запись датасета.</gray>");
        m.put("record-invalid", "<red>Использование: /ac record <игрок> <legit|cheat|stop></red>");
        return m;
    }

    private static Map<String, String> defaultEnMessages() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("prefix", "<gradient:#38bdf8:#6366f1><bold>Stride</bold></gradient> <dark_gray>»</dark_gray> ");
        m.put("no-permission", "<red>You do not have permission.</red>");
        m.put("player-only", "<red>This command can only be used by players.</red>");
        m.put("player-not-found", "<red>Player <white>{player}</white> was not found.</red>");
        m.put("alerts-enabled", "<green>Anticheat alerts <bold>enabled</bold>.</green>");
        m.put("alerts-disabled", "<yellow>Anticheat alerts <bold>disabled</bold>.</yellow>");
        m.put("alert-format", "<gray>[<aqua>{server}</aqua>]</gray> <white>{player}</white> <gray>failed</gray> <red>{check}</red> <dark_gray>[{mode}]</dark_gray> <yellow>VL {vl}/{max_vl}</yellow> <gray>({ping}ms)</gray> <dark_gray>- {details}</dark_gray>");
        m.put("reload-success", "<green>Configuration and messages reloaded (revision #{revision}).</green>");
        m.put("toggle-success", "<green>Updated <white>{target}</white> to <aqua>{value}</aqua> (revision #{revision}).</green>");
        m.put("toggle-dependency-warning", "<gold>Warning! Dependent modules affected: <white>{dependents}</white>. They will lose required functionality.</gold>");
        m.put("toggle-invalid", "<red>Unknown module or check: <white>{target}</white>. Usage: /ac toggle <module|check> <on|off|alerts> [world]</red>");
        m.put("logs-empty", "<gray>No recorded violations for <white>{player}</white>.</gray>");
        m.put("logs-header", "<aqua>Recent violations for <white>{player}</white> (page {page}):</aqua>");
        m.put("logs-entry", "<gray>• [{time}] <red>{check}</red> VL={vl} ({ping}ms) - {details}</gray>");
        m.put("record-started", "<green>Started ML dataset recording for <white>{player}</white> (<aqua>{label}</aqua>) -> <gray>{file}</gray></green>");
        m.put("record-stopped", "<yellow>Stopped ML dataset recording for <white>{player}</white> (events captured: <white>{count}</white>).</yellow>");
        m.put("record-not-active", "<gray>No active ML dataset recording for <white>{player}</white>.</gray>");
        m.put("record-invalid", "<red>Usage: /ac record <player> <legit|cheat|stop></red>");
        return m;
    }
}
