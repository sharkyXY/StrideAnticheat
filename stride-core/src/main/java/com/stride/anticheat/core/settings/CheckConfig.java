package com.stride.anticheat.core.settings;

import com.stride.anticheat.api.CheckMode;
import com.stride.anticheat.api.ModuleId;

import java.util.List;
import java.util.Map;

/**
 * Immutable configuration for a single check.
 */
public record CheckConfig(
        String checkId,
        ModuleId module,
        CheckMode mode,
        double maxVl,
        double bufferThreshold,
        double bufferDecay,
        double vlDecayPerSecond,
        List<EscalationStep> escalations,
        Map<String, Object> parameters
) {
    public CheckConfig {
        escalations = escalations == null ? List.of() : List.copyOf(escalations);
        parameters = parameters == null ? Map.of() : Map.copyOf(parameters);
    }

    public CheckConfig withMode(CheckMode newMode) {
        return new CheckConfig(checkId, module, newMode, maxVl, bufferThreshold, bufferDecay, vlDecayPerSecond, escalations, parameters);
    }

    public CheckConfig withThresholds(Double newMaxVl, Double newBufferThreshold, Double newBufferDecay, Double newVlDecayPerSecond) {
        double resolvedMaxVl = newMaxVl != null ? newMaxVl : maxVl;
        List<EscalationStep> resolvedEscalations = escalations;
        if (newMaxVl != null && newMaxVl > 0.0 && Math.abs(newMaxVl - maxVl) > 1e-9 && !escalations.isEmpty()) {
            double ratio = maxVl > 0.0 ? resolvedMaxVl / maxVl : 1.0;
            resolvedEscalations = escalations.stream()
                    .map(step -> {
                        if (Math.abs(step.vlThreshold() - maxVl) < 1e-6) {
                            return new EscalationStep(resolvedMaxVl, step.actionType(), step.command(), step.reason());
                        }
                        double scaled = Math.max(1.0, Math.round(step.vlThreshold() * ratio * 10.0) / 10.0);
                        return new EscalationStep(Math.min(resolvedMaxVl, scaled), step.actionType(), step.command(), step.reason());
                    })
                    .toList();
        }
        return new CheckConfig(
                checkId,
                module,
                mode,
                resolvedMaxVl,
                newBufferThreshold != null ? newBufferThreshold : bufferThreshold,
                newBufferDecay != null ? newBufferDecay : bufferDecay,
                newVlDecayPerSecond != null ? newVlDecayPerSecond : vlDecayPerSecond,
                resolvedEscalations,
                parameters
        );
    }

    public CheckConfig withParameter(String key, Object value) {
        var copy = new java.util.LinkedHashMap<>(parameters);
        copy.put(key, value);
        return new CheckConfig(checkId, module, mode, maxVl, bufferThreshold, bufferDecay, vlDecayPerSecond, escalations, copy);
    }

    public double getDoubleParam(String key, double fallback) {
        Object val = parameters.get(key);
        return val instanceof Number n ? n.doubleValue() : fallback;
    }

    public int getIntParam(String key, int fallback) {
        Object val = parameters.get(key);
        return val instanceof Number n ? n.intValue() : fallback;
    }

    public boolean getBooleanParam(String key, boolean fallback) {
        Object val = parameters.get(key);
        return val instanceof Boolean b ? b : fallback;
    }
}
