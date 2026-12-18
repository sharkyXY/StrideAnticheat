package com.stride.anticheat.paper.world;

import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.logging.Logger;

/**
 * Audits Paper's native anti-xray, feature-seeds, packet-limiter, and Velocity bot-guard delegation.
 */
public final class PaperConfigAuditor {
    private PaperConfigAuditor() {
    }

    public static void audit(Path serverRoot, Logger logger, boolean velocityNetworkMode, boolean botGuardEnabled) {
        Yaml yaml = new Yaml(new SafeConstructor(new LoaderOptions()));

        if (velocityNetworkMode && botGuardEnabled) {
            logger.warning("[Stride Audit] velocity-network-mode=true while BotGuard is enabled. "
                    + "In Velocity networks it is recommended to leave bot mitigation to proxy plugins like Sonar and keep botguard=false.");
        }

        Path worldDefaults = serverRoot.resolve("config").resolve("paper-world-defaults.yml");
        if (Files.exists(worldDefaults)) {
            try (Reader reader = Files.newBufferedReader(worldDefaults, StandardCharsets.UTF_8)) {
                Object loaded = yaml.load(reader);
                if (loaded instanceof Map<?, ?> root) {
                    if (!readNestedBool(root, "anticheat", "anti-xray", "enabled")) {
                        logger.warning("[Stride Audit] Paper native anti-xray is disabled in config/paper-world-defaults.yml. "
                                + "Enable anticheat.anti-xray.enabled=true for defense-in-depth with Stride RayTrace.");
                    }
                    if (!readNestedBool(root, "feature-seeds", "generate-random-seeds-for-all")) {
                        logger.warning("[Stride Audit] feature-seeds.generate-random-seeds-for-all is false in config/paper-world-defaults.yml. "
                                + "Set it to true to protect against SeedCrackerX.");
                    }
                }
            } catch (Exception e) {
                logger.fine("Could not audit paper-world-defaults.yml: " + e.getMessage());
            }
        }

        Path globalConfig = serverRoot.resolve("config").resolve("paper-global.yml");
        if (Files.exists(globalConfig)) {
            try (Reader reader = Files.newBufferedReader(globalConfig, StandardCharsets.UTF_8)) {
                Object loaded = yaml.load(reader);
                if (loaded instanceof Map<?, ?> root) {
                    Object maxRate = readNested(root, "packet-limiter", "all-packets", "max-packet-rate");
                    if (!(maxRate instanceof Number n) || n.doubleValue() <= 0.0 || n.doubleValue() > 800.0) {
                        logger.warning("[Stride Audit] Paper packet-limiter.all-packets.max-packet-rate in config/paper-global.yml "
                                + "is unset or >800. Recommended <=500 so Paper drops floods before plugin handlers.");
                    }
                }
            } catch (Exception e) {
                logger.fine("Could not audit paper-global.yml: " + e.getMessage());
            }
        }
    }

    private static Object readNested(Map<?, ?> root, String... keys) {
        Object cur = root;
        for (String key : keys) {
            if (!(cur instanceof Map<?, ?> m)) {
                return null;
            }
            cur = m.get(key);
        }
        return cur;
    }

    private static boolean readNestedBool(Map<?, ?> root, String... keys) {
        return readNested(root, keys) instanceof Boolean b && b;
    }
}
