package com.stride.anticheat.core.violations;

import com.stride.anticheat.core.settings.CheckConfig;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe per-player violation level and buffer tracker with time-based decay.
 */
public final class ViolationTracker {
    public static final class CheckViolationState {
        private double vl;
        private double buffer;
        private long lastUpdateMillis;
        private long lastFlagMillis;
        private double lastTriggeredEscalationVl = -1.0;

        public synchronized double getVl(double decayPerSecond, long nowMillis) {
            applyDecay(decayPerSecond, nowMillis);
            return vl;
        }

        public synchronized double getBuffer() {
            return buffer;
        }

        public synchronized FlagEvaluation recordSample(
                CheckConfig config,
                double bufferIncrement,
                double vlIncrement,
                long nowMillis
        ) {
            applyDecay(config.vlDecayPerSecond(), nowMillis);
            buffer += bufferIncrement;
            if (buffer < config.bufferThreshold()) {
                return new FlagEvaluation(false, vl, buffer, false);
            }
            // Keep residual excess buffer while preventing unbounded runaway
            buffer = Math.max(0.0, buffer - config.bufferThreshold() * 0.5);
            vl += vlIncrement;
            lastFlagMillis = nowMillis;
            return new FlagEvaluation(true, vl, buffer, true);
        }

        public synchronized void decayBuffer(double amount) {
            if (amount > 0.0 && buffer > 0.0) {
                buffer = Math.max(0.0, buffer - amount);
            }
        }

        public synchronized boolean tryAdvanceEscalation(double thresholdVl) {
            if (thresholdVl > lastTriggeredEscalationVl) {
                lastTriggeredEscalationVl = thresholdVl;
                return true;
            }
            return false;
        }

        public synchronized void reset() {
            this.vl = 0.0;
            this.buffer = 0.0;
            this.lastTriggeredEscalationVl = -1.0;
        }

        private void applyDecay(double decayPerSecond, long nowMillis) {
            if (lastUpdateMillis > 0L && nowMillis > lastUpdateMillis && decayPerSecond > 0.0 && vl > 0.0) {
                double elapsedSec = (nowMillis - lastUpdateMillis) / 1000.0;
                vl = Math.max(0.0, vl - elapsedSec * decayPerSecond);
                if (vl == 0.0) {
                    lastTriggeredEscalationVl = -1.0;
                }
            }
            lastUpdateMillis = nowMillis;
        }
    }

    public record FlagEvaluation(
            boolean flagged,
            double currentVl,
            double currentBuffer,
            boolean newlyTriggered
    ) {
    }

    private final Map<String, CheckViolationState> states = new ConcurrentHashMap<>();

    public CheckViolationState stateFor(String checkId) {
        return states.computeIfAbsent(checkId, ignored -> new CheckViolationState());
    }

    public double getTotalVl(Map<String, CheckConfig> checks, long nowMillis) {
        double sum = 0.0;
        for (Map.Entry<String, CheckViolationState> entry : states.entrySet()) {
            CheckConfig cfg = checks.get(entry.getKey());
            double decay = cfg != null ? cfg.vlDecayPerSecond() : 0.0;
            sum += entry.getValue().getVl(decay, nowMillis);
        }
        return sum;
    }

    public Map<String, CheckViolationState> snapshotStates() {
        return Map.copyOf(states);
    }

    public void clear() {
        states.clear();
    }
}
