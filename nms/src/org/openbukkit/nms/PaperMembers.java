// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.bukkit.NamespacedKey;

/**
 * The bodies of members Paper adds to Mojang's classes that NMS mode adds in memory
 * ({@code MojangLoader}): each is called by the added member with the receiver first (none for
 * static members) and the member's own arguments. Written from the members' names and
 * signatures; where Paper's member changes the world, the change goes through the Bukkit API
 * (and so to Soulshale), not into the shadow server.
 */
public final class PaperMembers {
    private PaperMembers() {}

    /** For Paper's {@code GlobalConfiguration.proxies}. */
    public static NmsHost.ProxySetup proxySetup() {
        return Nms.host().proxySetup();
    }

    private static NamespacedKey key(Identifier id) {
        return new NamespacedKey(id.getNamespace(), id.getPath());
    }

    private static org.bukkit.World world(Level level) {
        return (org.bukkit.World) PaperBridge.bukkitWorld(level);
    }

    /** Paper's {@code UserNameToIdResolver.getIfCached(name)}: a name the server knows, without asking Mojang. */
    public static net.minecraft.server.players.NameAndId getIfCached(
            net.minecraft.server.players.UserNameToIdResolver resolver, String name) {
        org.bukkit.OfflinePlayer cached = org.bukkit.Bukkit.getOfflinePlayerIfCached(name);
        if (cached == null) {
            return null;
        }
        String known = cached.getName();
        return new net.minecraft.server.players.NameAndId(cached.getUniqueId(), known != null ? known : name);
    }

    /**
     * Paper's {@code ItemStack.setItem(item)}: the stack becomes one of {@code item}, keeping its
     * count and its own components (the new item's defaults under them).
     */
    public static void setItem(ItemStack stack, net.minecraft.world.item.Item item) {
        net.minecraft.core.component.DataComponentPatch patch = ((net.minecraft.core.component.PatchedDataComponentMap)
                        Fields.get(stack, ItemStack.class, "components"))
                .asPatch();
        Fields.set(stack, ItemStack.class, "item", item.builtInRegistryHolder());
        Fields.set(
                stack,
                ItemStack.class,
                "components",
                net.minecraft.core.component.PatchedDataComponentMap.fromPatch(item.components(), patch));
    }

    /** Paper's {@code LevelAccessor.getMinecraftWorld()}: the server level it belongs to. */
    public static ServerLevel minecraftWorld(net.minecraft.world.level.LevelAccessor accessor) {
        if (accessor instanceof net.minecraft.world.level.ServerLevelAccessor server) {
            return server.getLevel();
        }
        return accessor instanceof ServerLevel level ? level : null;
    }

    /**
     * Paper's {@code Block.getExpDrop(state, level, pos, tool, dropExperience)}: the experience
     * breaking the block drops (Mojang's amounts of the blocks that drop experience, with the
     * tool's enchantments); none without {@code dropExperience}.
     */
    public static int expDrop(
            Block block, BlockState state, ServerLevel level, BlockPos pos, ItemStack tool, boolean drop) {
        if (!drop) {
            return 0;
        }
        net.minecraft.util.RandomSource random = level.getRandom();
        if (block instanceof net.minecraft.world.level.block.SpawnerBlock) {
            return 15 + random.nextInt(15) + random.nextInt(15);
        }
        net.minecraft.util.valueproviders.IntProvider range;
        if (block instanceof net.minecraft.world.level.block.DropExperienceBlock) {
            range = (net.minecraft.util.valueproviders.IntProvider)
                    Fields.get(block, net.minecraft.world.level.block.DropExperienceBlock.class, "xpRange");
        } else if (block instanceof net.minecraft.world.level.block.SculkCatalystBlock) {
            range = (net.minecraft.util.valueproviders.IntProvider)
                    Fields.get(block, net.minecraft.world.level.block.SculkCatalystBlock.class, "xpRange");
        } else if (block instanceof net.minecraft.world.level.block.RedStoneOreBlock) {
            range = net.minecraft.util.valueproviders.UniformInt.of(1, 5);
        } else if (block instanceof net.minecraft.world.level.block.SculkSensorBlock
                || block instanceof net.minecraft.world.level.block.SculkShriekerBlock) {
            range = net.minecraft.util.valueproviders.ConstantInt.of(5);
        } else {
            return 0;
        }
        return net.minecraft.world.item.enchantment.EnchantmentHelper.processBlockExperience(
                level, tool, range.sample(random));
    }

    /** Paper's {@code ServerLevel.getTypeKey()}: the level stem of the level's dimension type. */
    public static ResourceKey<net.minecraft.world.level.dimension.LevelStem> typeKey(ServerLevel level) {
        Identifier type = level.dimensionTypeRegistration()
                .unwrapKey()
                .map(ResourceKey::identifier)
                .orElse(level.dimension().identifier());
        if (type.getPath().equals("overworld_caves")) {
            type = Identifier.withDefaultNamespace("overworld");
        }
        return ResourceKey.create(Registries.LEVEL_STEM, type);
    }

    /** A loaded chunk of a level; null when it is not loaded (never loads it). */
    public static LevelChunk chunkNow(Level level, int x, int z) {
        if (level instanceof ShadowLevel shadow) {
            return ShadowChunk.of(shadow, x, z);
        }
        return level.getChunkSource() instanceof net.minecraft.server.level.ServerChunkCache cache
                ? cache.getChunkNow(x, z)
                : null;
    }

    public static LevelChunk chunkNow(ServerLevel level, int x, int z) {
        return chunkNow((Level) level, x, z);
    }

    public static LevelChunk chunkIfLoaded(Level level, BlockPos pos) {
        return chunkNow(level, pos.getX() >> 4, pos.getZ() >> 4);
    }

    public static net.minecraft.world.level.chunk.ChunkAccess chunkIfLoadedImmediately(Level level, int x, int z) {
        return chunkNow(level, x, z);
    }

    /** Paper's {@code AbstractContainerMenu.broadcastCarriedItem()}: the client gets the stack on its cursor, changed or not. */
    public static void broadcastCarriedItem(net.minecraft.world.inventory.AbstractContainerMenu menu) {
        Class<?> type = net.minecraft.world.inventory.AbstractContainerMenu.class;
        net.minecraft.world.item.ItemStack carried = menu.getCarried().copy();
        ((net.minecraft.world.inventory.RemoteSlot) Fields.get(menu, type, "remoteCarried")).force(carried);
        var synchronizer = (net.minecraft.world.inventory.ContainerSynchronizer) Fields.get(menu, type, "synchronizer");
        if (synchronizer != null) {
            synchronizer.sendCarriedChange(menu, carried);
        }
    }

    /** Paper's {@code BlockGetter.getBlockStateIfLoaded(pos)}: null where no chunk is loaded. */
    public static BlockState blockStateIfLoaded(BlockGetter getter, BlockPos pos) {
        if (getter instanceof Level level && chunkIfLoaded(level, pos) == null) {
            return null;
        }
        return getter.getBlockState(pos);
    }

    public static BlockState blockStateIfLoaded(Level level, BlockPos pos) {
        return blockStateIfLoaded((BlockGetter) level, pos);
    }

    public static Block blockIfLoaded(BlockGetter getter, BlockPos pos) {
        BlockState state = blockStateIfLoaded(getter, pos);
        return state != null ? state.getBlock() : null;
    }

    public static FluidState fluidIfLoaded(BlockGetter getter, BlockPos pos) {
        if (getter instanceof Level level && chunkIfLoaded(level, pos) == null) {
            return null;
        }
        return getter.getFluidState(pos);
    }

    public static FluidState fluidIfLoaded(Level level, BlockPos pos) {
        return fluidIfLoaded((BlockGetter) level, pos);
    }

    /** Paper's {@code Level.moonrise$getEntityLookup()}. */
    public static ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup entityLookup(Level level) {
        return new ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup(level);
    }

    /**
     * Paper's {@code EntityLookup.addNewEntity}: the level's entity manager adds the entity
     * without a spawn event ({@link ShadowEntityManager}: spawned in Soulshale's world, the
     * plugin's object becomes its mirror); false when it is not added.
     */
    public static boolean addNewEntity(Level level, Entity entity) {
        return level instanceof ServerLevel server
                && Fields.get(server, ServerLevel.class, "entityManager") instanceof ShadowEntityManager manager
                && manager.addNewEntity(entity);
    }

    /** The entities of a level. */
    public static List<Entity> entities(Level level) {
        List<Entity> out = new ArrayList<>();
        if (level instanceof ServerLevel server) {
            server.getAllEntities().forEach(out::add);
        }
        return out;
    }

    /** Paper's {@code Level.getChunkEntities(x, z)}: the Bukkit entities of a loaded chunk. */
    public static org.bukkit.entity.Entity[] chunkEntities(Level level, int x, int z) {
        org.bukkit.World world = world(level);
        return world.isChunkLoaded(x, z) ? world.getChunkAt(x, z).getEntities() : new org.bukkit.entity.Entity[0];
    }

    /**
     * Paper's {@code BlockGetter.clip(context, filter)}: Mojang's ray trace that skips the blocks
     * {@code filter} rejects (a Bukkit block; none when the getter is no level).
     */
    public static BlockHitResult clip(
            BlockGetter getter, ClipContext context, Predicate<? super org.bukkit.block.Block> filter) {
        org.bukkit.World world = getter instanceof Level level ? world(level) : null;
        return BlockGetter.traverseBlocks(
                context.getFrom(),
                context.getTo(),
                context,
                (c, pos) -> {
                    if (filter != null
                            && world != null
                            && !filter.test(world.getBlockAt(pos.getX(), pos.getY(), pos.getZ()))) {
                        return null;
                    }
                    BlockState state = getter.getBlockState(pos);
                    FluidState fluid = getter.getFluidState(pos);
                    Vec3 from = c.getFrom();
                    Vec3 to = c.getTo();
                    BlockHitResult block = getter.clipWithInteractionOverride(
                            from, to, pos, c.getBlockShape(state, getter, pos), state);
                    BlockHitResult liquid = c.getFluidShape(fluid, getter, pos).clip(from, to, pos);
                    double toBlock = block == null ? Double.MAX_VALUE : from.distanceToSqr(block.getLocation());
                    double toLiquid = liquid == null ? Double.MAX_VALUE : from.distanceToSqr(liquid.getLocation());
                    return toBlock <= toLiquid ? block : liquid;
                },
                c -> {
                    Vec3 d = c.getFrom().subtract(c.getTo());
                    return BlockHitResult.miss(
                            c.getTo(),
                            net.minecraft.core.Direction.getApproximateNearest(d.x, d.y, d.z),
                            BlockPos.containing(c.getTo()));
                });
    }

    public static BlockHitResult clip(
            BlockGetter getter, ClipContext context, BlockPos hint, Predicate<? super org.bukkit.block.Block> filter) {
        return clip(getter, context, filter);
    }

    /** Paper's {@code ChunkAccess.getBlockState(x, y, z)}. */
    public static BlockState blockState(net.minecraft.world.level.chunk.ChunkAccess chunk, int x, int y, int z) {
        return chunk.getBlockState(new BlockPos(x, y, z));
    }

    /** Paper's {@code ServerPlayer.drop(all)}: drops the selected stack (or one of it); whether something was dropped. */
    public static boolean drop(ServerPlayer player, boolean all) {
        if (player.getInventory().getSelectedItem().isEmpty()) {
            return false;
        }
        if (Mirrors.byUuid(player.getUUID()) == player
                && PaperBridge.bukkitEntity(player) instanceof org.bukkit.entity.HumanEntity human) {
            return human.dropItem(all);
        }
        player.drop(all);
        return true;
    }

    /** Paper's {@code ClientboundPlayerInfoUpdatePacket.updateListed(uuid, listed)}. */
    public static net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket updateListed(
            java.util.UUID uuid, boolean listed) {
        var actions = java.util.EnumSet.of(
                net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action.UPDATE_LISTED);
        var entry = new net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Entry(
                uuid, null, listed, 0, null, null, false, 0, null);
        var packet = Fields.allocate(net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.class);
        Fields.set(
                packet,
                net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.class,
                "actions",
                actions);
        Fields.set(
                packet,
                net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.class,
                "entries",
                List.of(entry));
        return packet;
    }

    /** Paper's {@code SynchedEntityData.packAll()}: every value, set or default. */
    public static List<net.minecraft.network.syncher.SynchedEntityData.DataValue<?>> packAll(
            net.minecraft.network.syncher.SynchedEntityData data) {
        Object[] items =
                (Object[]) Fields.get(data, net.minecraft.network.syncher.SynchedEntityData.class, "itemsById");
        List<net.minecraft.network.syncher.SynchedEntityData.DataValue<?>> out = new ArrayList<>(items.length);
        for (Object item : items) {
            out.add(((net.minecraft.network.syncher.SynchedEntityData.DataItem<?>) item).value());
        }
        return out;
    }

    /** Paper's {@code RecipeHolder.toBukkitRecipe()}: the server's Bukkit recipe of the id. */
    public static org.bukkit.inventory.Recipe bukkitRecipe(net.minecraft.world.item.crafting.RecipeHolder<?> holder) {
        return org.bukkit.Bukkit.getRecipe(key(holder.id().identifier()));
    }

    /**
     * Paper's {@code MerchantOffer.asBukkit()}: the offer as a Bukkit {@code CraftMerchantRecipe}
     * (ProtocolLib's converter of trade lists). A copy of the offer's values: changes to it reach
     * an offer through its {@code toMinecraft()}.
     */
    public static Object bukkitOffer(net.minecraft.world.item.trading.MerchantOffer offer) {
        try {
            return OfferRecipe.NEW.invoke(offer);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /** The constructor {@code CraftMerchantRecipe(MerchantOffer)} (the layer's class, not visible to this module). */
    private static final class OfferRecipe {
        static final java.lang.invoke.MethodHandle NEW;

        static {
            try {
                Class<?> type = Class.forName(
                        "org.bukkit.craftbukkit.inventory.CraftMerchantRecipe",
                        true,
                        net.minecraft.world.item.trading.MerchantOffer.class.getClassLoader());
                NEW = java.lang.invoke.MethodHandles.publicLookup()
                        .findConstructor(
                                type,
                                java.lang.invoke.MethodType.methodType(
                                        void.class, net.minecraft.world.item.trading.MerchantOffer.class))
                        .asType(java.lang.invoke.MethodType.methodType(
                                Object.class, net.minecraft.world.item.trading.MerchantOffer.class));
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }
    }

    /** Paper's {@code AdvancementHolder.toBukkit()}. */
    public static org.bukkit.advancement.Advancement bukkitAdvancement(
            net.minecraft.advancements.AdvancementHolder holder) {
        return org.bukkit.Bukkit.getAdvancement(key(holder.id()));
    }

    /** Paper's {@code RecipeMap.removeRecipe(id)}: the server's recipe goes. */
    public static boolean removeRecipe(
            net.minecraft.world.item.crafting.RecipeMap map,
            ResourceKey<net.minecraft.world.item.crafting.Recipe<?>> id) {
        return org.bukkit.Bukkit.removeRecipe(key(id.identifier()));
    }

    /** Paper's {@code RecipeMap.addRecipe(holder)}: Soulshale takes the recipe as on {@code RecipeManager.addRecipe}. */
    public static void addRecipe(
            net.minecraft.world.item.crafting.RecipeMap map, net.minecraft.world.item.crafting.RecipeHolder<?> holder) {
        PaperBridge.addRecipe(null, holder);
    }

    /** Paper's {@code MinecraftServer.setWeatherParameters(level, clear, weather, raining, thundering)} on that world. */
    public static void setWeather(
            net.minecraft.server.MinecraftServer server,
            ServerLevel level,
            int clear,
            int weather,
            boolean raining,
            boolean thundering) {
        org.bukkit.World world = world(level);
        world.setStorm(raining);
        world.setThundering(thundering);
        world.setClearWeatherDuration(clear);
        world.setWeatherDuration(weather);
        world.setThunderDuration(weather);
    }

    /**
     * Paper's {@code GameRules.set(rule, value, level)}: the rule of the rules' world (the level,
     * which may be null, is only told of the change there).
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void setGameRule(
            net.minecraft.world.level.gamerules.GameRules rules,
            net.minecraft.world.level.gamerules.GameRule<?> rule,
            Object value,
            ServerLevel level) {
        Identifier id = BuiltInRegistries.GAME_RULE.getKey(rule);
        org.bukkit.GameRule bukkit = id == null ? null : org.bukkit.Registry.GAME_RULE.get(key(id));
        if (bukkit == null) {
            throw new IllegalArgumentException("unknown game rule " + rule);
        }
        org.bukkit.World world = rules instanceof ShadowGameRules own
                ? (org.bukkit.World) Nms.host().bukkitWorld(own.dimensionName())
                : level == null ? null : world(level);
        if (world != null) {
            world.setGameRule(bukkit, value);
        }
    }

    /** Paper's {@code DamageSource.knownCause(cause)}: a copy of the source that carries a Bukkit damage cause. */
    public static net.minecraft.world.damagesource.DamageSource knownCause(
            net.minecraft.world.damagesource.DamageSource source,
            org.bukkit.event.entity.EntityDamageEvent.DamageCause cause) {
        var copy = Fields.allocate(net.minecraft.world.damagesource.DamageSource.class);
        for (String field : new String[] {"type", "causingEntity", "directEntity", "damageSourcePosition"}) {
            Fields.set(
                    copy,
                    net.minecraft.world.damagesource.DamageSource.class,
                    field,
                    Fields.get(source, net.minecraft.world.damagesource.DamageSource.class, field));
        }
        Fields.set(copy, net.minecraft.world.damagesource.DamageSource.class, "openbukkitKnownCause", cause);
        return copy;
    }

    public static org.bukkit.event.entity.EntityDamageEvent.DamageCause knownCause(
            net.minecraft.world.damagesource.DamageSource source) {
        return (org.bukkit.event.entity.EntityDamageEvent.DamageCause)
                Fields.get(source, net.minecraft.world.damagesource.DamageSource.class, "openbukkitKnownCause");
    }

    /** Paper's {@code Entity.getBukkitYaw()}: the entity's yaw as Bukkit gives it. */
    public static float bukkitYaw(Entity self) {
        return self.getYRot();
    }

    /** Paper's {@code BlockState.getBukkitMaterial()}: the Bukkit material of the state's block. */
    public static org.bukkit.Material bukkitMaterial(BlockState state) {
        return org.bukkit.Registry.MATERIAL.get(key(BuiltInRegistries.BLOCK.getKey(state.getBlock())));
    }

    /** Paper's {@code Entity.valid}: whether the entity (a mirror) is in a world. */
    static void valid(Entity entity, boolean valid) {
        Fields.set(entity, Entity.class, "valid", valid);
    }

    private static boolean collides(Entity e) {
        return !(e instanceof LivingEntity) || (boolean) Fields.get(e, LivingEntity.class, "collides");
    }

    /** Paper's {@code Entity.canCollideWithBukkit(other)}: Mojang's rule and both entities' Bukkit collidable flag. */
    public static boolean canCollideWithBukkit(Entity self, Entity other) {
        return self.canCollideWith(other) && collides(self) && collides(other);
    }

    /** Paper's {@code Entity.isCollidable(ignoreClimbing)}: whether others push it (living: alive, not climbing, collidable). */
    public static boolean isCollidable(Entity self, boolean ignoreClimbing) {
        if (self instanceof LivingEntity living) {
            return living.isAlive()
                    && !living.isSpectator()
                    && (ignoreClimbing || !living.onClimbable())
                    && collides(living);
        }
        return self.isPushable();
    }

    /** Paper's {@code Entity.moonrise$getTrackedEntity()}: the chunk map's tracker of the entity; null when none. */
    public static Object trackedEntity(Entity self) {
        if (!(self.level() instanceof ServerLevel level) || level instanceof ShadowLevel) {
            return null;
        }
        var map = (it.unimi.dsi.fastutil.ints.Int2ObjectMap<?>)
                Fields.get(level.getChunkSource().chunkMap, net.minecraft.server.level.ChunkMap.class, "entityMap");
        return map.get(self.getId());
    }

    /** Paper's {@code ContainerLevelAccess.getLocation()}: the block of the menu; null when it has none. */
    public static org.bukkit.Location location(net.minecraft.world.inventory.ContainerLevelAccess access) {
        return access.evaluate(
                        (level, pos) -> new org.bukkit.Location(world(level), pos.getX(), pos.getY(), pos.getZ()))
                .orElse(null);
    }

    /** Paper's static {@code BoneMealItem.applyBonemeal(context)}: bone meal used on the context's block. */
    public static net.minecraft.world.InteractionResult applyBonemeal(
            net.minecraft.world.item.context.UseOnContext context) {
        return net.minecraft.world.item.Items.BONE_MEAL.useOn(context);
    }

    /** Paper's {@code ItemStack.hurtAndBreak(amount, level, entity, onBreak)} for any living entity. */
    public static void hurtAndBreak(
            ItemStack stack,
            int amount,
            ServerLevel level,
            LivingEntity entity,
            java.util.function.Consumer<ItemStack> onBreak) {
        stack.hurtAndBreak(amount, level, entity instanceof ServerPlayer player ? player : null, onBreak);
    }

    public static void hurtAndBreak(
            ItemStack stack,
            int amount,
            ServerLevel level,
            LivingEntity entity,
            java.util.function.Consumer<ItemStack> onBreak,
            boolean force) {
        hurtAndBreak(stack, amount, level, entity, onBreak);
    }

    /** Paper's {@code BundleContents.getMaxAmountToAdd(stack)}: how many of the stack's item still fit. */
    public static int maxAmountToAdd(net.minecraft.world.item.component.BundleContents contents, ItemStack stack) {
        if (stack.isEmpty()) {
            return 0;
        }
        return contents.asMutable().tryInsert(stack.copyWithCount(1 << 20));
    }

    /** Paper's {@code TypedEntityData.copyTagWithBlockEntityId()}: the data with the id of its type. */
    public static net.minecraft.nbt.CompoundTag tagWithId(net.minecraft.world.item.component.TypedEntityData<?> data) {
        net.minecraft.nbt.CompoundTag tag = data.copyTagWithoutId();
        Object type = data.type();
        Identifier id = type instanceof net.minecraft.world.level.block.entity.BlockEntityType<?> block
                ? BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(block)
                : type instanceof net.minecraft.world.entity.EntityType<?> entity
                        ? BuiltInRegistries.ENTITY_TYPE.getKey(entity)
                        : null;
        if (id != null) {
            tag.putString("id", id.toString());
        }
        return tag;
    }

    /** Paper's {@code Ingredient.itemStacks()}: the exact stacks of an ingredient made of stacks; null for others. */
    public static java.util.Set<ItemStack> itemStacks(net.minecraft.world.item.crafting.Ingredient ingredient) {
        List<ItemStack> stacks = PaperBridge.stacks(ingredient);
        if (stacks == null) {
            return null;
        }
        java.util.Set<ItemStack> out = net.minecraft.world.item.ItemStackLinkedSet.createTypeAndComponentsSet();
        out.addAll(stacks);
        return out;
    }

    /** Paper's {@code PersistentEntitySectionManager.getEntities(chunk)}: the entities in a chunk's sections. */
    @SuppressWarnings("unchecked")
    public static <T extends net.minecraft.world.level.entity.EntityAccess> List<T> entities(
            net.minecraft.world.level.entity.PersistentEntitySectionManager<T> manager,
            net.minecraft.world.level.ChunkPos pos) {
        if (manager instanceof ShadowEntityManager shadow) {
            return (List<T>) shadow.inChunk(pos);
        }
        var storage = (net.minecraft.world.level.entity.EntitySectionStorage<T>) Fields.get(
                manager, net.minecraft.world.level.entity.PersistentEntitySectionManager.class, "sectionStorage");
        return storage.getExistingSectionsInChunk(pos.pack())
                .flatMap(net.minecraft.world.level.entity.EntitySection::getEntities)
                .toList();
    }

    /** Paper's {@code Inventory.EQUIPMENT_SLOTS_SORTED_BY_INDEX}: the equipment slots by their inventory index. */
    public static net.minecraft.world.entity.EquipmentSlot[] equipmentSlotsByIndex() {
        return net.minecraft.world.entity.player.Inventory.EQUIPMENT_SLOT_MAPPING.int2ObjectEntrySet().stream()
                .sorted(java.util.Comparator.comparingInt(it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry::getIntKey))
                .map(it.unimi.dsi.fastutil.ints.Int2ObjectMap.Entry::getValue)
                .toArray(net.minecraft.world.entity.EquipmentSlot[]::new);
    }

    /** Paper's {@code ServerPlayer.mobCounts}/{@code mobBackoffCounts}: one counter per mob category. */
    public static int[] mobCounts() {
        return new int[net.minecraft.world.entity.MobCategory.values().length];
    }

    // Worlds plugins create (Paper's ServerLevel constructor and MinecraftServer's level methods)

    /**
     * Paper's {@code ServerLevel(server, executor, storage, worldGenSettings, dimension, stem,
     * debug, biomeZoomSeed, spawners, tickTime, stemKey, environment, generator, biomeProvider,
     * savedData, worldData)}: Soulshale creates the world (as Bukkit's {@code createWorld} with
     * the key, seed, structures, generator type and the plugin's generator), and the new level
     * becomes a view of that world's shadow level (its fields). A world of that key that is
     * loaded already gets no second level.
     */
    public static void newLevel(
            ServerLevel self,
            net.minecraft.server.MinecraftServer server,
            java.util.concurrent.Executor executor,
            net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess storage,
            net.minecraft.world.level.levelgen.WorldGenSettings settings,
            ResourceKey<Level> dimension,
            net.minecraft.world.level.dimension.LevelStem stem,
            List<?> spawners,
            boolean tickTime,
            ResourceKey<net.minecraft.world.level.dimension.LevelStem> stemKey,
            org.bukkit.World.Environment environment,
            org.bukkit.generator.ChunkGenerator generator,
            org.bukkit.generator.BiomeProvider biomeProvider,
            net.minecraft.world.level.storage.SavedDataStorage savedData,
            Object worldData) {
        String key = dimension.identifier().toString();
        net.minecraft.world.level.levelgen.WorldOptions options = settings.options();
        String created = Nms.host()
                .createWorld(
                        key,
                        environment,
                        options.seed(),
                        options.generateStructures(),
                        generatorType(stem == null ? null : stem.generator()),
                        generator,
                        biomeProvider,
                        worldData);
        ShadowLevel shadow = Nms.level(created);
        Fields.set(shadow, ServerLevel.class, "worldGenSettings", settings);
        for (Class<?> type : new Class<?>[] {Level.class, ServerLevel.class}) {
            for (java.lang.reflect.Field f : type.getDeclaredFields()) {
                if (!java.lang.reflect.Modifier.isStatic(f.getModifiers())) {
                    Fields.set(self, type, f.getName(), Fields.get(shadow, type, f.getName()));
                }
            }
        }
    }

    /** The {@code WorldType} name of a Mojang chunk generator (a custom one: the normal world). */
    private static String generatorType(net.minecraft.world.level.chunk.ChunkGenerator generator) {
        if (generator instanceof net.minecraft.world.level.levelgen.FlatLevelSource) {
            return "FLAT";
        }
        if (generator instanceof net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator noise) {
            if (noise.stable(net.minecraft.world.level.levelgen.NoiseGeneratorSettings.AMPLIFIED)) {
                return "AMPLIFIED";
            }
            if (noise.stable(net.minecraft.world.level.levelgen.NoiseGeneratorSettings.LARGE_BIOMES)) {
                return "LARGE_BIOMES";
            }
        }
        return "NORMAL";
    }

    /** Paper's {@code MinecraftServer.addLevel(level)}: the world's shadow level is the server's level of its dimension. */
    public static void addLevel(net.minecraft.server.MinecraftServer server, ServerLevel level) {
        Nms.level(level.dimension().identifier().toString());
    }

    /**
     * Paper's {@code MinecraftServer.initWorld(level, creator)}: Soulshale set the world up when
     * it created it (WorldInitEvent included); a spawn the creator forces is set now.
     */
    public static void initWorld(
            net.minecraft.server.MinecraftServer server, ServerLevel level, org.bukkit.WorldCreator creator) {
        if (creator == null || creator.forcedSpawnPosition() == null) {
            return;
        }
        io.papermc.paper.math.Position at = creator.forcedSpawnPosition();
        Float yaw = creator.forcedSpawnYaw();
        Float pitch = creator.forcedSpawnPitch();
        org.bukkit.World world = world(level);
        world.setSpawnLocation(new org.bukkit.Location(
                world, at.x(), at.y(), at.z(), yaw == null ? 0 : yaw, pitch == null ? 0 : pitch));
    }

    /** Paper's {@code MinecraftServer.prepareLevel(level)}: Soulshale prepared the world's spawn and sent WorldLoadEvent already. */
    public static void prepareLevel(net.minecraft.server.MinecraftServer server, ServerLevel level) {}

    /**
     * Paper's {@code MinecraftServer.removeLevel(level)}: the world leaves the server. Soulshale
     * unloads it as Bukkit's {@code unloadWorld(world, true)} (its chunks and entities saved by
     * the server); the shadow level, which holds no blocks or entities of its own, is forgotten
     * once the world is gone. A world that cannot unload (players in it) stays.
     */
    public static void removeLevel(net.minecraft.server.MinecraftServer server, ServerLevel level) {
        String dimension = level.dimension().identifier().toString();
        org.bukkit.World world;
        try {
            world = world(level);
        } catch (IllegalArgumentException e) {
            world = null;
        }
        if (world == null || org.bukkit.Bukkit.unloadWorld(world, true)) {
            Nms.dropLevel(dimension);
        }
    }

    /**
     * Paper's {@code LevelStorageSource.readExistingSavedData(storage, dimension, registries,
     * type)}: saved data of one dimension's {@code data} folder, as Mojang's overload reads it
     * from the main world's; an error when the file is missing or unreadable.
     */
    public static <T extends net.minecraft.world.level.saveddata.SavedData>
            com.mojang.serialization.DataResult<T> readExistingSavedData(
                    net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess storage,
                    ResourceKey<Level> dimension,
                    net.minecraft.core.HolderGetter.Provider registries,
                    net.minecraft.world.level.saveddata.SavedDataType<T> type) {
        if (storage == null) {
            return com.mojang.serialization.DataResult.error(() -> "no world storage");
        }
        java.nio.file.Path file = type.id()
                .withSuffix(".dat")
                .resolveAgainst(storage.getDimensionPath(dimension)
                        .resolve(net.minecraft.world.level.storage.LevelResource.DATA.id()));
        net.minecraft.nbt.CompoundTag tag;
        try {
            tag = net.minecraft.nbt.NbtIo.readCompressed(file, net.minecraft.nbt.NbtAccounter.unlimitedHeap());
        } catch (java.io.IOException e) {
            return com.mojang.serialization.DataResult.error(() -> "Error reading " + file + ": " + e.getMessage());
        }
        return type.codec()
                .parse(
                        net.minecraft.resources.RegistryOps.create(net.minecraft.nbt.NbtOps.INSTANCE, registries),
                        tag.getCompoundOrEmpty("data"));
    }

    private static final java.util.Map<ResourceKey<Level>, io.papermc.paper.configuration.WorldConfiguration>
            WORLD_CONFIGS = new java.util.concurrent.ConcurrentHashMap<>();

    /** Paper's {@code Level.paperConfig()}: the world's Paper settings, Paper's defaults. */
    public static io.papermc.paper.configuration.WorldConfiguration paperConfig(Level level) {
        return WORLD_CONFIGS.computeIfAbsent(
                level.dimension(), k -> new io.papermc.paper.configuration.WorldConfiguration());
    }

    /**
     * Paper's {@code Level.notifyAndUpdatePhysics(pos, chunk, old, new, actual, flags, limit)}:
     * what a block change does after the block is in the chunk. The block that is not the world's
     * yet is set with the server's updates; else, as the flags ask, the block is sent to the
     * players again (Soulshale ran the updates of the world's own changes).
     */
    public static void notifyAndUpdatePhysics(
            Level level,
            BlockPos pos,
            LevelChunk chunk,
            BlockState old,
            BlockState now,
            BlockState actual,
            int flags,
            int limit) {
        String dimension = level.dimension().identifier().toString();
        int id = Block.getId(actual);
        if ((flags & Block.UPDATE_NEIGHBORS) != 0
                && id != Nms.host().blockState(dimension, pos.getX(), pos.getY(), pos.getZ())) {
            if (!Nms.host().setBlockState(dimension, pos.getX(), pos.getY(), pos.getZ(), id)) {
                throw new IllegalStateException("Could not update block at " + pos);
            }
        } else if ((flags & Block.UPDATE_CLIENTS) != 0 && (flags & Block.UPDATE_INVISIBLE) == 0) {
            Nms.host().resendBlock(dimension, pos.getX(), pos.getY(), pos.getZ());
        }
    }

    /**
     * Paper's {@code ServerChunkCache.addTicketAtLevel(type, pos, level)}: a ticket that keeps the
     * chunk in memory (a level up to {@code ChunkLevel.MAX_LEVEL}) keeps it loaded as the calling
     * plugin's chunk ticket; weaker ones do nothing.
     */
    public static void addTicketAtLevel(
            net.minecraft.server.level.ServerChunkCache cache,
            net.minecraft.server.level.TicketType type,
            net.minecraft.world.level.ChunkPos pos,
            int ticketLevel) {
        ticket(cache, pos, ticketLevel, true);
    }

    /** Paper's {@code ServerChunkCache.removeTicketAtLevel(type, pos, level)}: releases such a ticket. */
    public static void removeTicketAtLevel(
            net.minecraft.server.level.ServerChunkCache cache,
            net.minecraft.server.level.TicketType type,
            net.minecraft.world.level.ChunkPos pos,
            int ticketLevel) {
        ticket(cache, pos, ticketLevel, false);
    }

    private static void ticket(
            net.minecraft.server.level.ServerChunkCache cache,
            net.minecraft.world.level.ChunkPos pos,
            int ticketLevel,
            boolean add) {
        org.bukkit.plugin.Plugin plugin = callingPlugin();
        if (ticketLevel > net.minecraft.server.level.ChunkLevel.MAX_LEVEL || plugin == null) {
            return;
        }
        org.bukkit.World world = world(cache.getLevel());
        Nms.host().runOnServer(() -> {
            if (add) {
                world.addPluginChunkTicket(pos.x(), pos.z(), plugin);
            } else {
                world.removePluginChunkTicket(pos.x(), pos.z(), plugin);
            }
        });
    }

    private static final StackWalker WALKER = StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    /** The plugin whose code called into Mojang's classes; null when none did. */
    private static org.bukkit.plugin.Plugin callingPlugin() {
        return WALKER.walk(frames -> frames.map(StackWalker.StackFrame::getDeclaringClass)
                .map(PaperMembers::plugin)
                .filter(java.util.Objects::nonNull)
                .findFirst()
                .orElse(null));
    }

    private static org.bukkit.plugin.Plugin plugin(Class<?> type) {
        try {
            return org.bukkit.plugin.java.JavaPlugin.getProvidingPlugin(type);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return null;
        }
    }

    // PlayerChatMessage.AdventureView: the Adventure view of a chat message

    public static java.time.Instant chatTimestamp(net.minecraft.network.chat.PlayerChatMessage message) {
        return message.timeStamp();
    }

    public static long chatSalt(net.minecraft.network.chat.PlayerChatMessage message) {
        return message.salt();
    }

    public static net.kyori.adventure.chat.SignedMessage.Signature chatSignature(
            net.minecraft.network.chat.PlayerChatMessage message) {
        net.minecraft.network.chat.MessageSignature signature = message.signature();
        return signature == null ? null : net.kyori.adventure.chat.SignedMessage.signature(signature.bytes());
    }

    public static net.kyori.adventure.text.Component chatUnsignedContent(
            net.minecraft.network.chat.PlayerChatMessage message) {
        net.minecraft.network.chat.Component unsigned = message.unsignedContent();
        return unsigned == null
                ? null
                : net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson()
                        .deserialize(Values.toJson(unsigned));
    }

    public static String chatMessage(net.minecraft.network.chat.PlayerChatMessage message) {
        return message.signedContent();
    }

    public static net.kyori.adventure.identity.Identity chatIdentity(
            net.minecraft.network.chat.PlayerChatMessage message) {
        return message.isSystem()
                ? net.kyori.adventure.identity.Identity.nil()
                : net.kyori.adventure.identity.Identity.identity(message.sender());
    }

    /** The current tick of {@code MinecraftServer.currentTick}, set each tick while NMS mode runs. */
    public static void serverTick(int tick) {
        CurrentTick.FIELD.set(tick);
    }

    private static final class CurrentTick {
        static final java.lang.invoke.VarHandle FIELD;

        static {
            try {
                FIELD = java.lang.invoke.MethodHandles.publicLookup()
                        .findStaticVarHandle(net.minecraft.server.MinecraftServer.class, "currentTick", int.class);
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }
    }
}
