package com.stride.anticheat.api;

/**
 * Platform bridge invoked by stride-core to fire Paper/Folia events without depending on Bukkit APIs.
 */
public interface StrideEventBridge {
    StrideEventBridge NO_OP = new StrideEventBridge() {
        @Override
        public boolean fireFlag(StrideFlagData data) {
            return true;
        }

        @Override
        public boolean firePunish(StridePunishData data) {
            return true;
        }

        @Override
        public void fireSettingsChange(StrideSettingsChangeData data) {
        }
    };

    /**
     * @return true if the flag should proceed (not cancelled by listeners).
     */
    boolean fireFlag(StrideFlagData data);

    /**
     * @return true if the punishment should proceed (not cancelled by listeners).
     */
    boolean firePunish(StridePunishData data);

    void fireSettingsChange(StrideSettingsChangeData data);
}
