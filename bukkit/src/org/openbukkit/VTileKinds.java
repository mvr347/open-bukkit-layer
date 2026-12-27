// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.destroystokyo.paper.profile.PlayerProfile;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.Registry;
import org.bukkit.SkullType;
import org.bukkit.block.BlockFace;
import org.bukkit.block.banner.Pattern;
import org.bukkit.block.sign.Side;
import org.bukkit.block.sign.SignSide;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * The kinds of block state with a block entity other than containers, each over its block
 * entity's data as Vanilla saves it: signs, heads, spawners, beacons, command blocks, lecterns,
 * jukeboxes, campfires, end gateways, beds, beehives, decorated pots, chiseled bookshelves,
 * brushable blocks, sculk sensors and shriekers, structure blocks and banners.
 */
final class VTileKinds {
    private VTileKinds() {}

    /** A kind: its base class and the API interfaces its generated class adds. */
    private record Kind(Class<? extends VTileState> base, Class<?>... api) {}

    /** The kinds by block entity type; other block entities are plain tile states. */
    private static final Map<String, Kind> KINDS = Map.ofEntries(
            Map.entry("minecraft:chest", new Kind(VContainerState.VChest.class)),
            Map.entry("minecraft:trapped_chest", new Kind(VContainerState.VChest.class)),
            Map.entry(
                    "minecraft:barrel",
                    new Kind(VContainerState.class, org.bukkit.block.Barrel.class, VLidded.class, VLootRecords.class)),
            Map.entry(
                    "minecraft:shulker_box",
                    new Kind(
                            VContainerState.class,
                            org.bukkit.block.ShulkerBox.class,
                            VLidded.class,
                            VLootRecords.class)),
            Map.entry("minecraft:dispenser", new Kind(VBlockSources.VDispenser.class)),
            Map.entry("minecraft:dropper", new Kind(VBlockSources.VDropper.class)),
            Map.entry(
                    "minecraft:hopper",
                    new Kind(VContainerState.class, org.bukkit.block.Hopper.class, VLootRecords.class)),
            Map.entry(
                    "minecraft:crafter",
                    new Kind(VContainerState.class, org.bukkit.block.Crafter.class, VLootRecords.class)),
            Map.entry("minecraft:furnace", new Kind(VContainerState.VFurnace.class, VBlockRound3.KFurnaceSpeed.class)),
            Map.entry(
                    "minecraft:blast_furnace",
                    new Kind(
                            VContainerState.VFurnace.class,
                            org.bukkit.block.BlastFurnace.class,
                            VBlockRound3.KFurnaceSpeed.class)),
            Map.entry(
                    "minecraft:smoker",
                    new Kind(
                            VContainerState.VFurnace.class,
                            org.bukkit.block.Smoker.class,
                            VBlockRound3.KFurnaceSpeed.class)),
            Map.entry(
                    "minecraft:brewing_stand",
                    new Kind(VContainerState.VBrewingStand.class, VBlockRound3.KBrewTime.class)),
            Map.entry("minecraft:sign", new Kind(VSign.class)),
            Map.entry("minecraft:hanging_sign", new Kind(VSign.class, org.bukkit.block.HangingSign.class)),
            Map.entry("minecraft:skull", new Kind(VSkull.class)),
            Map.entry("minecraft:mob_spawner", new Kind(VTileMachines.VSpawner.class)),
            Map.entry("minecraft:beacon", new Kind(VTileMachines.VBeacon.class)),
            Map.entry("minecraft:command_block", new Kind(VTileMachines.VCommandBlock.class)),
            Map.entry("minecraft:lectern", new Kind(VLectern.class)),
            Map.entry("minecraft:jukebox", new Kind(VJukebox.class, VBlockRound3.KJukeboxPlay.class)),
            Map.entry("minecraft:campfire", new Kind(VCampfire.class, VBlockRound3.KCampfireSlots.class)),
            Map.entry("minecraft:end_gateway", new Kind(VEndGateway.class)),
            Map.entry("minecraft:bed", new Kind(VBed.class)),
            Map.entry("minecraft:beehive", new Kind(VBeehive.class)),
            Map.entry("minecraft:decorated_pot", new Kind(VDecoratedPot.class, VBlockRound3.KPotWobble.class)),
            Map.entry("minecraft:chiseled_bookshelf", new Kind(VBookshelf.class)),
            Map.entry("minecraft:brushable_block", new Kind(VBrushable.class)),
            Map.entry("minecraft:piston", new Kind(VMovingPiston.class)),
            Map.entry("minecraft:sculk_sensor", new Kind(VSculkSensor.class, VBlockRound3.KSculkRange.class)),
            Map.entry(
                    "minecraft:calibrated_sculk_sensor",
                    new Kind(
                            VSculkSensor.class,
                            org.bukkit.block.CalibratedSculkSensor.class,
                            VBlockRound3.KSculkRange.class)),
            Map.entry("minecraft:sculk_shrieker", new Kind(VSculkShrieker.class, VBlockRound3.KShriek.class)),
            Map.entry("minecraft:structure_block", new Kind(VTileMachines.VStructure.class)),
            Map.entry("minecraft:banner", new Kind(VBanner.class)),
            Map.entry("minecraft:comparator", new Kind(VTileState.class, org.bukkit.block.Comparator.class)),
            Map.entry(
                    "minecraft:daylight_detector", new Kind(VTileState.class, org.bukkit.block.DaylightDetector.class)),
            Map.entry("minecraft:enchanting_table", new Kind(VTileState.class, org.bukkit.block.EnchantingTable.class)),
            Map.entry(
                    "minecraft:ender_chest",
                    new Kind(
                            VTileState.class,
                            org.bukkit.block.EnderChest.class,
                            VLidded.class,
                            VBlockRound3.KEnderChestBlocked.class)),
            Map.entry("minecraft:conduit", new Kind(VTrialBlocks.VConduit.class)),
            Map.entry("minecraft:bell", new Kind(VBell.class)),
            Map.entry("minecraft:jigsaw", new Kind(VTileState.class, org.bukkit.block.Jigsaw.class)),
            Map.entry(
                    "minecraft:sculk_catalyst",
                    new Kind(
                            VTileState.class, org.bukkit.block.SculkCatalyst.class, VBlockRound3.KCatalystBloom.class)),
            Map.entry("minecraft:trial_spawner", new Kind(VTrialBlocks.VTrialSpawner.class)),
            Map.entry("minecraft:vault", new Kind(VTrialBlocks.VVault.class)),
            Map.entry(
                    "minecraft:creaking_heart",
                    new Kind(
                            VTileState.class, org.bukkit.block.CreakingHeart.class, VBlockRound3.KCreakingHeart.class)),
            Map.entry(
                    "minecraft:shelf",
                    new Kind(VTileState.class, org.bukkit.block.Shelf.class, VBlockRound3.KShelf.class)),
            Map.entry(
                    "minecraft:copper_golem_statue",
                    new Kind(VTileState.class, org.bukkit.block.CopperGolemStatue.class)),
            Map.entry("minecraft:test_block", new Kind(VTileState.class, org.bukkit.block.TestBlock.class)),
            Map.entry(
                    "minecraft:test_instance_block",
                    new Kind(VTileState.class, org.bukkit.block.TestInstanceBlock.class)));

    private static final Map<String, java.lang.invoke.MethodHandle> CONSTRUCTORS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * CraftBukkit's class name of the block states of a block entity type, which plugins cast to
     * ({@code CraftChest}, {@code CraftCreatureSpawner}): {@code Craft} and the type's name in camel
     * case, except where CraftBukkit names it otherwise.
     */
    static String craftName(String id) {
        String path = id.substring(id.indexOf(':') + 1);
        String simple = switch (path) {
            case "trapped_chest" -> "Chest";
            case "mob_spawner" -> "CreatureSpawner";
            case "furnace" -> "FurnaceFurnace";
            case "piston" -> "MovingPiston";
            default -> {
                StringBuilder b = new StringBuilder();
                for (String part : path.split("_")) {
                    b.append(Character.toUpperCase(part.charAt(0))).append(part, 1, part.length());
                }
                yield b.toString();
            }
        };
        return "org.bukkit.craftbukkit.block.Craft" + simple;
    }

    /** NMS mode: the class of a kind's states under its CraftBukkit name. */
    private static Class<?> named(String id, Kind kind) {
        Class<?> base = kind.base() == VSkull.class ? VSkullHandle.class : kind.base();
        return Impl.named(base, craftName(id), org.bukkit.craftbukkit.block.CraftBlockState.class, kind.api());
    }

    /**
     * NMS mode: the state class of a CraftBukkit name ({@code CraftChest}), made when a plugin asks
     * for it ({@code instanceof}, a lookup by name) before any such state exists; null for other names.
     */
    static Class<?> craftClass(String name) {
        for (Map.Entry<String, Kind> e : KINDS.entrySet()) {
            if (craftName(e.getKey()).equals(name)) {
                return named(e.getKey(), e.getValue());
            }
        }
        return null;
    }

    /** The state of a block with a block entity: the kind of its block entity type, with its data as the snapshot. */
    static VTileState create(VWorld world, int x, int y, int z, int state) {
        Map<String, Object> data = NativeAccess.tileOrEmpty(world, x, y, z);
        if (data.isEmpty()) {
            // A moving piston in its own physics event: its block entity comes right after the block.
            data.put("id", blockEntityId(Materials.of(state), Map.of()));
        }
        VTileState tile = of(world, x, y, z, state, data);
        tile.entity = VMenuTarget.entityAt(world, x, y, z);
        return tile;
    }

    /** The state of a block whose block entity data is {@code nbt} (with its {@code id}). */
    static VTileState of(VWorld world, int x, int y, int z, int state, Map<String, Object> nbt) {
        String id = nbt.get("id") instanceof String s ? s : "";
        java.lang.invoke.MethodHandle make = CONSTRUCTORS.computeIfAbsent(id, k -> {
            Kind kind = KINDS.get(k);
            try {
                Class<?> c = kind == null
                        ? Impl.of(VTileState.class)
                        : NmsMode.attached() ? named(k, kind) : Impl.of(kind.base(), kind.api());
                return java.lang.invoke.MethodHandles.privateLookupIn(c, java.lang.invoke.MethodHandles.lookup())
                        .findConstructor(
                                c,
                                java.lang.invoke.MethodType.methodType(
                                        void.class, VWorld.class, int.class, int.class, int.class, int.class))
                        .asType(java.lang.invoke.MethodType.methodType(
                                VTileState.class, VWorld.class, int.class, int.class, int.class, int.class));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        });
        try {
            VTileState s = (VTileState) make.invokeExact(world, x, y, z, state);
            s.snapshot(nbt);
            // These are read directly by plugins through CraftBlockEntityState's fields.
            if (NmsMode.running() && (s instanceof VSkullHandle || s instanceof VTileMachines.VSpawner)) {
                if (s.isPlaced()) {
                    s.getTileEntity();
                }
                if (s instanceof VSkullHandle skull) {
                    skull.readProfile();
                } else {
                    s.getSnapshot();
                }
            }
            if (s instanceof VContainerState c) {
                c.kind = id;
            }
            return s;
        } catch (Throwable t) {
            throw org.openbukkit.jvm.Native.rethrow(t);
        }
    }

    // ----- Block states of items (BlockStateMeta)

    static final String BLOCK_ENTITY_DATA = "minecraft:block_entity_data";
    static final String CONTAINER = "minecraft:container";

    /** The block entity type of a block item: its data's id, else the type by the block's name and tags. */
    static String blockEntityId(Material type, Map<String, Object> components) {
        if (components.get(BLOCK_ENTITY_DATA) instanceof Map<?, ?> d && d.get("id") instanceof String id) {
            return id;
        }
        String n = type.getKey().getKey();
        if (org.bukkit.Tag.SHULKER_BOXES.isTagged(type)) {
            return "minecraft:shulker_box";
        } else if (org.bukkit.Tag.ALL_HANGING_SIGNS.isTagged(type)) {
            return "minecraft:hanging_sign";
        } else if (org.bukkit.Tag.ALL_SIGNS.isTagged(type)) {
            return "minecraft:sign";
        } else if (org.bukkit.Tag.BEDS.isTagged(type)) {
            return "minecraft:bed";
        } else if (org.bukkit.Tag.BANNERS.isTagged(type)) {
            return "minecraft:banner";
        } else if (org.bukkit.Tag.CAMPFIRES.isTagged(type)) {
            return "minecraft:campfire";
        } else if (org.bukkit.Tag.BEEHIVES.isTagged(type)) {
            return "minecraft:beehive";
        } else if (n.endsWith("_head") || n.endsWith("_skull")) {
            return "minecraft:skull";
        } else if (n.startsWith("suspicious_")) {
            return "minecraft:brushable_block";
        } else if (n.endsWith("command_block")) {
            return "minecraft:command_block";
        }
        return switch (n) {
            case "spawner" -> "minecraft:mob_spawner";
            case "moving_piston" -> "minecraft:piston";
            default -> "minecraft:" + n;
        };
    }

    /** The block state an item would place, from its components; null for an item without a block entity. */
    static VTileState ofItem(Material type, Map<String, Object> components) {
        if (!(type.asBlockType() instanceof org.openbukkit.registry.VBlockType t) || !t.hasBlockEntity()) {
            return null;
        }
        Map<String, Object> nbt = new LinkedHashMap<>();
        if (components.get(BLOCK_ENTITY_DATA) instanceof Map<?, ?> d) {
            d.forEach((k, v) -> nbt.put(k.toString(), v));
        }
        nbt.put("id", blockEntityId(type, components));
        List<Object> items = new ArrayList<>();
        for (Object o : VTileState.list(components.get(CONTAINER))) {
            if (o instanceof Map<?, ?> m
                    && m.get("slot") instanceof Number slot
                    && m.get("item") instanceof Map<?, ?> item) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("Slot", (byte) slot.intValue());
                item.forEach((k, v) -> entry.put(k.toString(), v));
                items.add(entry);
            }
        }
        if (!items.isEmpty()) {
            nbt.put("Items", items);
        }
        return of(null, 0, 0, 0, Materials.state(type), nbt);
    }

    /** Stores a block state into an item's components: its items as the container, the rest as block entity data. */
    static void toItem(VTileState state, Map<String, Object> components) {
        Map<String, Object> nbt = new LinkedHashMap<>(state.nbt());
        List<Object> container = new ArrayList<>();
        for (Object o : VTileState.list(nbt.remove("Items"))) {
            if (o instanceof Map<?, ?> m && m.get("Slot") instanceof Number slot) {
                Map<String, Object> item = new LinkedHashMap<>();
                m.forEach((k, v) -> item.put(k.toString(), v));
                item.remove("Slot");
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("slot", slot.intValue());
                entry.put("item", item);
                container.add(entry);
            }
        }
        nbt.remove("x");
        nbt.remove("y");
        nbt.remove("z");
        if (state.persistentDataChanged()) {
            nbt.put(VTileState.KEY, state.persistentData());
        }
        if (container.isEmpty()) {
            components.remove(CONTAINER);
        } else {
            components.put(CONTAINER, container);
        }
        if (nbt.size() <= 1) {
            components.remove(BLOCK_ENTITY_DATA);
        } else {
            components.put(BLOCK_ENTITY_DATA, nbt);
        }
    }

    static NamespacedKey key(Object v) {
        return v instanceof String s ? NamespacedKey.fromString(s) : null;
    }

    private static int[] pos(Location l) {
        return new int[] {l.getBlockX(), l.getBlockY(), l.getBlockZ()};
    }

    /** The yaw of a block face (south 0, west 90). */
    private static float yaw(BlockFace f) {
        return (float) Math.toDegrees(Math.atan2(-f.getModX(), f.getModZ()));
    }

    // ----- Signs

    /** A sign or hanging sign: both sides' text, colour and glow, and whether it is waxed. */
    public abstract static class VSign extends VTileState implements org.bukkit.block.Sign {
        protected VSign(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        @Override
        public SignSide getSide(Side side) {
            if (side == null) {
                throw new IllegalArgumentException("side cannot be null");
            }
            return new Text(this, side == Side.BACK ? "back_text" : "front_text");
        }

        @Override
        public SignSide getTargetSide(Player player) {
            VEntityKinds.notNull(player, "player");
            return getSide(getInteractableSideFor(player.getX(), player.getZ()));
        }

        @Override
        public Side getInteractableSideFor(double px, double pz) {
            org.bukkit.block.data.BlockData d = getBlockData();
            float rot;
            double cx = 0.5;
            double cz = 0.5;
            if (d instanceof org.bukkit.block.data.Rotatable r) {
                rot = yaw(r.getRotation());
            } else if (d instanceof org.bukkit.block.data.Directional f) {
                rot = yaw(f.getFacing());
                // A wall sign hangs at the side of the block it is attached to.
                cx -= f.getFacing().getModX() * 0.4375;
                cz -= f.getFacing().getModZ() * 0.4375;
            } else {
                return Side.FRONT;
            }
            double dx = px - (x + cx);
            double dz = pz - (z + cz);
            if (!Double.isFinite(dx) || !Double.isFinite(dz)) {
                // Vanilla's Mth.atan2 gives NaN for an infinite distance: the angle test fails
                return Side.BACK;
            }
            float angle = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90;
            float diff = Math.abs(((angle - rot) % 360 + 540) % 360 - 180);
            return diff <= 90 ? Side.FRONT : Side.BACK;
        }

        /** The player allowed to edit the sign now (the one whose editor is open), null for none. */
        @Override
        public java.util.UUID getAllowedEditorUniqueId() {
            return isPlaced()
                    ? NativeProps.blockUuid(
                            this, org.openbukkit.abi.SoulBlocks.BLOCK_PROP_SIGN_EDITOR, "Sign.getAllowedEditorUniqueId")
                    : null;
        }

        @Override
        public Player getAllowedEditor() {
            java.util.UUID id = getAllowedEditorUniqueId();
            return id == null ? null : org.bukkit.Bukkit.getPlayer(id);
        }

        /** Sets the sign's editor on the placed sign at once (the server keeps it with the block, not in its data). */
        @Override
        public void setAllowedEditorUniqueId(java.util.UUID uuid) {
            if (!isPlaced()) {
                throw new IllegalStateException("The blockState must be placed to call this method");
            }
            NativeProps.setBlock(
                    this,
                    org.openbukkit.abi.SoulBlocks.BLOCK_PROP_SIGN_EDITOR,
                    () -> NativeProps.uuid(uuid),
                    "Sign.setAllowedEditorUniqueId");
        }

        @Override
        public boolean isWaxed() {
            return getBool("is_waxed");
        }

        @Override
        public void setWaxed(boolean waxed) {
            put("is_waxed", waxed);
        }

        /** {@code allow_op_features}: the click events of the lines run commands. */
        @Override
        public boolean isOperatorFeaturesAllowed() {
            return getBool("allow_op_features");
        }

        @Override
        public void setOperatorFeaturesAllowed(boolean allowed) {
            put("allow_op_features", allowed);
        }

        /** One side's text as a view of the sign's snapshot. */
        private record Text(VSign sign, String key) implements SignSide {
            @SuppressWarnings("unchecked")
            private Map<String, Object> data() {
                return sign.get(key) instanceof Map<?, ?> m
                        ? new LinkedHashMap<>((Map<String, Object>) m)
                        : new LinkedHashMap<>();
            }

            @Override
            public List<Component> lines() {
                List<Component> out = new ArrayList<>();
                List<?> messages = list(data().get("messages"));
                for (int i = 0; i < 4; i++) {
                    out.add(i < messages.size() ? textOf(messages.get(i)) : Component.empty());
                }
                return out;
            }

            @Override
            public Component line(int index) {
                if (index < 0 || index > 3) {
                    throw new IndexOutOfBoundsException(index);
                }
                return lines().get(index);
            }

            @Override
            public void line(int index, Component line) {
                if (index < 0 || index > 3) {
                    throw new IndexOutOfBoundsException(index);
                }
                if (line == null) {
                    throw new IllegalArgumentException("line cannot be null");
                }
                Map<String, Object> d = data();
                Object value = textNbt(line);
                List<Object> messages = new ArrayList<>(list(d.get("messages")));
                while (messages.size() < 4) messages.add("");
                messages.set(index, value);
                d.put("messages", messages);
                // An absent filter uses the original lines. Keep distinct filters on untouched lines.
                if (d.get("filtered_messages") instanceof List<?> existing && existing.size() == 4) {
                    List<Object> filtered = new ArrayList<>(existing);
                    filtered.set(index, value);
                    if (filtered.equals(messages)) d.remove("filtered_messages");
                    else d.put("filtered_messages", filtered);
                }
                sign.put(key, d);
            }

            @Override
            public String[] getLines() {
                String[] out = new String[4];
                for (int i = 0; i < 4; i++) {
                    out[i] = getLine(i);
                }
                return out;
            }

            @Override
            public String getLine(int index) {
                return net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                        .serialize(line(index));
            }

            @Override
            public void setLine(int index, String line) {
                line(index, Texts.legacy(java.util.Objects.requireNonNull(line, "line")));
            }

            @Override
            public boolean isGlowingText() {
                Object v = data().get("has_glowing_text");
                return v instanceof Boolean b ? b : v instanceof Number n && n.intValue() != 0;
            }

            @Override
            public void setGlowingText(boolean glowing) {
                Map<String, Object> d = data();
                d.put("has_glowing_text", glowing);
                sign.put(key, d);
            }

            @Override
            public DyeColor getColor() {
                DyeColor c = data().get("color") instanceof String s ? VBannerState.dye(s) : null;
                return c == null ? DyeColor.BLACK : c;
            }

            @Override
            public void setColor(DyeColor color) {
                Map<String, Object> d = data();
                d.put("color", (color == null ? DyeColor.BLACK : color).name().toLowerCase(Locale.ROOT));
                sign.put(key, d);
            }
        }
    }

    // ----- Heads

    /** NMS plugins set the profile on the generated CraftSkull and then call update. */
    public abstract static class VSkullHandle extends VSkull {
        @Impl.Mirrored
        public net.minecraft.world.item.component.ResolvableProfile profile;

        protected VSkullHandle(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        void readProfile() {
            if (getSnapshot() instanceof net.minecraft.world.level.block.entity.SkullBlockEntity skull) {
                profile = skull.getOwnerProfile();
                Impl.mirror(this);
            }
        }

        @Override
        public boolean update(boolean force, boolean applyPhysics) {
            try {
                var reflected = (net.minecraft.world.item.component.ResolvableProfile)
                        getClass().getDeclaredField("profile").get(this);
                if (reflected != null && reflected != profile) {
                    setPlayerProfile(VSkullMetaHandle.bukkitProfile(reflected.partialProfile()));
                    profile = reflected;
                }
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
            return super.update(force, applyPhysics);
        }
    }

    /** A head: its owner's profile, the note block sound, its rotation and kind. */
    public abstract static class VSkull extends VTileState implements org.bukkit.block.Skull {
        protected VSkull(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        @Override
        public boolean hasOwner() {
            return get("profile") != null;
        }

        @Override
        public String getOwner() {
            PlayerProfile p = getPlayerProfile();
            return p == null ? null : p.getName();
        }

        @Override
        public boolean setOwner(String name) {
            if (name == null || name.isEmpty() || name.length() > 16) {
                return false;
            }
            put("profile", new LinkedHashMap<>(Map.of("name", name)));
            return true;
        }

        @Override
        public OfflinePlayer getOwningPlayer() {
            PlayerProfile p = getPlayerProfile();
            if (p == null) {
                return null;
            }
            return p.getId() != null
                    ? Bukkit.getOfflinePlayer(p.getId())
                    : p.getName() != null ? Bukkit.getOfflinePlayer(p.getName()) : null;
        }

        @Override
        public void setOwningPlayer(OfflinePlayer player) {
            if (player == null) {
                throw new IllegalArgumentException("Player cannot be null");
            }
            setPlayerProfile(VProfile.create(player.getUniqueId(), player.getName()));
        }

        @Override
        public PlayerProfile getPlayerProfile() {
            return VSkullMeta.profile(get("profile"));
        }

        @Override
        public void setPlayerProfile(PlayerProfile profile) {
            if (profile == null) {
                throw new IllegalArgumentException("Profile cannot be null");
            }
            put("profile", VSkullMeta.nbt(profile));
        }

        @Override
        public io.papermc.paper.datacomponent.item.ResolvableProfile getProfile() {
            Object p = get("profile");
            return p == null
                    ? null
                    : (io.papermc.paper.datacomponent.item.ResolvableProfile) VComponents.read("minecraft:profile", p);
        }

        @Override
        public void setProfile(io.papermc.paper.datacomponent.item.ResolvableProfile profile) {
            if (profile == null) {
                clearField("profile");
                return;
            }
            put("profile", VComponents.write("minecraft:profile", profile));
        }

        @Override
        public org.bukkit.profile.PlayerProfile getOwnerProfile() {
            return getPlayerProfile();
        }

        @Override
        public void setOwnerProfile(org.bukkit.profile.PlayerProfile profile) {
            if (profile == null) {
                throw new IllegalArgumentException("Profile cannot be null");
            }
            setPlayerProfile(VSkullMeta.paper(profile));
        }

        @Override
        public NamespacedKey getNoteBlockSound() {
            return key(get("note_block_sound"));
        }

        @Override
        public void setNoteBlockSound(NamespacedKey sound) {
            if (sound == null) {
                clearField("note_block_sound");
                return;
            }
            put("note_block_sound", sound.toString());
        }

        @Override
        public BlockFace getRotation() {
            org.bukkit.block.data.BlockData d = getBlockData();
            return d instanceof org.bukkit.block.data.Rotatable r
                    ? r.getRotation()
                    : d instanceof org.bukkit.block.data.Directional f ? f.getFacing() : BlockFace.SELF;
        }

        @Override
        public void setRotation(BlockFace rotation) {
            org.bukkit.block.data.BlockData d = getBlockData();
            if (d instanceof org.bukkit.block.data.Rotatable r) {
                r.setRotation(rotation);
            } else if (d instanceof org.bukkit.block.data.Directional f) {
                f.setFacing(rotation);
            }
            setBlockData(d);
        }

        @Override
        public SkullType getSkullType() {
            String n = getType().name();
            return n.startsWith("WITHER_SKELETON")
                    ? SkullType.WITHER
                    : n.startsWith("SKELETON")
                            ? SkullType.SKELETON
                            : n.startsWith("ZOMBIE")
                                    ? SkullType.ZOMBIE
                                    : n.startsWith("CREEPER")
                                            ? SkullType.CREEPER
                                            : n.startsWith("DRAGON")
                                                    ? SkullType.DRAGON
                                                    : n.startsWith("PIGLIN") ? SkullType.PIGLIN : SkullType.PLAYER;
        }

        @Override
        public void setSkullType(SkullType type) {
            throw new UnsupportedOperationException("Must change block type");
        }

        @Override
        public Component customName() {
            return text("custom_name");
        }

        @Override
        public void customName(Component name) {
            if (name == null) clearField("custom_name");
            else put("custom_name", textNbt(name));
        }
    }

    // ----- Lecterns and jukeboxes

    /** A lectern: its book and open page. */
    public abstract static class VLectern extends VTileState implements org.bukkit.block.Lectern {
        protected VLectern(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        @Override
        public int getPage() {
            return getInt("Page", 0);
        }

        @Override
        public void setPage(int page) {
            put("Page", Math.max(0, page));
        }

        @Override
        public org.bukkit.inventory.Inventory getInventory() {
            return VBlockInventory.create(this, "minecraft:lectern", true);
        }

        @Override
        public org.bukkit.inventory.Inventory getSnapshotInventory() {
            return VBlockInventory.create(this, "minecraft:lectern", false);
        }
    }

    /** A jukebox: its record and whether it plays. */
    public abstract static class VJukebox extends VTileState implements org.bukkit.block.Jukebox {
        protected VJukebox(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        /** The placed jukebox's song stops; the record stays in it. */
        @Override
        public void stopPlaying() {
            if (!isPlaced()) {
                throw new IllegalStateException("The block state is not placed");
            }
            VBlockSources.blockCall(world, x, y, z, org.openbukkit.abi.SoulBlocks::stop_jukebox, "Jukebox.stopPlaying");
        }

        @Override
        public ItemStack getRecord() {
            VItemStack s = item("RecordItem");
            return s == null ? VItemStack.empty() : s;
        }

        @Override
        public void setRecord(ItemStack record) {
            putItem("RecordItem", record);
            if (getBlockData() instanceof org.bukkit.block.data.type.Jukebox j) {
                j.setHasRecord(record != null && !record.isEmpty());
                setBlockData(j);
            }
        }

        @Override
        public boolean hasRecord() {
            return item("RecordItem") != null;
        }

        @Override
        public Material getPlaying() {
            VItemStack s = item("RecordItem");
            return s == null ? Material.AIR : s.getType();
        }

        @Override
        public void setPlaying(Material record) {
            setRecord(record == null || record.isAir() ? null : new ItemStack(record));
        }

        @Override
        public boolean isPlaying() {
            return hasRecord() && get("ticks_since_song_started") != null;
        }

        @Override
        public org.bukkit.inventory.JukeboxInventory getInventory() {
            return (org.bukkit.inventory.JukeboxInventory) VBlockInventory.create(this, "minecraft:jukebox", true);
        }

        @Override
        public org.bukkit.inventory.JukeboxInventory getSnapshotInventory() {
            return (org.bukkit.inventory.JukeboxInventory) VBlockInventory.create(this, "minecraft:jukebox", false);
        }
    }

    // ----- Campfires

    /** A campfire: its four items and their cooking times. */
    public abstract static class VCampfire extends VTileState implements org.bukkit.block.Campfire {
        protected VCampfire(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        @Override
        public int getSize() {
            return 4;
        }

        private static void check(int index) {
            if (index < 0 || index > 3) {
                throw new IllegalArgumentException("Index " + index + " out of bounds for length 4");
            }
        }

        @Override
        public ItemStack getItem(int index) {
            check(index);
            for (Object o : list(get("Items"))) {
                if (o instanceof Map<?, ?> m && m.get("Slot") instanceof Number n && n.intValue() == index) {
                    Map<Object, Object> item = new LinkedHashMap<>(m);
                    item.remove("Slot");
                    VItemStack s = VItemStack.fromSnbt(Snbt.write(item));
                    return s.isEmpty() ? null : s;
                }
            }
            return null;
        }

        @Override
        public void setItem(int index, ItemStack item) {
            check(index);
            List<Object> items = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                ItemStack s = i == index ? item : getItem(i);
                if (s != null && !s.isEmpty()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("Slot", (byte) i);
                    m.putAll(itemNbt(s));
                    items.add(m);
                }
            }
            put("Items", items);
        }

        private int[] times(String key) {
            return get(key) instanceof int[] a && a.length == 4 ? a.clone() : new int[4];
        }

        @Override
        public int getCookTime(int index) {
            check(index);
            return times("CookingTimes")[index];
        }

        @Override
        public void setCookTime(int index, int time) {
            check(index);
            int[] t = times("CookingTimes");
            t[index] = time;
            put("CookingTimes", t);
        }

        @Override
        public int getCookTimeTotal(int index) {
            check(index);
            return times("CookingTotalTimes")[index];
        }

        @Override
        public void setCookTimeTotal(int index, int time) {
            check(index);
            int[] t = times("CookingTotalTimes");
            t[index] = time;
            put("CookingTotalTimes", t);
        }
    }

    // ----- End gateways, beds, beehives

    /** An end gateway: its exit, age and whether it teleports exactly. */
    public abstract static class VEndGateway extends VTileState implements org.bukkit.block.EndGateway {
        protected VEndGateway(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        @Override
        public Location getExitLocation() {
            return get("exit_portal") instanceof int[] a && a.length == 3
                    ? new Location(world, a[0], a[1], a[2])
                    : null;
        }

        @Override
        public void setExitLocation(Location location) {
            if (location == null) {
                clearField("exit_portal");
                return;
            }
            if (location.getWorld() != null && !location.getWorld().equals(world)) {
                throw new IllegalArgumentException("Cannot set exit location to different world");
            }
            put("exit_portal", pos(location));
        }

        @Override
        public boolean isExactTeleport() {
            return getBool("ExactTeleport");
        }

        @Override
        public void setExactTeleport(boolean exact) {
            put("ExactTeleport", exact);
        }

        @Override
        public long getAge() {
            return get("Age") instanceof Number n ? n.longValue() : 0;
        }

        @Override
        public void setAge(long age) {
            put("Age", age);
        }
    }

    /** A bed: its colour is its block type. */
    public abstract static class VBed extends VTileState implements org.bukkit.block.Bed {
        protected VBed(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        @Override
        public DyeColor getColor() {
            String n = getType().name();
            return DyeColor.valueOf(n.substring(0, n.length() - "_BED".length()));
        }

        @Override
        public void setColor(DyeColor color) {
            throw new UnsupportedOperationException("Must set block type to appropriate bed colour");
        }
    }

    /** A bell, rung as Vanilla's {@code attemptToRing}. */
    public abstract static class VBell extends VTileState implements org.bukkit.block.Bell {
        protected VBell(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        /** Rings it from {@code direction} (null: its facing) by {@code entity} (may be null). */
        @Override
        public boolean ring(org.bukkit.entity.Entity entity, org.bukkit.block.BlockFace direction) {
            int face = direction == null ? -1 : BlockFacts.face(direction);
            if (direction != null && face < 0) {
                throw new IllegalArgumentException("Direction must be cartesian, was " + direction);
            }
            var s = org.openbukkit.jvm.Native.scratch();
            java.lang.foreign.MemorySegment pos = s.alloc(org.openbukkit.abi.SoulCore.BlockPos.SIZE);
            pos.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulCore.BlockPos.x, x);
            pos.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulCore.BlockPos.y, y);
            pos.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulCore.BlockPos.z, z);
            java.lang.foreign.MemorySegment who =
                    s.uuid(entity == null ? new java.util.UUID(0, 0) : entity.getUniqueId());
            java.lang.foreign.MemorySegment out = s.alloc(4);
            Ctx.check(
                    org.openbukkit.abi.SoulBlocks.ring_bell(Ctx.current(), Api.world(world.id), pos, who, face, out),
                    "Bell.ring");
            return out.get(java.lang.foreign.ValueLayout.JAVA_INT, 0) != 0;
        }

        /** The bell's state now ({@code BellBlockEntity}, blocks 1.3 {@code bell}). */
        private java.lang.foreign.MemorySegment bellState() {
            var s = org.openbukkit.jvm.Native.scratch();
            java.lang.foreign.MemorySegment pos = s.alloc(org.openbukkit.abi.SoulCore.BlockPos.SIZE);
            pos.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulCore.BlockPos.x, x);
            pos.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulCore.BlockPos.y, y);
            pos.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulCore.BlockPos.z, z);
            java.lang.foreign.MemorySegment out = s.alloc(org.openbukkit.abi.SoulBlocks.BellState.SIZE);
            Ctx.check(org.openbukkit.abi.SoulBlocks.bell(Ctx.current(), Api.world(world.id), pos, out), "Bell");
            return out;
        }

        @Override
        public boolean isShaking() {
            return bellState()
                            .get(
                                    java.lang.foreign.ValueLayout.JAVA_INT,
                                    org.openbukkit.abi.SoulBlocks.BellState.shaking)
                    != 0;
        }

        @Override
        public int getShakingTicks() {
            return bellState()
                    .get(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulBlocks.BellState.shaking_ticks);
        }

        @Override
        public boolean isResonating() {
            return bellState()
                            .get(
                                    java.lang.foreign.ValueLayout.JAVA_INT,
                                    org.openbukkit.abi.SoulBlocks.BellState.resonating)
                    != 0;
        }

        @Override
        public int getResonatingTicks() {
            return bellState()
                    .get(
                            java.lang.foreign.ValueLayout.JAVA_INT,
                            org.openbukkit.abi.SoulBlocks.BellState.resonating_ticks);
        }
    }

    /** A beehive or bee nest: its flower and bees. */
    public abstract static class VBeehive extends VTileState implements org.bukkit.block.Beehive {
        /** Vanilla's bees per hive. */
        private static final int MAX_BEES = 3;

        protected VBeehive(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        @Override
        public Location getFlower() {
            return get("flower_pos") instanceof int[] a && a.length == 3 ? new Location(world, a[0], a[1], a[2]) : null;
        }

        @Override
        public void setFlower(Location location) {
            if (location == null) {
                clearField("flower_pos");
                return;
            }
            if (location.getWorld() != null && !location.getWorld().equals(world)) {
                throw new IllegalArgumentException("Flower must be in same world");
            }
            put("flower_pos", pos(location));
        }

        @Override
        public int getEntityCount() {
            return list(get("bees")).size();
        }

        /** Paper's capacity ({@code Bukkit.MaxEntities}, a plugin's), else Vanilla's 3 bees. */
        @Override
        public int getMaxEntities() {
            return getInt("Bukkit.MaxEntities", MAX_BEES);
        }

        @Override
        public void setMaxEntities(int max) {
            if (max <= 0) {
                throw new IllegalArgumentException("Max bees must be more than 0");
            }
            put("Bukkit.MaxEntities", max);
        }

        @Override
        public boolean isFull() {
            return getEntityCount() >= getMaxEntities();
        }

        private java.lang.foreign.MemorySegment hivePos(org.openbukkit.jvm.Native.Scratch s) {
            java.lang.foreign.MemorySegment pos = s.alloc(org.openbukkit.abi.SoulCore.BlockPos.SIZE);
            pos.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulCore.BlockPos.x, x);
            pos.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulCore.BlockPos.y, y);
            pos.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulCore.BlockPos.z, z);
            return pos;
        }

        /** Paper's {@code releaseBees(state, BEE_RELEASED, true)} on the placed hive (also at night, in rain, blocked). */
        @Override
        public List<org.bukkit.entity.Bee> releaseEntities() {
            List<java.util.UUID> ids = org.openbukkit.jvm.Native.uuids(sink -> {
                var s = org.openbukkit.jvm.Native.scratchKept();
                return org.openbukkit.abi.SoulBlocks.release_bees(Ctx.current(), Api.world(world.id), hivePos(s), sink);
            });
            if (ids == null) {
                throw new IllegalStateException("Beehive.releaseEntities: not loaded or no beehive");
            }
            List<org.bukkit.entity.Bee> bees = new java.util.ArrayList<>();
            for (java.util.UUID id : ids) {
                if (VEntityKinds.entity(id) instanceof org.bukkit.entity.Bee bee) {
                    bees.add(bee);
                }
            }
            return bees;
        }

        /** {@code addOccupant(bee)} on the placed hive at once (Paper adds it to the snapshot). */
        @Override
        public void addEntity(org.bukkit.entity.Bee entity) {
            VEntityKinds.notNull(entity, "Entity");
            var s = org.openbukkit.jvm.Native.scratch();
            java.lang.foreign.MemorySegment pos = hivePos(s);
            java.lang.foreign.MemorySegment out = s.alloc(4);
            Ctx.check(
                    org.openbukkit.abi.SoulBlocks.add_bee(
                            Ctx.current(), Api.world(world.id), pos, s.uuid(entity.getUniqueId()), out),
                    "Beehive.addEntity");
        }

        /** Paper's {@code clearBees}: the snapshot's bees go. */
        @Override
        public void clearEntities() {
            put("bees", new java.util.ArrayList<>());
        }

        /**
         * Vanilla's {@code CampfireBlock.isSmokeyPos}: a lit campfire up to five blocks below,
         * where the first block whose collision reaches into a fence post's box ends the search
         * with the block under it.
         */
        @Override
        public boolean isSedated() {
            org.bukkit.block.Block at = getBlock();
            var post = new org.bukkit.util.BoundingBox(0.375, 0, 0.375, 0.625, 1, 0.625);
            for (int i = 1; i <= 5; i++) {
                org.bukkit.block.Block below = at.getRelative(org.bukkit.block.BlockFace.DOWN, i);
                if (litCampfire(below)) {
                    return true;
                }
                for (org.bukkit.util.BoundingBox box : below.getCollisionShape().getBoundingBoxes()) {
                    if (box.overlaps(post)) {
                        return litCampfire(below.getRelative(org.bukkit.block.BlockFace.DOWN));
                    }
                }
            }
            return false;
        }

        private static boolean litCampfire(org.bukkit.block.Block b) {
            return org.bukkit.Tag.CAMPFIRES.isTagged(b.getType())
                    && b.getBlockData() instanceof org.bukkit.block.data.Lightable l
                    && l.isLit();
        }
    }

    // ----- Decorated pots, chiseled bookshelves, brushable blocks

    /** A decorated pot: its four sherds and its item. */
    public abstract static class VDecoratedPot extends VTileState implements org.bukkit.block.DecoratedPot {
        protected VDecoratedPot(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        /** The sherds in Vanilla's order: back, left, right, front ({@link Side}'s order). */
        private List<Material> sherds() {
            List<Material> out = new ArrayList<>();
            List<?> l = list(get("sherds"));
            for (int i = 0; i < 4; i++) {
                NamespacedKey k = i < l.size() ? key(l.get(i)) : null;
                Material m = k == null ? null : Registry.MATERIAL.get(k);
                out.add(m == null ? Material.BRICK : m);
            }
            return out;
        }

        @Override
        public Material getSherd(Side side) {
            return sherds().get(side.ordinal());
        }

        @Override
        public void setSherd(Side side, Material sherd) {
            if (sherd != null
                    && sherd != Material.BRICK
                    && !org.bukkit.Tag.ITEMS_DECORATED_POT_SHERDS.isTagged(sherd)) {
                throw new IllegalArgumentException("sherd is not a valid sherd material: " + sherd);
            }
            List<Material> s = sherds();
            s.set(side.ordinal(), sherd == null ? Material.BRICK : sherd);
            List<Object> out = new ArrayList<>();
            for (Material m : s) {
                out.add(m.getKey().toString());
            }
            put("sherds", out);
        }

        @Override
        public Map<Side, Material> getSherds() {
            Map<Side, Material> out = new EnumMap<>(Side.class);
            List<Material> s = sherds();
            for (Side side : Side.values()) {
                out.put(side, s.get(side.ordinal()));
            }
            return out;
        }

        @Override
        @SuppressWarnings("deprecation")
        public List<Material> getShards() {
            return sherds();
        }

        @Override
        public org.bukkit.loot.LootTable getLootTable() {
            return VTrialBlocks.lootTable(get("LootTable"));
        }

        @Override
        public void setLootTable(org.bukkit.loot.LootTable table) {
            if (table != null) {
                put("LootTable", table.getKey().toString());
            } else if (get("LootTable") != null) {
                put("LootTable", (byte) 0);
            }
        }

        @Override
        public void setLootTable(org.bukkit.loot.LootTable table, long seed) {
            setLootTable(table);
            setSeed(seed);
        }

        @Override
        public long getSeed() {
            return get("LootTableSeed") instanceof Number n ? n.longValue() : 0;
        }

        @Override
        public void setSeed(long seed) {
            put("LootTableSeed", seed);
        }

        @Override
        public org.bukkit.inventory.DecoratedPotInventory getInventory() {
            return (org.bukkit.inventory.DecoratedPotInventory)
                    VBlockInventory.create(this, "minecraft:decorated_pot", true);
        }

        @Override
        public org.bukkit.inventory.DecoratedPotInventory getSnapshotInventory() {
            return (org.bukkit.inventory.DecoratedPotInventory)
                    VBlockInventory.create(this, "minecraft:decorated_pot", false);
        }
    }

    /** A chiseled bookshelf: its six books and the slot last used. */
    public abstract static class VBookshelf extends VTileState implements org.bukkit.block.ChiseledBookshelf {
        protected VBookshelf(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        @Override
        public int getLastInteractedSlot() {
            return getInt("last_interacted_slot", -1);
        }

        @Override
        public void setLastInteractedSlot(int slot) {
            put("last_interacted_slot", slot);
        }

        @Override
        public int getSlot(org.bukkit.util.Vector position) {
            BlockFace f =
                    getBlockData() instanceof org.bukkit.block.data.Directional d ? d.getFacing() : BlockFace.NORTH;
            double px = position.getX() - Math.floor(position.getX());
            double pz = position.getZ() - Math.floor(position.getZ());
            double py = position.getY() - Math.floor(position.getY());
            double across = switch (f) {
                case NORTH -> 1 - px;
                case SOUTH -> px;
                case WEST -> pz;
                default -> 1 - pz;
            };
            int column = across < 0.375 ? 0 : across < 0.6875 ? 1 : 2;
            return column + (py >= 0.5 ? 0 : 3);
        }

        @Override
        public org.bukkit.inventory.ChiseledBookshelfInventory getInventory() {
            return (org.bukkit.inventory.ChiseledBookshelfInventory)
                    VBlockInventory.create(this, "minecraft:chiseled_bookshelf", true);
        }

        @Override
        public org.bukkit.inventory.ChiseledBookshelfInventory getSnapshotInventory() {
            return (org.bukkit.inventory.ChiseledBookshelfInventory)
                    VBlockInventory.create(this, "minecraft:chiseled_bookshelf", false);
        }
    }

    /** Suspicious sand or gravel: the item in it. */
    public abstract static class VBrushable extends VTileState implements org.bukkit.block.BrushableBlock {
        @Override
        public org.bukkit.loot.LootTable getLootTable() {
            return VTrialBlocks.lootTable(get("LootTable"));
        }

        @Override
        public void setLootTable(org.bukkit.loot.LootTable table) {
            put("LootTable", table == null ? (byte) 0 : table.getKey().toString());
        }

        @Override
        public void setLootTable(org.bukkit.loot.LootTable table, long seed) {
            setLootTable(table);
            setSeed(seed);
        }

        @Override
        public long getSeed() {
            Long kept = VContainerState.keptLoot(this, VLootRecords.Kept.SEED);
            return kept != null ? kept : get("LootTableSeed") instanceof Number n ? n.longValue() : 0;
        }

        @Override
        public void setSeed(long seed) {
            if (!VContainerState.keepLoot(this, VLootRecords.Kept.SEED, seed)) {
                put("LootTableSeed", seed);
            }
        }

        protected VBrushable(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        @Override
        public ItemStack getItem() {
            VItemStack s = item("item");
            return s == null ? VItemStack.empty() : s;
        }

        @Override
        public void setItem(ItemStack item) {
            putItem("item", item);
        }
    }

    // ----- Sculk

    /** A sculk sensor (also calibrated): the frequency it heard last. */
    public abstract static class VSculkSensor extends VTileState implements org.bukkit.block.SculkSensor {
        protected VSculkSensor(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        @Override
        public int getLastVibrationFrequency() {
            return getInt("last_vibration_frequency", 0);
        }

        @Override
        public void setLastVibrationFrequency(int frequency) {
            if (frequency < 0 || frequency > 15) {
                throw new IllegalArgumentException("Vibration frequency must be between 0-15");
            }
            put("last_vibration_frequency", frequency);
        }
    }

    /** A sculk shrieker: its warning level. */
    public abstract static class VSculkShrieker extends VTileState implements org.bukkit.block.SculkShrieker {
        protected VSculkShrieker(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        @Override
        public int getWarningLevel() {
            return getInt("warning_level", 0);
        }

        @Override
        public void setWarningLevel(int level) {
            put("warning_level", level);
        }
    }

    // ----- Banners

    /** A placed banner: its base colour (its block type) and patterns. */
    public abstract static class VBanner extends VTileState implements org.bukkit.block.Banner {
        protected VBanner(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        @Override
        public DyeColor getBaseColor() {
            String n = getType().name().replace("_WALL_BANNER", "").replace("_BANNER", "");
            return DyeColor.valueOf(n);
        }

        @Override
        public List<Pattern> getPatterns() {
            return VBannerState.patterns(get("patterns"));
        }

        @Override
        public void setPatterns(List<Pattern> patterns) {
            put("patterns", VBannerState.patternsNbt(patterns));
        }

        @Override
        public void addPattern(Pattern pattern) {
            List<Pattern> p = getPatterns();
            p.add(pattern);
            setPatterns(p);
        }

        @Override
        public Pattern getPattern(int i) {
            return getPatterns().get(i);
        }

        @Override
        public Pattern removePattern(int i) {
            List<Pattern> p = getPatterns();
            Pattern out = p.remove(i);
            setPatterns(p);
            return out;
        }

        @Override
        public void setPattern(int i, Pattern pattern) {
            List<Pattern> p = getPatterns();
            p.set(i, pattern);
            setPatterns(p);
        }

        @Override
        public int numberOfPatterns() {
            return getPatterns().size();
        }
    }
}
