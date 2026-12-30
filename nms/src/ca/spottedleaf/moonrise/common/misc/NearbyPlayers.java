// SPDX-License-Identifier: Apache-2.0
package ca.spottedleaf.moonrise.common.misc;

/**
 * Paper's lists of the players near each chunk: only the names of its lists, which bot plugins read
 * when they start. Soulshale keeps such lists itself.
 */
public final class NearbyPlayers {
    private NearbyPlayers() {}

    /** Paper's lists, in its order. */
    public enum NearbyMapType {
        GENERAL,
        GENERAL_SMALL,
        GENERAL_REALLY_SMALL,
        TICK_VIEW_DISTANCE,
        VIEW_DISTANCE,
        SPAWN_RANGE
    }
}
