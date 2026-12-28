// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.apis;

/** Something a call of a tool can be bound to ({@link Tool#heeds}). */
public enum Bound {
    /**
     * The agent acts for a player ({@link ToolOffer.Call#player}): the tool does what this player could do
     * themself and never more. Their limits, their land and their rights count; a right of an operator that
     * passes protection does not. What still runs stops when the player leaves.
     */
    PLAYER("player"),
    /** Nothing outside an area may change ({@link ToolOffer.Call#area}). */
    AREA("area"),
    /**
     * Only so many blocks may change ({@link ToolOffer.Call#blocks}). A call that would change more is refused
     * or stops there.
     */
    BLOCKS("blocks");

    /** The field of a call that says it. */
    final String word;

    Bound(String word) {
        this.word = word;
    }
}
