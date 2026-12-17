// SPDX-License-Identifier: Apache-2.0
package io.papermc.paper.configuration;

/** Minimal Paper global configuration compatibility stub (used by LoveTweaks). */
public class GlobalConfiguration {
    private static final GlobalConfiguration INSTANCE = new GlobalConfiguration();
    public UnsupportedSettings unsupportedSettings = new UnsupportedSettings();

    public static GlobalConfiguration get() {
        return INSTANCE;
    }

    public static class UnsupportedSettings {
        public boolean updateEquipmentOnPlayerActions = true;
    }
}
