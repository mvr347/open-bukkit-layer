// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Optional;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.players.NameAndId;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.storage.PlayerDataStorage;
import net.minecraft.world.level.storage.TagValueOutput;

/**
 * The shadow server's {@code PlayerList.playerIo}: player data files go through Soulshale, so its
 * file stays the one truth. Loads come upgraded by Soulshale's data fixers (Mojang's DataFixer is
 * never built for it); saves change only the data of offline players (an online player's live
 * state is saved by Soulshale when it leaves), and keys Mojang's classes do not write stay in the
 * file. {@code getPlayerDir()} is the real folder, for plugins that list the saved players.
 */
final class ShadowPlayerIo extends PlayerDataStorage {
    private ShadowPlayerIo() {
        super(null, null);
        throw new AssertionError("allocated, never constructed");
    }

    @Override
    public Optional<CompoundTag> load(NameAndId nameAndId) {
        byte[] nbt = Nms.host().playerData(nameAndId.id());
        if (nbt == null) {
            return Optional.empty();
        }
        try {
            CompoundTag data =
                    NbtIo.read(new DataInputStream(new ByteArrayInputStream(nbt)), NbtAccounter.unlimitedHeap());
            // As in Paper's files: plugins (OpenInv) look for the player's world by its UUID and take a
            // player without one for a player whose world is gone. Soulshale's files name the dimension.
            var dimension = org.bukkit.NamespacedKey.fromString(data.getStringOr("Dimension", "minecraft:overworld"));
            if (dimension != null
                    && Nms.host().bukkitServer() instanceof org.bukkit.Server server
                    && server.getWorld(dimension) instanceof org.bukkit.World world) {
                data.putLong("WorldUUIDMost", world.getUID().getMostSignificantBits());
                data.putLong("WorldUUIDLeast", world.getUID().getLeastSignificantBits());
            }
            return Optional.of(data);
        } catch (IOException e) {
            Nms.host().log(NmsHost.WARN, "Cannot read the player data of " + nameAndId.name() + ": " + e);
            return Optional.empty();
        }
    }

    @Override
    public void save(Player player) {
        TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, player.registryAccess());
        player.saveWithoutId(output);
        CompoundTag data = output.buildResult();
        // Mojang leaves these out when there is nothing, and a key left out keeps what the file has: the
        // last worn item, effect or shoulder parrot a plugin took would stay there. RootVehicle and
        // ender_pearls stay on purpose: a loaded offline player never has them.
        for (String key : new String[] {"equipment", "ShoulderEntityLeft", "ShoulderEntityRight"}) {
            if (!data.contains(key)) data.put(key, new CompoundTag());
        }
        for (String key : new String[] {"active_effects", "Tags"}) {
            if (!data.contains(key)) data.put(key, new ListTag());
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            NbtIo.write(data, new DataOutputStream(bytes));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        if (!Nms.host().savePlayerData(player.getUUID(), bytes.toByteArray())) {
            Nms.host()
                    .log(
                            NmsHost.WARN,
                            "Player data of " + player.getPlainTextName()
                                    + " not saved: the player is online or joining");
        }
    }
}
