// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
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
public final class ShadowPlayerIo extends PlayerDataStorage {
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
        if (!Nms.host().savePlayerData(player.getUUID(), bytes(data), gone(data))) {
            Nms.host()
                    .log(
                            NmsHost.WARN,
                            "Player data of " + player.getPlainTextName()
                                    + " not saved: the player is online or joining");
        }
    }

    /**
     * A plugin's {@code Util.safeReplaceFile} (OpenInv saves players that way): a player's data goes
     * through Soulshale, whose own last save of the player may not be in the file yet.
     */
    static boolean replaced(Path file, Path with) {
        java.io.File folder = Nms.host().playerDataDir();
        String name = file.getFileName().toString();
        if (folder == null
                || name.length() != 40
                || !name.endsWith(".dat")
                || !file.toAbsolutePath()
                        .normalize()
                        .getParent()
                        .equals(folder.toPath().toAbsolutePath().normalize())) {
            return false;
        }
        try {
            UUID player = UUID.fromString(name.substring(0, 36));
            CompoundTag data = NbtIo.readCompressed(with, NbtAccounter.unlimitedHeap());
            if (!Nms.host().playerFileReplaced(player, bytes(data), gone(data))) return false;
        } catch (IllegalArgumentException | IOException e) {
            return false; // no player's file, or no data: Mojang's method decides
        }
        try {
            Files.deleteIfExists(with);
        } catch (IOException e) {
            Nms.host().log(NmsHost.WARN, "Cannot delete " + with + ": " + e);
        }
        return true;
    }

    /**
     * The keys Mojang's classes read of a player and leave out of what they save when it has none.
     * A key that is missing in a save keeps what the file has, for the sake of keys nobody here knows,
     * so these are named as gone: on Paper the respawn point or the last worn item a plugin took is not
     * in the file any more. {@code RootVehicle} and {@code ender_pearls} are not among them on purpose:
     * a loaded offline player never has them. The self test compares this with what Mojang reads.
     */
    private static final List<String> LEFT_OUT = List.of(
            "CustomName",
            "CustomNameVisible",
            "Glowing",
            "HasVisualFire",
            "LastDeathLocation",
            "NoGravity",
            "ShoulderEntityLeft",
            "ShoulderEntityRight",
            "Silent",
            "Tags",
            "Team",
            "TicksFrozen",
            "active_effects",
            "current_explosion_impact_pos",
            "data",
            "entered_nether_pos",
            "equipment",
            "invulnerable_time",
            "last_explosion_impact_pos",
            "last_hurt_by_mob",
            "last_hurt_by_player",
            "last_hurt_by_player_memory_time",
            "locator_bar_icon",
            "post_effects",
            "previousPlayerGameType",
            "raid_omen_position",
            "respawn",
            "sleeping_pos",
            "ticks_since_last_hurt_by_mob");

    /** What a player's whole data does not have, though Mojang's classes would read it. */
    private static List<String> gone(CompoundTag data) {
        return LEFT_OUT.stream().filter(key -> !data.contains(key)).toList();
    }

    private static byte[] bytes(CompoundTag data) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            NbtIo.write(data, new DataOutputStream(bytes));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return bytes.toByteArray();
    }
}
