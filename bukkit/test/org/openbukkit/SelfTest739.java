// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import org.bukkit.Location;
import org.bukkit.entity.EntityType;

/**
 * #739: the calls of entities 1.13, blocks 1.7, worlds 1.10, server 1.5, network 1.2 and data 1.6
 * reach the server (here without one: their version check refuses), and what the layer answers
 * itself (argument checks, snapshot values, entity data, Paper's refusals and constants).
 */
final class SelfTest739 {
    private SelfTest739() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    /** Whether a call reaches the server's newer interface versions (without a server: their check refuses). */
    private static boolean wired(Runnable call) {
        try {
            call.run();
            return false;
        } catch (UnsupportedOperationException e) {
            return e.getMessage() != null && e.getMessage().contains("needs a newer server");
        }
    }

    /** Every call reaches the server; the failure names the first that does not. */
    private static void allWired(String what, Runnable... calls) {
        for (int i = 0; i < calls.length; i++) {
            check(wired(calls[i]), what + " (call " + i + ")");
        }
    }

    private static boolean refuses(Runnable call, Class<? extends RuntimeException> type) {
        try {
            call.run();
            return false;
        } catch (RuntimeException e) {
            return type.isInstance(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T> T entity(VWorld world, EntityType type) {
        return (T) VEntity.create(world, UUID.randomUUID(), type);
    }

    static void run(VWorld world) throws Throwable {
        entities(world);
        blocks();
        worldAndServer(world);
        unsafe(world);
        layerAnswers();
    }

    @SuppressWarnings("deprecation")
    private static void entities(VWorld world) {
        org.bukkit.entity.FishHook hook = entity(world, EntityType.FISHING_BOBBER);
        org.bukkit.entity.Guardian guardian = entity(world, EntityType.GUARDIAN);
        org.bukkit.entity.Phantom phantom = entity(world, EntityType.PHANTOM);
        org.bukkit.entity.Piglin piglin = entity(world, EntityType.PIGLIN);
        org.bukkit.entity.Skeleton skeleton = entity(world, EntityType.SKELETON);
        org.bukkit.entity.Sniffer sniffer = entity(world, EntityType.SNIFFER);
        org.bukkit.entity.SulfurCube cube = entity(world, EntityType.SULFUR_CUBE);
        org.bukkit.entity.ThrownPotion potion = entity(world, EntityType.SPLASH_POTION);
        org.bukkit.entity.WanderingTrader trader = entity(world, EntityType.WANDERING_TRADER);
        org.bukkit.entity.Witch witch = entity(world, EntityType.WITCH);
        org.bukkit.entity.Wither wither = entity(world, EntityType.WITHER);
        org.bukkit.entity.Bee bee = entity(world, EntityType.BEE);
        org.bukkit.entity.Slime slime = entity(world, EntityType.SLIME);
        org.bukkit.entity.FallingBlock falling = entity(world, EntityType.FALLING_BLOCK);
        org.bukkit.entity.ExperienceOrb orb = entity(world, EntityType.EXPERIENCE_ORB);
        org.bukkit.entity.Arrow arrow = entity(world, EntityType.ARROW);
        org.bukkit.entity.minecart.ExplosiveMinecart tnt = entity(world, EntityType.TNT_MINECART);
        org.bukkit.entity.minecart.HopperMinecart hopper = entity(world, EntityType.HOPPER_MINECART);
        check(
                wired(hook::getMaxFishHookDistance)
                        && wired(hook::isRainInfluenced)
                        && wired(() -> hook.setSkyInfluenced(false))
                        && wired(hook::resetFishingState)
                        && wired(() -> hook.retrieve(org.bukkit.inventory.EquipmentSlot.HAND)),
                "fishing hook state and actions reach entities 1.13");
        check(
                refuses(() -> hook.retrieve(org.bukkit.inventory.EquipmentSlot.HEAD), IllegalArgumentException.class)
                        && refuses(() -> hook.setMaxFishHookDistance(0), IllegalArgumentException.class)
                        && refuses(() -> hook.setBiteChance(2), IllegalArgumentException.class),
                "fishing hook arguments are checked");
        allWired(
                "mob states and actions reach entities 1.13",
                guardian::getLaserTicks,
                phantom::getSpawningEntity,
                piglin::getBarterList,
                () -> piglin.addMaterialOfInterest(org.bukkit.Material.GOLD_INGOT),
                skeleton::inPowderedSnowTime,
                sniffer::getExploredLocations,
                sniffer::canDig,
                sniffer::findPossibleDigLocation,
                cube::getFuseTicks,
                cube::ignite,
                potion::splash,
                trader::canDrinkMilk,
                () -> trader.setCanDrinkPotion(false),
                () -> witch.setDrinkingPotion(null),
                wither::canTravelThroughPortals,
                bee::getRollingOverride,
                slime::canWander,
                falling::doesAutoExpire,
                orb::getSpawnReason,
                orb::getSourceEntityId,
                () -> arrow.canHitEntity(witch),
                () -> arrow.hitEntity(witch),
                () -> tnt.explode(2));
        check(
                refuses(hopper::getPickupCooldown, UnsupportedOperationException.class),
                "Paper's removed hopper minecart setting refuses as on Paper");
        arrow.setShotFromCrossbow(true);
    }

    private static void blocks() throws Throwable {
        VWorld world = (VWorld) VWorld.NEW.invokeExact(0L, "minecraft:overworld", "world");
        java.util.function.BiFunction<VWorld, String, VTileState> state =
                (w, id) -> VTileKinds.of(w, 0, 64, 0, 1, Snbt.compound("{id:\"minecraft:" + id + "\"}"));
        var furnace = (org.bukkit.block.Furnace) state.apply(null, "furnace");
        furnace.setCookSpeedMultiplier(2.5);
        check(
                furnace.getCookSpeedMultiplier() == 2.5
                        && refuses(() -> furnace.setCookSpeedMultiplier(201), IllegalArgumentException.class),
                "a detached furnace keeps its cook speed (0 to 200)");
        var brewing = (org.bukkit.block.BrewingStand) state.apply(null, "brewing_stand");
        var sensor = (org.bukkit.block.SculkSensor) state.apply(null, "sculk_sensor");
        check(
                brewing.getRecipeBrewTime() == 400 && sensor.getListenerRange() == 8,
                "brewing time and listener range defaults");
        var campfire = (org.bukkit.block.Campfire) state.apply(null, "campfire");
        check(
                campfire.stopCooking(1)
                        && campfire.isCookingDisabled(1)
                        && !campfire.isCookingDisabled(0)
                        && campfire.startCooking(1)
                        && !campfire.isCookingDisabled(1)
                        && refuses(() -> campfire.isCookingDisabled(4), IllegalArgumentException.class),
                "campfire slots that do not cook");
        ((VTileState) campfire).put("Paper.StopCooking", new byte[] {1, 0, 1, 0});
        check(
                !campfire.stopCooking(0)
                        && campfire.startCooking(2)
                        && campfire.isCookingDisabled(0)
                        && !campfire.isCookingDisabled(2)
                        && ((VTileState) campfire).get("Paper.StopCooking") instanceof byte[],
                "campfire keeps captured slot flags");
        campfire.stopCooking();
        check(campfire.isCookingDisabled(3), "campfire: all slots stop");
        var creakingHeart = (org.bukkit.block.CreakingHeart) state.apply(null, "creaking_heart");
        check(
                creakingHeart.getCreaking() == null
                        && refuses(creakingHeart::spawnCreaking, IllegalStateException.class)
                        && refuses(
                                ((org.bukkit.block.EnderChest) state.apply(null, "ender_chest"))::isBlocked,
                                IllegalStateException.class),
                "detached block states: no creaking, no actions");
        var placedFurnace = (org.bukkit.block.Furnace) state.apply(world, "furnace");
        var jukebox = (org.bukkit.block.Jukebox) state.apply(world, "jukebox");
        var pot = (org.bukkit.block.DecoratedPot) state.apply(world, "decorated_pot");
        var catalyst = (org.bukkit.block.SculkCatalyst) state.apply(world, "sculk_catalyst");
        var shrieker = (org.bukkit.block.SculkShrieker) state.apply(world, "sculk_shrieker");
        var heart = (org.bukkit.block.CreakingHeart) state.apply(world, "creaking_heart");
        var chest = (org.bukkit.block.EnderChest) state.apply(world, "ender_chest");
        check(
                placedFurnace.isSnapshot()
                        && placedFurnace.getCookSpeedMultiplier() == 1
                        && wired(jukebox::startPlaying)
                        && wired(jukebox::eject)
                        && wired(() -> pot.startWobble(org.bukkit.block.DecoratedPot.WobbleStyle.POSITIVE))
                        && wired(() -> catalyst.bloom(io.papermc.paper.math.Position.block(0, 64, 0), 5))
                        && wired(() -> shrieker.tryShriek(null))
                        && wired(heart::spawnCreaking)
                        && wired(heart::spreadResin)
                        && wired(heart::getCreaking)
                        && wired(chest::isBlocked),
                "block settings and actions reach blocks 1.7");
        check(
                java.util.Arrays.stream(VBlockRound3.KShelf.class.getDeclaredMethods())
                        .anyMatch(m -> m.getName().equals("getSnapshotInventory")),
                "shelf inventories");
    }

    @SuppressWarnings("deprecation")
    private static void worldAndServer(VWorld world) {
        Location origin = new Location(world, 0, 64, 0);
        check(
                wired(() -> Layer.server.getServerTickManager().getFrozenTicksToRun())
                        && wired(() -> org.bukkit.Bukkit.getUnsafe().nextEntityId(world)),
                "tick and entity id calls reach server 1.5");
        var player = VPlayer.create(world, UUID.randomUUID(), "Steve");
        check(
                wired(() -> VGameConnection.of(player).reenterConfiguration()),
                "reenterConfiguration reaches network 1.2");
        // The occupancy constants come from the server's API bridge (not there without a server).
        check(
                wired(() -> world.getFullTime(null))
                        && wired(() -> world.isClockPaused(null))
                        && wired(() -> world.setHardcore(true))
                        && wired(() -> world.locateAllPoiInRange(
                                origin, p -> true, 16, io.papermc.paper.entity.poi.PoiType.Occupancy.ANY)),
                "clocks, hardcore and points of interest reach worlds 1.10");
        check(
                refuses(
                                () -> world.locateAllPoiInRange(
                                        origin, p -> true, 0, io.papermc.paper.entity.poi.PoiType.Occupancy.HAS_SPACE),
                                IllegalArgumentException.class)
                        && io.papermc.paper.entity.poi.PoiType.Occupancy.IS_OCCUPIED != null,
                "POI search arguments; occupancy constants exist");
    }

    /** Serialized entity data as Paper writes it: gzip-compressed NBT with id and data version. */
    private static byte[] gzip(Map<String, Object> nbt) throws java.io.IOException {
        var out = new ByteArrayOutputStream();
        try (var gz = new GZIPOutputStream(out)) {
            gz.write(BinaryNbt.write(nbt));
        }
        return out.toByteArray();
    }

    private static void unsafe(VWorld world) throws java.io.IOException {
        Map<String, Object> nbt = new LinkedHashMap<>();
        nbt.put("id", "minecraft:pig");
        nbt.put("Pos", List.of(1.5, 70.0, -2.5));
        nbt.put("UUID", new int[] {1, 2, 3, 4});
        nbt.put("DataVersion", 4000);
        byte[] data = gzip(nbt);
        var unsafe = org.bukkit.Bukkit.getUnsafe();
        UUID kept = new UUID(1L << 32 | 2, 3L << 32 | 4);
        var same = unsafe.deserializeEntity(data, world, true);
        var fresh = unsafe.deserializeEntity(data, world, false);
        check(
                same.getType() == EntityType.PIG
                        && same.getUniqueId().equals(kept)
                        && !fresh.getUniqueId().equals(kept),
                "deserializeEntity: the type, the UUID only when preserved");
        nbt.put("id", "minecraft:player");
        byte[] player = gzip(nbt);
        org.bukkit.entity.LightningStrike bolt = entity(world, EntityType.LIGHTNING_BOLT);
        check(
                refuses(() -> unsafe.deserializeEntity(player, world), IllegalArgumentException.class)
                        && refuses(
                                () -> unsafe.deserializeEntity(new byte[] {1, 2}, world),
                                IllegalArgumentException.class)
                        && refuses(() -> unsafe.serializeEntity(bolt), IllegalArgumentException.class)
                        && refuses(
                                () -> unsafe.serializeEntity(VPlayer.create(world, UUID.randomUUID(), "Alex")),
                                IllegalArgumentException.class),
                "entity serialization refuses players and misc entities without their flags, and bad data");
        var none = io.papermc.paper.registry.set.RegistrySet.<org.bukkit.enchantments.Enchantment>keySet(
                io.papermc.paper.registry.RegistryKey.ENCHANTMENT);
        check(
                refuses(
                        () -> Layer.server.itemFactory.enchantWithLevels(null, 5, none, new java.util.Random()),
                        IllegalArgumentException.class),
                "enchantWithLevels with a key set checks its arguments");
    }

    private static void layerAnswers() throws ReflectiveOperationException {
        var problem = io.papermc.paper.block.bed.BedEnterProblem.TOO_FAR_AWAY;
        check(
                problem.errorMessage() instanceof net.kyori.adventure.text.TranslatableComponent t
                        && t.key().equals("block.minecraft.bed.too_far_away")
                        && io.papermc.paper.block.bed.BedEnterProblem.OTHER.errorMessage() == null,
                "bed enter problems with Vanilla's messages");
        var address = new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 25575);
        var rcon = VRemoteConsole.of(address, 0);
        check(
                rcon.getAddress().equals(address) && rcon.getName().equals("Rcon"),
                "the RCON sender has its client's address");
        var set = new VDialogs.EntryBuilder()
                .registryValueSet()
                .add(f -> f.empty()
                        .base(io.papermc.paper.registry.data.dialog.DialogBase.builder(
                                        net.kyori.adventure.text.Component.text("a"))
                                .build())
                        .type(io.papermc.paper.registry.data.dialog.type.DialogType.notice()))
                .build();
        check(set.size() == 1, "inline dialog value sets");
        String[][] implemented = {
            {"org.openbukkit.VUnsafe", "loadAdvancements", "deserializeItemHover", "serializeEntity", "nextEntityId"},
            {"org.openbukkit.VChunkSnapshot", "getData", "getRawBiomeTemperature"},
            {"org.openbukkit.registry.VBlockType", "getInstrument"},
            {"org.openbukkit.registry.VItemType", "getCraftingRemainingItem"},
            {"org.openbukkit.VLimitedRegion", "setBlockState"},
            {"org.openbukkit.BootstrapEvents$Writable", "registerWith"},
            {"io.papermc.paper.command.brigadier.argument.OpenBukkitArguments$BlockTest", "testBlock"},
            {"org.openbukkit.registry.VDataEntry$VAttributeType", "getSentiment", "getDefaultValue"},
            {"org.openbukkit.registry.VDataEntry$VPoiType", "is", "hasOccupants"},
            {"org.openbukkit.registry.VDataEntry$VComponentType", "isPersistent"},
            {"org.openbukkit.VWorldRound3$PoiResult", "location", "poiType"},
        };
        for (String[] c : implemented) {
            Class<?> type = Class.forName(c[0], false, SelfTest739.class.getClassLoader());
            for (int i = 1; i < c.length; i++) {
                String name = c[i];
                check(
                        java.util.Arrays.stream(type.getDeclaredMethods())
                                .anyMatch(m -> m.getName().equals(name)
                                        && !java.lang.reflect.Modifier.isAbstract(m.getModifiers())),
                        c[0] + "." + name + " is implemented");
            }
        }
    }
}
