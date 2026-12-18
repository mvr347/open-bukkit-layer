// SPDX-License-Identifier: Apache-2.0
package io.papermc.paper.configuration;

/** Minimal Paper world configuration compatibility stub (used by ItemsAdder's anti-xray check). */
public class WorldConfiguration {
    public Anticheat anticheat = new Anticheat();

    public static class Anticheat {
        public AntiXray antiXray = new AntiXray();

        public static class AntiXray {
            public boolean enabled = false;
        }
    }
}
