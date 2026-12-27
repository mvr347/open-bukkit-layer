// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.UseCooldown;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Sign;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.sign.Side;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulPlayers;
import org.openbukkit.jvm.Native;

/**
 * What one player alone sees through {@code soulshale.players} 1.4: fake blocks, signs and
 * equipment, its item cooldowns, books and sign editors opened by plugins.
 */
public interface VPlayerFakes extends Player {
    // ----- Fake blocks

    /** Sends block states to this player only, 4096 per call ({@code players.send_block_changes}). */
    private void sendBlocks(List<int[]> changes) {
        var s = Native.scratch();
        MemorySegment player = s.uuid(getUniqueId());
        for (int from = 0; from < changes.size(); from += 4096) {
            int n = Math.min(4096, changes.size() - from);
            MemorySegment data = s.alloc(SoulPlayers.BlockChange.SIZE * n);
            for (int i = 0; i < n; i++) {
                int[] c = changes.get(from + i);
                long at = i * SoulPlayers.BlockChange.SIZE;
                long pos = at + SoulPlayers.BlockChange.pos;
                data.set(JAVA_INT, pos + SoulCore.BlockPos.x, c[0]);
                data.set(JAVA_INT, pos + SoulCore.BlockPos.y, c[1]);
                data.set(JAVA_INT, pos + SoulCore.BlockPos.z, c[2]);
                data.set(JAVA_INT, at + SoulPlayers.BlockChange.state, c[3]);
            }
            SoulPlayers.send_block_changes(Native.plugin, player, s.items(data, n));
        }
    }

    private static int[] change(int x, int y, int z, BlockData data) {
        return new int[] {x, y, z, ((VBlockData) Objects.requireNonNull(data, "block")).stateId()};
    }

    @Override
    default void sendBlockChange(Location at, BlockData data) {
        Objects.requireNonNull(at, "location");
        sendBlocks(List.of(change(at.getBlockX(), at.getBlockY(), at.getBlockZ(), data)));
    }

    @Override
    @SuppressWarnings("deprecation")
    default void sendBlockChange(Location at, Material material, byte data) {
        sendBlockChange(at, material.createBlockData());
    }

    @Override
    default void sendBlockChanges(Collection<org.bukkit.block.BlockState> blocks) {
        List<int[]> changes = new ArrayList<>(blocks.size());
        for (org.bukkit.block.BlockState b : blocks) {
            changes.add(change(b.getX(), b.getY(), b.getZ(), b.getBlockData()));
        }
        sendBlocks(changes);
    }

    @Override
    default void sendMultiBlockChange(Map<? extends io.papermc.paper.math.Position, BlockData> blocks) {
        List<int[]> changes = new ArrayList<>(blocks.size());
        blocks.forEach((p, d) -> changes.add(change(p.blockX(), p.blockY(), p.blockZ(), d)));
        sendBlocks(changes);
    }

    // ----- Fake signs

    /** {@code players.send_sign}: the front's four lines as JSON texts. */
    private void sendSign(Location loc, List<String> json, DyeColor color, boolean glowing) {
        Objects.requireNonNull(loc, "Location cannot be null");
        Objects.requireNonNull(color, "DyeColor cannot be null");
        if (json.size() < 4) {
            throw new IllegalArgumentException("Must have at least 4 lines");
        }
        var s = Native.scratch();
        MemorySegment lines = s.alloc(SoulCore.Text.SIZE * 4);
        for (int i = 0; i < 4; i++) {
            MemorySegment.copy(EntityApi.json(s, json.get(i)), 0, lines, i * SoulCore.Text.SIZE, SoulCore.Text.SIZE);
        }
        MemorySegment spec = s.alloc(SoulPlayers.SignSpec.SIZE);
        spec.set(JAVA_INT, SoulPlayers.SignSpec.size, (int) SoulPlayers.SignSpec.SIZE);
        MemorySegment.copy(s.items(lines, 4), 0, spec, SoulPlayers.SignSpec.front, SoulCore.Items.SIZE);
        MemorySegment.copy(s.items(lines, 0), 0, spec, SoulPlayers.SignSpec.back, SoulCore.Items.SIZE);
        MemorySegment.copy(
                s.str(color.name().toLowerCase(Locale.ROOT)), 0, spec, SoulPlayers.SignSpec.color, SoulCore.Str.SIZE);
        spec.set(JAVA_INT, SoulPlayers.SignSpec.flags, glowing ? SoulPlayers.SIGN_FLAG_GLOWING : 0);
        SoulPlayers.send_sign(
                Native.plugin, s.uuid(getUniqueId()), s.pos(loc.getBlockX(), loc.getBlockY(), loc.getBlockZ()), spec);
    }

    @Override
    default void sendSignChange(Location loc, List<? extends Component> lines, DyeColor color, boolean glowing) {
        List<String> json = new ArrayList<>(4);
        for (Component c : lines == null ? Collections.nCopies(4, Component.empty()) : lines) {
            json.add(Texts.json(c == null ? Component.empty() : c));
        }
        sendSign(loc, json, color, glowing);
    }

    @Override
    default void sendSignChange(Location loc, String[] lines, DyeColor color, boolean glowing) {
        String[] own = lines == null ? new String[4] : lines;
        List<String> json = new ArrayList<>(own.length);
        for (String line : own) {
            json.add(Texts.legacyJson(line == null ? "" : line));
        }
        sendSign(loc, json, color, glowing);
    }

    // ----- Fake equipment

    private static int slot(EquipmentSlot slot) {
        return switch (Objects.requireNonNull(slot, "slot")) {
            case HAND -> SoulPlayers.EQUIPMENT_SLOT_MAINHAND;
            case OFF_HAND -> SoulPlayers.EQUIPMENT_SLOT_OFFHAND;
            case FEET -> SoulPlayers.EQUIPMENT_SLOT_FEET;
            case LEGS -> SoulPlayers.EQUIPMENT_SLOT_LEGS;
            case CHEST -> SoulPlayers.EQUIPMENT_SLOT_CHEST;
            case HEAD -> SoulPlayers.EQUIPMENT_SLOT_HEAD;
            case BODY -> SoulPlayers.EQUIPMENT_SLOT_BODY;
            case SADDLE -> SoulPlayers.EQUIPMENT_SLOT_SADDLE;
        };
    }

    /** A new stack handle of a Bukkit stack (the empty stack for null or air). */
    private static long handle(ItemStack item) {
        return item == null || item.isEmpty() ? SoulCore.ITEM_STACK_EMPTY : Api.stack(VItemStack.snbt(item));
    }

    @Override
    default void sendEquipmentChange(LivingEntity entity, EquipmentSlot slot, ItemStack item) {
        sendEquipmentChange(entity, Collections.singletonMap(slot, item));
    }

    @Override
    default void sendEquipmentChange(LivingEntity entity, Map<EquipmentSlot, ItemStack> items) {
        if (entity == null) throw new IllegalArgumentException("Entity cannot be null");
        if (items == null) throw new IllegalArgumentException("items cannot be null");
        if (items.isEmpty()) {
            throw new IllegalArgumentException("items cannot be empty");
        }
        int id = entity.getEntityId();
        var s = Native.scratch();
        MemorySegment data = s.alloc(SoulPlayers.EquipmentItem.SIZE * items.size());
        long[] handles = new long[items.size()];
        int i = 0;
        try {
            for (Map.Entry<EquipmentSlot, ItemStack> e : items.entrySet()) {
                long at = i * SoulPlayers.EquipmentItem.SIZE;
                handles[i] = handle(e.getValue());
                data.set(JAVA_INT, at + SoulPlayers.EquipmentItem.slot, slot(e.getKey()));
                data.set(JAVA_LONG, at + SoulPlayers.EquipmentItem.stack, handles[i]);
                i++;
            }
            SoulPlayers.send_equipment(Native.plugin, s.uuid(getUniqueId()), id, s.items(data, i));
        } finally {
            for (long h : handles) {
                Api.release(h);
            }
        }
    }

    // ----- Saved data

    /**
     * As Paper: the saved position replaces the live one without a teleport, and the player is
     * back at its place with the client's next packet. A move event's {@code from} stays where
     * the last one left the player.
     */
    @Override
    default void loadData() {
        VPlayer player = (VPlayer) this;
        player.requireSession();
        org.bukkit.Location live = player.getLocation();
        org.bukkit.Location from =
                player.moveEventAt != null && live.equals(player.movePacketTo) ? player.moveEventAt : live;
        playerData(false);
        player.moveEventAt = from;
        player.movePacketTo = player.getLocation();
    }

    @Override
    default void saveData() {
        playerData(true);
    }

    private void playerData(boolean save) {
        VPlayer player = (VPlayer) this;
        player.requireSession();
        String what = save ? "Player.saveData" : "Player.loadData";
        var uuid = Native.scratch().uuid(getUniqueId());
        Ctx.check(save ? SoulPlayers.save_live(Ctx.current(), uuid) : SoulPlayers.load_data(Ctx.current(), uuid), what);
    }

    // ----- Item cooldowns

    /** The cooldown group of a stack: its {@code use_cooldown} group, else the item id. */
    private static String group(ItemStack item) {
        Objects.requireNonNull(item, "item");
        UseCooldown cooldown = item.getData(DataComponentTypes.USE_COOLDOWN);
        Key group = cooldown == null ? null : cooldown.cooldownGroup();
        return group != null ? group.asString() : item.getType().getKey().toString();
    }

    private int cooldown(String group) {
        return ((VPlayer) this).live(() -> {
            var s = Native.scratch();
            MemorySegment out = s.alloc(4);
            Ctx.check(
                    SoulPlayers.cooldown(Ctx.current(), s.uuid(getUniqueId()), s.str(group), out),
                    "Player.getCooldown");
            return out.get(JAVA_INT, 0);
        });
    }

    private void cooldown(org.bukkit.Material material, String group, int ticks) {
        if (ticks < 0) {
            throw new IllegalArgumentException("Cannot have negative cooldown");
        }
        PaperRefusals.syncEvent(material != null ? "PlayerItemCooldownEvent" : "PlayerItemGroupCooldownEvent");
        VPlayer player = (VPlayer) this;
        player.change(() -> {
            int set = ApiEvents.cooldown(this, material, group, ticks);
            if (set < 0) {
                return;
            }
            player.requireSession();
            var s = Native.scratch();
            Ctx.check(
                    SoulPlayers.set_cooldown(Ctx.current(), s.uuid(getUniqueId()), s.str(group), set),
                    "Player.setCooldown");
        });
    }

    private static String group(Material material) {
        Objects.requireNonNull(material, "Material cannot be null");
        if (!material.isItem()) {
            throw new IllegalArgumentException("Material " + material + " is not an item");
        }
        return material.getKey().toString();
    }

    @Override
    default boolean hasCooldown(Material material) {
        return getCooldown(material) > 0;
    }

    @Override
    default int getCooldown(Material material) {
        return cooldown(group(material));
    }

    @Override
    default void setCooldown(Material material, int ticks) {
        cooldown(material, group(material), ticks);
    }

    @Override
    default boolean hasCooldown(ItemStack item) {
        return getCooldown(item) > 0;
    }

    @Override
    default int getCooldown(ItemStack item) {
        return cooldown(group(item));
    }

    @Override
    default void setCooldown(ItemStack item, int ticks) {
        cooldown(item.getType(), group(item), ticks);
    }

    @Override
    default int getCooldown(Key key) {
        return cooldown(Objects.requireNonNull(key, "key").asString());
    }

    @Override
    default void setCooldown(Key key, int ticks) {
        cooldown(null, Objects.requireNonNull(key, "key").asString(), ticks);
    }

    // ----- Books and sign editors

    @Override
    default void openBook(net.kyori.adventure.inventory.Book book) {
        Objects.requireNonNull(book, "book");
        ItemStack item = new ItemStack(Material.WRITTEN_BOOK);
        org.bukkit.inventory.meta.BookMeta meta = (org.bukkit.inventory.meta.BookMeta) item.getItemMeta();
        meta.title(book.title());
        meta.author(book.author());
        meta.pages(book.pages());
        item.setItemMeta(meta);
        openBook(item);
    }

    @Override
    default void openBook(ItemStack book) {
        Objects.requireNonNull(book, "book");
        if (book.getType() != Material.WRITTEN_BOOK && book.getType() != Material.WRITABLE_BOOK) {
            throw new IllegalArgumentException("Book must be Material.WRITTEN_BOOK or Material.WRITABLE_BOOK");
        }
        UUID uuid = getUniqueId();
        String snbt = VItemStack.snbt(book);
        ((VPlayer) this)
                .request(
                        () -> {
                            long stack = Api.stack(snbt);
                            try {
                                return SoulPlayers.open_book(
                                        Ctx.current(), Native.scratchKept().uuid(uuid), stack);
                            } finally {
                                Api.release(stack);
                            }
                        },
                        "Player.openBook");
    }

    private void openSign(int x, int y, int z, Side side) {
        UUID uuid = getUniqueId();
        boolean front = Objects.requireNonNull(side, "side") == Side.FRONT;
        ((VPlayer) this)
                .request(
                        () -> {
                            var s = Native.scratch();
                            return SoulPlayers.open_sign(Ctx.current(), s.uuid(uuid), s.pos(x, y, z), front ? 1 : 0);
                        },
                        "Player.openSign");
    }

    @Override
    default void openSign(Sign sign, Side side) {
        if (sign == null) {
            throw new IllegalArgumentException("sign == null");
        }
        if (side == null) {
            throw new IllegalArgumentException("side == null");
        }
        if (!sign.isPlaced()) {
            throw new IllegalArgumentException("Sign must be placed");
        }
        if (!sign.getWorld().equals(getWorld())) {
            throw new IllegalArgumentException("Sign must be in the same world as player is in");
        }
        if (!ApiEvents.signOpened(this, sign, side)) {
            return;
        }
        if (sign.getWorld() != getWorld()) {
            throw new IllegalStateException("Player changed worlds while opening the sign");
        }
        openSign(sign.getX(), sign.getY(), sign.getZ(), side);
    }

    @Override
    default void openVirtualSign(io.papermc.paper.math.Position pos, Side side) {
        Objects.requireNonNull(pos, "Position cannot be null");
        openSign(pos.blockX(), pos.blockY(), pos.blockZ(), side);
    }
}
