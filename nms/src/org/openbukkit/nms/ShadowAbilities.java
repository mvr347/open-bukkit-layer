// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.UUID;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Player;

/**
 * {@code Player.getAbilities()} of a player's mirror: the speeds a plugin sets there are the
 * player's in Soulshale (builder mods set the flying speed without {@code onUpdateAbilities()}).
 */
public final class ShadowAbilities extends Abilities {
    private final UUID player;

    private ShadowAbilities(UUID player) {
        this.player = player;
    }

    static void install(Player mirror) {
        ShadowAbilities abilities = new ShadowAbilities(mirror.getUUID());
        abilities.apply(mirror.getAbilities().pack());
        Fields.set(mirror, Player.class, "abilities", abilities);
    }

    @Override
    public void setFlyingSpeed(float value) {
        super.setFlyingSpeed(value);
        Nms.host().setSpeed(player, true, value);
    }

    @Override
    public void setWalkingSpeed(float value) {
        super.setWalkingSpeed(value);
        Nms.host().setSpeed(player, false, value);
    }
}
