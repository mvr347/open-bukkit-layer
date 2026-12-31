// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.AbstractList;
import java.util.List;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

/**
 * What the members Paper adds to Mojang's classes call ({@code org.openbukkit.nms.boot.MojangLoader}
 * generates them): {@code Entity.getBukkitEntity()}, {@code Level.getWorld()},
 * {@code Level.getCraftServer()}, {@code MinecraftServer.getServer()}, the Bukkit views of
 * menus and the contents lists of containers.
 */
public final class PaperBridge {
    private PaperBridge() {}

    public static Object bukkitEntity(Object entity) {
        Object own = Own.FIELD.get((net.minecraft.world.entity.Entity) entity);
        if (own == null) return Nms.host().bukkitEntity(entity);
        if (entity instanceof net.minecraft.server.level.ServerPlayer player) LeftPlayers.use(player);
        return own;
    }

    /** The object {@link #bukkitEntity} gives from now on, unless a plugin put its own there. */
    static void keepBukkitEntity(net.minecraft.world.entity.Entity entity, Object bukkit) {
        if (Own.FIELD.get(entity) == null) Own.FIELD.set(entity, bukkit);
    }

    /**
     * {@code ServerPlayer.addAdditionalSaveData(output)}: on Paper, plugins' persistent data and what
     * Paper keeps of an entity go with it. OpenInv leaves them out of what it saves otherwise.
     */
    public static void playerSaved(Object player, Object output) {
        var kept = Nms.host().playerKeys(Own.FIELD.get((net.minecraft.world.entity.Entity) player));
        kept.forEach((key, value) -> ((net.minecraft.world.level.storage.ValueOutput) output)
                .store(key, net.minecraft.util.ExtraCodecs.NBT, value));
    }

    /** Whether {@code Util.safeReplaceFile(file, with, backup)} has nothing left to do ({@link ShadowPlayerIo#replaced}). */
    public static boolean fileReplaced(java.nio.file.Path file, java.nio.file.Path with) {
        return ShadowPlayerIo.replaced(file, with);
    }

    /**
     * Paper's {@code Entity.bukkitEntity} field: a plugin that puts its own {@code CraftPlayer}
     * there (OpenInv, for the players it loads) gets it back from {@code getBukkitEntity()}.
     */
    private static final class Own {
        static final java.lang.invoke.VarHandle FIELD;

        static {
            try {
                Class<?> type = Class.forName(
                        "org.bukkit.craftbukkit.entity.CraftEntity",
                        false,
                        net.minecraft.world.entity.Entity.class.getClassLoader());
                FIELD = java.lang.invoke.MethodHandles.publicLookup()
                        .findVarHandle(net.minecraft.world.entity.Entity.class, "bukkitEntity", type);
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }
    }

    /** Paper's {@code ServerGamePacketListenerImpl.getCraftPlayer()}: the player's Bukkit object. */
    public static Object craftPlayer(Object listener) {
        return bukkitEntity(((net.minecraft.server.network.ServerGamePacketListenerImpl) listener).player);
    }

    /**
     * Paper's {@code ServerGamePacketListenerImpl.internalTeleport(Location)}: the server moves
     * the player in its world, without a teleport event (the location's world is not used).
     */
    public static void internalTeleport(Object listener, Object location) {
        org.bukkit.Location l = (org.bukkit.Location) location;
        teleport(
                ((net.minecraft.server.network.ServerGamePacketListenerImpl) listener).player,
                l.getX(),
                l.getY(),
                l.getZ(),
                l.getYaw(),
                l.getPitch());
    }

    /** Paper's {@code internalTeleport(PositionMoveRotation, Set<Relative>)}: as above, relative to where the player is. */
    @SuppressWarnings("unchecked")
    public static void internalTeleport(Object listener, Object pos, Object relatives) {
        var player = ((net.minecraft.server.network.ServerGamePacketListenerImpl) listener).player;
        var to = net.minecraft.world.entity.PositionMoveRotation.calculateAbsolute(
                net.minecraft.world.entity.PositionMoveRotation.of(player),
                (net.minecraft.world.entity.PositionMoveRotation) pos,
                (java.util.Set<net.minecraft.world.entity.Relative>) relatives);
        teleport(player, to.position().x, to.position().y, to.position().z, to.yRot(), to.xRot());
    }

    private static void teleport(
            net.minecraft.server.level.ServerPlayer player, double x, double y, double z, float yaw, float pitch) {
        player.snapTo(x, y, z, yaw, pitch);
        if (player.level() instanceof ShadowLevel level) {
            Nms.host().internalTeleport(player.getUUID(), level.dimensionName(), x, y, z, yaw, pitch);
        }
    }

    /** {@code ServerPlayer.resetSentInfo()}: Soulshale sends the player's client its state again. */
    public static void resetSentInfo(Object player) {
        Nms.host().resendState(((net.minecraft.world.entity.Entity) player).getUUID());
    }

    /**
     * {@code Entity.setInvisible(invisible)} after Mojang's own: on a mirror, Soulshale's entity
     * gets the flag, as Paper's entity would (GSit hides a player it shows lying as an NPC).
     */
    public static void invisible(Object entity, boolean invisible) {
        if (Mirrors.isMirror((net.minecraft.world.entity.Entity) entity)) {
            Nms.host().setInvisible(entity, invisible);
        }
    }

    /** {@code Entity.setGlowingTag(glowing)} after Mojang's own: on a mirror, Soulshale's entity gets the tag. */
    public static void glowingTag(Object entity, boolean glowing) {
        if (Mirrors.isMirror((net.minecraft.world.entity.Entity) entity)) {
            Nms.host().setGlowingTag(entity, glowing);
        }
    }

    /**
     * Paper's {@code ServerGamePacketListenerImpl.handleCommand(command)}: the player runs the
     * command (with or without its slash) as if the client sent it, command events included.
     */
    public static void handleCommand(Object listener, Object command) {
        String c = (String) command;
        ((org.bukkit.entity.Player) craftPlayer(listener)).chat(c.startsWith("/") ? c : "/" + c);
    }

    /**
     * Paper's {@code ServerGamePacketListenerImpl.chat(message, signed, async)}: the player says
     * the message as if the client sent it (chat events, then everyone gets it). With {@code
     * async} on any thread, without it refused off the main thread.
     */
    public static void chat(Object listener, Object message, boolean async) {
        Object player = craftPlayer(listener);
        if (async) {
            Nms.host().say(player, (String) message);
        } else {
            ((org.bukkit.entity.Player) player).chat((String) message);
        }
    }

    /**
     * Paper's {@code DiscardedPayload.codec(id, max)}: the payload of a channel Mojang's code does
     * not know keeps its bytes ({@code data}, at most {@code max}) where Mojang's skips them, so
     * plugins send and read custom payloads through Mojang's packets.
     */
    public static Object discardedCodec(Object id, int max) {
        return net.minecraft.network.codec.StreamCodec.<net.minecraft.network.FriendlyByteBuf, Object>of(
                (buf, payload) -> {
                    byte[] data = (byte[]) Discarded.DATA.get(payload);
                    if (data != null) {
                        buf.writeBytes(data);
                    }
                },
                buf -> {
                    int n = buf.readableBytes();
                    if (n > max) {
                        throw new IllegalArgumentException("Payload may not be larger than " + max + " bytes");
                    }
                    byte[] data = new byte[n];
                    buf.readBytes(data);
                    try {
                        return Discarded.NEW.invoke(id, data);
                    } catch (Throwable t) {
                        throw new IllegalStateException(t);
                    }
                });
    }

    /** Paper's {@code new DiscardedPayload(id, data)}: a custom payload Mojang's code does not know. */
    static net.minecraft.network.protocol.common.custom.CustomPacketPayload discarded(
            net.minecraft.resources.Identifier id, byte[] data) {
        try {
            return (net.minecraft.network.protocol.common.custom.CustomPacketPayload) Discarded.NEW.invoke(id, data);
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /** Paper's {@code DiscardedPayload.data()}: the bytes of a custom payload Mojang's code does not know. */
    static byte[] discardedData(Object payload) {
        return (byte[]) Discarded.DATA.get(payload);
    }

    /** The members {@code org.openbukkit.nms.boot.MojangLoader} adds to {@code DiscardedPayload}. */
    private static final class Discarded {
        static final java.lang.invoke.VarHandle DATA;
        static final java.lang.invoke.MethodHandle NEW;

        static {
            try {
                var lookup = java.lang.invoke.MethodHandles.publicLookup();
                Class<?> type = net.minecraft.network.protocol.common.custom.DiscardedPayload.class;
                DATA = lookup.findVarHandle(type, "data", byte[].class);
                NEW = lookup.findConstructor(
                                type,
                                java.lang.invoke.MethodType.methodType(
                                        void.class, net.minecraft.resources.Identifier.class, byte[].class))
                        .asType(java.lang.invoke.MethodType.methodType(Object.class, Object.class, byte[].class));
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }
    }

    public static Object bukkitWorld(Object level) {
        return Nms.host().bukkitWorld(((Level) level).dimension().identifier().toString());
    }

    public static Object bukkitServer(Object level) {
        return Nms.host().bukkitServer();
    }

    /** CraftBukkit's {@code CommandSourceStack.getBukkitSender()}. */
    public static Object bukkitSender(Object stack) {
        return Nms.host().bukkitSender(stack);
    }

    /**
     * {@code BlockEntity.loadWithComponents(input)} or {@code loadCustomOnly} has changed a block entity: it keeps Bukkit's
     * persistent data ({@code PublicBukkitValues}) of {@code input}; one of a shadow level goes
     * back to Soulshale.
     */
    public static void blockEntityLoaded(Object entity, Object input) {
        var blockEntity = (net.minecraft.world.level.block.entity.BlockEntity) entity;
        BukkitValues.FIELD.set(
                blockEntity,
                ((net.minecraft.world.level.storage.ValueInput) input)
                        .read(BukkitValues.KEY, net.minecraft.nbt.CompoundTag.CODEC)
                        .orElse(null));
        if (blockEntity.getLevel() instanceof ShadowLevel level) {
            level.saveBlockEntity(blockEntity);
        }
    }

    /**
     * The parts of {@code ClientboundLevelChunkPacketData(chunk)} when the server has them ready:
     * heightmaps, section data and block entities; null when Mojang's constructor reads the chunk.
     */
    public static Object[] chunkPacketData(Object chunk) {
        ChunkPacketData data = chunk instanceof ShadowChunk shadow ? shadow.packetData() : null;
        return data == null ? null : new Object[] {data.heightmaps(), data.sections(), data.blockEntities()};
    }

    /** A block entity took the data of an item ({@code applyComponents}): one of a shadow level goes to Soulshale. */
    public static void blockEntityApplied(Object entity) {
        var blockEntity = (net.minecraft.world.level.block.entity.BlockEntity) entity;
        if (blockEntity.getLevel() instanceof ShadowLevel level) {
            level.saveBlockEntity(blockEntity);
        }
    }

    /** {@code BlockEntity.saveWithoutMetadata(output)}: Bukkit's persistent data goes with it, as on Paper. */
    public static void blockEntitySaved(Object entity, Object output) {
        var values = (net.minecraft.nbt.CompoundTag) BukkitValues.FIELD.get(entity);
        if (values != null && !values.isEmpty()) {
            ((net.minecraft.world.level.storage.ValueOutput) output)
                    .store(BukkitValues.KEY, net.minecraft.nbt.CompoundTag.CODEC, values);
        }
    }

    /** The field {@code MojangLoader} adds to {@code BlockEntity} for its persistent data. */
    static final class BukkitValues {
        static final String KEY = "PublicBukkitValues";
        static final java.lang.invoke.VarHandle FIELD;

        static {
            try {
                FIELD = java.lang.invoke.MethodHandles.publicLookup()
                        .findVarHandle(
                                net.minecraft.world.level.block.entity.BlockEntity.class,
                                "openbukkitBukkitValues",
                                net.minecraft.nbt.CompoundTag.class);
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }
    }

    public static Object server() {
        return Nms.server();
    }

    /** Paper's {@code markDirty}: the value is sent again with the next data update. */
    @SuppressWarnings("unchecked")
    public static void markDirty(Object data, Object accessor) {
        SynchedEntityData d = (SynchedEntityData) data;
        EntityDataAccessor<Object> a = (EntityDataAccessor<Object>) accessor;
        d.set(a, d.get(a), true);
    }

    /**
     * Paper's {@code Ingredient.ofStacks(stacks)}: an ingredient of the stacks' items that keeps
     * the stacks ({@code openbukkitStacks}), so a recipe made of it reaches Soulshale with exact
     * choices ({@link #addRecipe}).
     */
    @SuppressWarnings("unchecked")
    public static Object ofStacks(Object stacks) {
        List<ItemStack> list = (List<ItemStack>) stacks;
        net.minecraft.world.item.crafting.Ingredient ingredient =
                net.minecraft.world.item.crafting.Ingredient.of(net.minecraft.core.HolderSet.direct(
                        list.stream().map(ItemStack::typeHolder).distinct().toList()));
        Stacks.FIELD.set(ingredient, list.stream().map(ItemStack::copy).toList());
        return ingredient;
    }

    /** The stacks of an ingredient made by {@link #ofStacks}; null for any other. */
    @SuppressWarnings("unchecked")
    public static List<ItemStack> stacks(net.minecraft.world.item.crafting.Ingredient ingredient) {
        return (List<ItemStack>) Stacks.FIELD.get(ingredient);
    }

    private static final class Stacks {
        static final java.lang.invoke.VarHandle FIELD;

        static {
            try {
                FIELD = java.lang.invoke.MethodHandles.publicLookup()
                        .findVarHandle(
                                net.minecraft.world.item.crafting.Ingredient.class, "openbukkitStacks", List.class);
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }
    }

    /**
     * Paper's {@code RecipeManager.addRecipe(holder)}: Soulshale takes the recipe as a Bukkit
     * recipe where it can (CustomCrafting's smithing recipes); the shadow server keeps no
     * recipes of its own.
     */
    public static void addRecipe(Object manager, Object holder) {
        if (!Nms.host().addRecipe(holder)) {
            Nms.host()
                    .log(
                            NmsHost.WARN,
                            "RecipeManager.addRecipe: "
                                    + ((net.minecraft.world.item.crafting.RecipeHolder<?>) holder)
                                            .value()
                                            .getClass()
                                            .getSimpleName()
                                    + " recipes are not taken yet ("
                                    + ((net.minecraft.world.item.crafting.RecipeHolder<?>) holder)
                                            .id()
                                            .identifier() + ")");
        }
    }

    /** {@code Player.getInventory()} is about to return a player's inventory. */
    public static void inventory(Object player) {
        ShadowInventories.touch((net.minecraft.world.entity.player.Player) player, false);
    }

    /** A method of a player's {@code Inventory} is about to read or change its slots. */
    public static void usedInventory(Object player) {
        ShadowInventories.used((net.minecraft.world.entity.player.Player) player);
    }

    /** {@code Player.getEnderChestInventory()} is about to return a player's ender chest. */
    public static void enderChest(Object player) {
        ShadowInventories.touch((net.minecraft.world.entity.player.Player) player, true);
    }

    /** {@code AbstractContainerMenu.getBukkitView()} of a menu that has no own. */
    public static Object bukkitView(Object menu) {
        return Nms.host().bukkitView(menu);
    }

    /** {@code AbstractContainerMenu.transferTo(other, player)}: the player leaves one menu's inventories for another's. */
    public static void transferTo(Object from, Object to, Object player) {
        Nms.host().transferViewers(from, to, player);
    }

    /** {@code Container.getViewers()} of a container that has none of its own: nobody. */
    public static Object viewers(Object container) {
        return List.of();
    }

    /**
     * {@code Container.getContents()} of a container without a list of its own: a live list of
     * its slots ({@code set} puts into the container, {@code clear} empties every slot).
     */
    public static Object contents(Object container) {
        return new Slots((Container) container, 0, ((Container) container).getContainerSize());
    }

    /** {@code Inventory.getArmorContents()}: the armour slots, feet to head. */
    public static Object armor(Object inventory) {
        return new Slots((Container) inventory, 36, 4);
    }

    /** Slots {@code from} to {@code from + size} of a container as a list. */
    private static final class Slots extends AbstractList<ItemStack> {
        private final Container container;
        private final int from;
        private final int size;

        Slots(Container container, int from, int size) {
            this.container = container;
            this.from = from;
            this.size = size;
        }

        @Override
        public ItemStack get(int index) {
            return container.getItem(from + java.util.Objects.checkIndex(index, size));
        }

        @Override
        public ItemStack set(int index, ItemStack stack) {
            ItemStack old = get(index);
            container.setItem(from + index, stack);
            return old;
        }

        @Override
        public int size() {
            return size;
        }

        @Override
        public void clear() {
            for (int i = 0; i < size; i++) {
                container.setItem(from + i, ItemStack.EMPTY);
            }
        }
    }

    /** {@code ChunkAccess.starlight$getBlockNibbles()} ({@link PaperChunks#nibbles}). */
    public static Object blockNibbles(Object chunk) {
        return PaperChunks.nibbles((net.minecraft.world.level.chunk.ChunkAccess) chunk, false);
    }

    /** {@code ChunkAccess.starlight$getSkyNibbles()} ({@link PaperChunks#nibbles}). */
    public static Object skyNibbles(Object chunk) {
        return PaperChunks.nibbles((net.minecraft.world.level.chunk.ChunkAccess) chunk, true);
    }

    /** {@code ChunkAccess.setBiome(x, y, z, biome)} ({@link PaperChunks#setBiome}). */
    @SuppressWarnings("unchecked")
    public static void setBiome(Object chunk, int x, int y, int z, Object biome) {
        PaperChunks.setBiome((net.minecraft.world.level.chunk.ChunkAccess) chunk, x, y, z, (net.minecraft.core.Holder<
                        net.minecraft.world.level.biome.Biome>)
                biome);
    }

    /** {@code ChunkHolder.getFullChunkNow()}. */
    public static Object fullChunkNow(Object holder) {
        return PaperChunks.fullChunkNow((net.minecraft.server.level.ChunkHolder) holder);
    }

    /** {@code PalettedContainerFactory.biomeContainerRWCodec()}. */
    public static Object biomeContainerRWCodec(Object factory) {
        return PaperChunks.biomeContainerRWCodec((net.minecraft.world.level.chunk.PalettedContainerFactory) factory);
    }
}
