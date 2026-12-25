// SPDX-License-Identifier: GPL-3.0-only
package com.comphenix.protocol.events;

import com.comphenix.protocol.reflect.EquivalentConverter;
import com.comphenix.protocol.reflect.StructureModifier;
import com.comphenix.protocol.wrappers.BlockPosition;
import com.comphenix.protocol.wrappers.EnumWrappers;
import com.comphenix.protocol.wrappers.MovingObjectPositionBlock;
import com.comphenix.protocol.wrappers.PlayerInfoData;
import com.comphenix.protocol.wrappers.WrappedBlockData;
import com.comphenix.protocol.wrappers.WrappedChatComponent;
import com.comphenix.protocol.wrappers.WrappedDataValue;
import com.comphenix.protocol.wrappers.WrappedGameProfile;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;
import org.openbukkit.compat.protocollib.Codecs;
import org.openbukkit.compat.protocollib.Constant;
import org.openbukkit.compat.protocollib.Packets;

/**
 * Typed access to the fields of a packet. The fields are those of the packet's Vanilla class (see
 * {@code Codecs}); each accessor picks the fields of the types ProtocolLib picks on Paper (the
 * list accessors every list, the collection accessors every list and set). An accessor for a type
 * the packet has no field of is empty, and reading from it fails with a
 * {@link com.comphenix.protocol.reflect.FieldAccessException} that names the packet.
 */
public abstract class AbstractStructure {
    protected transient Object handle;
    protected transient StructureModifier<Object> structureModifier;

    protected AbstractStructure() {}

    protected AbstractStructure(Object handle, StructureModifier<Object> structureModifier) {
        this.handle = handle;
        this.structureModifier = structureModifier;
    }

    /** The decoded fields. */
    abstract StructureModifier.Fields fields();

    /** The slots whose field matches {@code p}, in field order. */
    abstract int[] slotsOf(java.util.function.Predicate<Codecs.Slot> p);

    private int[] typed(String vanillaType) {
        return slotsOf(s -> s.type().equals(vanillaType));
    }

    private <T> StructureModifier<T> of(String vanillaType, Class<?> type) {
        return new StructureModifier<>(fields(), typed(vanillaType), type, null);
    }

    private <T> StructureModifier<T> none(Class<?> type) {
        return new StructureModifier<>(fields(), new int[0], type, null);
    }

    /** The fields of one Vanilla enum as ProtocolLib's (or a plugin's) enum {@code type}. */
    private <T> StructureModifier<T> enums(int[] slots, Class<T> type) {
        return new StructureModifier<>(fields(), slots, type, new EquivalentConverter<T>() {
            @Override
            public Object getGeneric(T specific) {
                return specific;
            }

            @Override
            public T getSpecific(Object generic) {
                return generic instanceof Constant c ? c.as(type) : type.cast(generic);
            }

            @Override
            public Class<T> getSpecificType() {
                return type;
            }
        });
    }

    private <T> StructureModifier<T> enums(String vanillaType, Class<T> type) {
        return enums(typed(vanillaType), type);
    }

    /** Every list field ({@code java.util.List} and its subtypes), as ProtocolLib's list accessors pick them. */
    private static boolean list(Codecs.Slot s) {
        String t = s.type();
        return t.startsWith("List<") || t.equals("IntList") || t.equals("MerchantOffers");
    }

    /** Every list and set field, as ProtocolLib's collection accessors pick them. */
    private static boolean collection(Codecs.Slot s) {
        return list(s) || s.type().startsWith("Set<") || s.type().startsWith("EnumSet<");
    }

    private <T> StructureModifier<T> lists(boolean sets) {
        return new StructureModifier<>(
                fields(), slotsOf(sets ? AbstractStructure::collection : AbstractStructure::list), List.class, null);
    }

    public Object getHandle() {
        return this;
    }

    public StructureModifier<Object> getModifier() {
        return new StructureModifier<>(fields(), slotsOf(s -> true), Object.class, null);
    }

    public <T> StructureModifier<T> getSpecificModifier(Class<T> type) {
        return getModifier().withType(type);
    }

    public StructureModifier<Byte> getBytes() {
        return of("byte", Byte.class);
    }

    public StructureModifier<Boolean> getBooleans() {
        return of("boolean", Boolean.class);
    }

    public StructureModifier<Short> getShorts() {
        return of("short", Short.class);
    }

    public StructureModifier<Integer> getIntegers() {
        return of("int", Integer.class);
    }

    public StructureModifier<Long> getLongs() {
        return of("long", Long.class);
    }

    public StructureModifier<Float> getFloat() {
        return of("float", Float.class);
    }

    public StructureModifier<Double> getDoubles() {
        return of("double", Double.class);
    }

    public StructureModifier<String> getStrings() {
        return of("String", String.class);
    }

    public StructureModifier<UUID> getUUIDs() {
        return of("UUID", UUID.class);
    }

    public StructureModifier<String[]> getStringArrays() {
        return none(String[].class);
    }

    public StructureModifier<byte[]> getByteArrays() {
        return of("byte[]", byte[].class);
    }

    public StructureModifier<int[]> getIntegerArrays() {
        return of("int[]", int[].class);
    }

    public StructureModifier<short[]> getShortArrays() {
        return of("short[]", short[].class);
    }

    public StructureModifier<BlockPosition> getSectionPositions() {
        return of("SectionPos", BlockPosition.class);
    }

    public StructureModifier<WrappedBlockData[]> getBlockDataArrays() {
        return of("BlockState[]", WrappedBlockData[].class);
    }

    /** As on Paper 26.4, interactions carry no use action (attacks have their own packet). */
    public StructureModifier<EnumWrappers.EntityUseAction> getEntityUseActions() {
        return none(EnumWrappers.EntityUseAction.class);
    }

    public StructureModifier<ItemStack> getItemModifier() {
        return of("ItemStack", ItemStack.class);
    }

    public StructureModifier<ItemStack[]> getItemArrayModifier() {
        return none(ItemStack[].class);
    }

    public StructureModifier<List<ItemStack>> getItemListModifier() {
        return lists(false);
    }

    public StructureModifier<List<com.comphenix.protocol.wrappers.Pair<EnumWrappers.ItemSlot, ItemStack>>>
            getSlotStackPairLists() {
        return lists(false);
    }

    public StructureModifier<Entity> getEntityModifier(World world) {
        return new StructureModifier<>(fields(), typed("int"), Entity.class, new EquivalentConverter<Entity>() {
            @Override
            public Object getGeneric(Entity specific) {
                return specific.getEntityId();
            }

            @Override
            public Entity getSpecific(Object generic) {
                return Packets.entity(world, (Integer) generic);
            }

            @Override
            public Class<Entity> getSpecificType() {
                return Entity.class;
            }
        });
    }

    public StructureModifier<Entity> getEntityModifier(PacketEvent event) {
        return getEntityModifier(event.getPlayer().getWorld());
    }

    public StructureModifier<EntityType> getEntityTypeModifier() {
        return of("EntityType<?>", EntityType.class);
    }

    public StructureModifier<BlockPosition> getBlockPositionModifier() {
        return of("BlockPos", BlockPosition.class);
    }

    public StructureModifier<com.comphenix.protocol.wrappers.ChunkCoordIntPair> getChunkCoordIntPairs() {
        return of("ChunkPos", com.comphenix.protocol.wrappers.ChunkCoordIntPair.class);
    }

    public StructureModifier<Vector> getVectors() {
        return of("Vec3", Vector.class);
    }

    public StructureModifier<List<BlockPosition>> getBlockPositionCollectionModifier() {
        return lists(true);
    }

    public StructureModifier<List<WrappedDataValue>> getDataValueCollectionModifier() {
        return lists(true);
    }

    public StructureModifier<Material> getBlocks() {
        return of("Block", Material.class);
    }

    public StructureModifier<WrappedGameProfile> getGameProfiles() {
        return none(WrappedGameProfile.class);
    }

    public StructureModifier<WrappedBlockData> getBlockData() {
        return of("BlockState", WrappedBlockData.class);
    }

    public StructureModifier<WrappedChatComponent> getChatComponents() {
        return of("Component", WrappedChatComponent.class);
    }

    public StructureModifier<WrappedChatComponent[]> getChatComponentArrays() {
        return none(WrappedChatComponent[].class);
    }

    /** As on Paper: every list field of the packet, so the entries of {@code PLAYER_INFO} are at index 0. */
    public StructureModifier<List<PlayerInfoData>> getPlayerInfoDataLists() {
        return lists(false);
    }

    public StructureModifier<EnumWrappers.NativeGameMode> getGameModes() {
        return enums("GameType", EnumWrappers.NativeGameMode.class);
    }

    public StructureModifier<EnumWrappers.PlayerInfoAction> getPlayerInfoAction() {
        return none(EnumWrappers.PlayerInfoAction.class);
    }

    public StructureModifier<Set<EnumWrappers.PlayerInfoAction>> getPlayerInfoActions() {
        return of("EnumSet<ClientboundPlayerInfoUpdatePacket$Action>", Set.class);
    }

    public StructureModifier<EnumWrappers.TitleAction> getTitleActions() {
        return none(EnumWrappers.TitleAction.class);
    }

    public StructureModifier<EnumWrappers.SoundCategory> getSoundCategories() {
        return enums("SoundSource", EnumWrappers.SoundCategory.class);
    }

    public StructureModifier<Sound> getSoundEffects() {
        return of("Holder<SoundEvent>", Sound.class);
    }

    public StructureModifier<PotionEffectType> getEffectTypes() {
        return of("Holder<MobEffect>", PotionEffectType.class);
    }

    public StructureModifier<EnumWrappers.Hand> getHands() {
        return enums("InteractionHand", EnumWrappers.Hand.class);
    }

    public StructureModifier<EnumWrappers.Direction> getDirections() {
        return enums("Direction", EnumWrappers.Direction.class);
    }

    public StructureModifier<EnumWrappers.Difficulty> getDifficulties() {
        return enums("Difficulty", EnumWrappers.Difficulty.class);
    }

    public StructureModifier<EnumWrappers.ClientCommand> getClientCommands() {
        return enums("ServerboundClientCommandPacket$Action", EnumWrappers.ClientCommand.class);
    }

    public StructureModifier<EnumWrappers.PlayerDigType> getPlayerDigTypes() {
        return enums("ServerboundPlayerActionPacket$Action", EnumWrappers.PlayerDigType.class);
    }

    public StructureModifier<EnumWrappers.PlayerAction> getPlayerActions() {
        return enums("ServerboundPlayerCommandPacket$Action", EnumWrappers.PlayerAction.class);
    }

    public StructureModifier<EnumWrappers.ResourcePackStatus> getResourcePackStatus() {
        return enums("ServerboundResourcePackPacket$Action", EnumWrappers.ResourcePackStatus.class);
    }

    public StructureModifier<EnumWrappers.RenderType> getRenderTypes() {
        return enums("ObjectiveCriteria$RenderType", EnumWrappers.RenderType.class);
    }

    public StructureModifier<EnumWrappers.DisplaySlot> getDisplaySlots() {
        return enums("DisplaySlot", EnumWrappers.DisplaySlot.class);
    }

    public StructureModifier<EnumWrappers.ChatType> getChatTypes() {
        return none(EnumWrappers.ChatType.class);
    }

    public StructureModifier<com.comphenix.protocol.wrappers.MinecraftKey> getMinecraftKeys() {
        return of("Identifier", com.comphenix.protocol.wrappers.MinecraftKey.class);
    }

    /** The event of {@code GAME_STATE_CHANGE} as its id. */
    public StructureModifier<Integer> getGameStateIDs() {
        return of("ClientboundGameEventPacket$Type", Integer.class);
    }

    public StructureModifier<com.comphenix.protocol.wrappers.WrappedRemoteChatSessionData> getRemoteChatSessionData() {
        return of("RemoteChatSession$Data", com.comphenix.protocol.wrappers.WrappedRemoteChatSessionData.class);
    }

    public StructureModifier<MovingObjectPositionBlock> getMovingBlockPositions() {
        return of("BlockHitResult", MovingObjectPositionBlock.class);
    }

    public StructureModifier<List<Integer>> getIntLists() {
        return lists(false);
    }

    public StructureModifier<List<UUID>> getUUIDLists() {
        return lists(false);
    }

    public StructureModifier<Instant> getInstants() {
        return of("Instant", Instant.class);
    }

    /** The fields of the Vanilla enum {@code nmsClass} (by its simple name), as {@code enumClass}. */
    public <T extends Enum<T>> StructureModifier<T> getEnumModifier(Class<T> enumClass, Class<?> nmsClass) {
        if (nmsClass == null) {
            return getModifier().withType(enumClass);
        }
        String name = nmsClass.getName();
        String simple = name.substring(name.lastIndexOf('.') + 1);
        return enums(simple, enumClass);
    }

    /** The fields of the type of the packet's field {@code index}, as {@code enumClass}. */
    public <T extends Enum<T>> StructureModifier<T> getEnumModifier(Class<T> enumClass, int index) {
        int[] all = slotsOf(s -> true);
        if (index < 0 || index >= all.length) {
            return enums(new int[0], enumClass);
        }
        return enums(fields().type(all[index]), enumClass);
    }
}
