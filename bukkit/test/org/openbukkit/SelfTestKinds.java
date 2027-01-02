// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.util.UUID;
import org.bukkit.World;

/** Self test parts: entity kinds, world parts, NMS detection, legacy bytecode and API gaps. */
final class SelfTestKinds {
    private SelfTestKinds() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    /**
     * Setters of the #587 mixins without a detached round trip: former variants (cats, zombie
     * villagers) are entity types, so Paper refuses a change; a fireball's acceleration and
     * direction are its movement, which the server keeps.
     */
    static final java.util.Set<String> SKIP_GAPS = java.util.Set.of(
            "setCatType",
            "setVillager",
            "setAcceleration",
            "setDirection",
            "setPower",
            // #588: the waypoint runs /waypoint on the server; a horse never carries a chest (Paper throws).
            "setWaypointColor",
            "setWaypointStyle",
            "setCarryingChest",
            // #683: only a player's hurt direction can be set (Paper throws for other entities).
            "setHurtDirection",
            // #736: skeleton kinds and elder guardians are entity types (Paper throws for a change).
            "setSkeletonType",
            "setElder",
            // #739: whether an arrow was shot from a crossbow follows from its weapon (the setter does nothing, as on
            // Paper).
            "setShotFromCrossbow",
            // #739: as on Paper, a bite chance is between 0 and 1 (the test's double is 1.5), and it has no effect any
            // more.
            "setBiteChance");

    /**
     * Entity kinds (#529): every entity type's class implements its mixins without two of them
     * colliding, and each setter of a mixin, given a value, makes its getter answer that value
     * (on entities whose data the layer keeps itself).
     */
    static void entityKinds(VWorld world) throws Exception {
        entityRoundTrips(world);
        entityData(world);
        goneNotNull(world);
        removedShared(world);
        validAfterItsWorld(world);
        deathReads(world);
        noStubs();
        inventories(world);
        facadePerEntity(world);
    }

    /**
     * Every method of every entity type's API is implemented, also what a type inherits from another interface
     * (a pillager's {@code InventoryHolder.getInventory}): none of a generated class's methods is a stub.
     */
    private static void noStubs() {
        java.util.Set<String> stubs = new java.util.TreeSet<>();
        for (org.bukkit.entity.EntityType type : org.bukkit.entity.EntityType.values()) {
            Class<?> api = type.getEntityClass();
            if (api == null || !api.isInterface() || type == org.bukkit.entity.EntityType.PLAYER) {
                continue;
            }
            for (String stub : Impl.stubs(VEntity.class, VEntityKinds.interfaces(type))) {
                stubs.add(type + " " + stub);
            }
        }
        check(stubs.isEmpty(), "no entity type has an unimplemented method: " + stubs);
    }

    /**
     * The mobs with an inventory answer it with Paper's size, type and holder, and keep in their data what plugins put
     * there while they are in no world.
     */
    private static void inventories(VWorld world) {
        java.util.Map<org.bukkit.entity.EntityType, Integer> sizes = java.util.Map.of(
                org.bukkit.entity.EntityType.ALLAY, 1,
                org.bukkit.entity.EntityType.PILLAGER, 5,
                org.bukkit.entity.EntityType.PIGLIN, 8,
                org.bukkit.entity.EntityType.VILLAGER, 8,
                org.bukkit.entity.EntityType.WANDERING_TRADER, 8);
        for (var mob : sizes.entrySet()) {
            UUID id = UUID.randomUUID();
            java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
            VEntityKinds.DETACHED.put(id, data);
            try {
                var e = (org.bukkit.inventory.InventoryHolder) VEntity.create(world, id, mob.getKey());
                var inventory = e.getInventory();
                int last = mob.getValue() - 1;
                boolean holder = e instanceof org.bukkit.entity.AbstractVillager;
                boolean empty = inventory.getItem(last) == null;
                // no item exists without a server: the empty stack is written
                inventory.setItem(last, null);
                check(
                        empty
                                && inventory.getSize() == mob.getValue()
                                && inventory.getType() == org.bukkit.event.inventory.InventoryType.CHEST
                                && inventory.getHolder() == (holder ? e : null)
                                && data.get("Inventory") instanceof java.util.List<?> kept
                                && kept.size() == mob.getValue(),
                        mob.getKey() + " inventory as Paper: " + inventory.getSize() + " " + data);
            } finally {
                VEntityKinds.DETACHED.remove(id);
            }
        }
    }

    /**
     * One facade per entity, as Paper's one entity object: a lookup answers the facade plugins
     * hold (not one made before its spawn); once the server removed the mob, its equipment writes only its kept state (Knokko's
     * CustomItems reads and upgrades a spawned mob's equipment after it despawned).
     */
    private static void facadePerEntity(VWorld world) {
        UUID id = UUID.randomUUID();
        VEntity zombie = (VEntity) VEntity.create(world, id, org.bukkit.entity.EntityType.ZOMBIE);
        boolean same = VEntity.create(world, id, org.bukkit.entity.EntityType.ZOMBIE) == zombie
                && VEntity.create(world, id) == zombie;
        // an entity made before its spawn: lookups (its spawn events) answer the spawned entity
        org.bukkit.entity.Entity draft = VWorldGaps.Unspawned.create(
                world,
                org.bukkit.entity.EntityType.ZOMBIE,
                new org.bukkit.Location(world, 1, 2, 3),
                java.util.Map.of());
        same &= VEntity.create(world, draft.getUniqueId(), org.bukkit.entity.EntityType.ZOMBIE) != draft;
        // what no save holds stays with the entity until it is added, as Paper's keeps its fields
        var mob = (org.bukkit.entity.Zombie) draft;
        same &= mob.getTicksLived() == 0 && mob.getNoDamageTicks() == 0;
        mob.setTicksLived(7);
        mob.setNoDamageTicks(8);
        same &= mob.getTicksLived() == 7 && mob.getNoDamageTicks() == 8;
        VWorldGaps.Unspawned.release(draft);
        // a part of a finalized mob's compound leaves the rest: a villager's profession its biome's type
        java.util.Map<String, Object> spawn = new java.util.HashMap<>();
        var profession = VEntityKinds.compound("{VillagerData:{profession:\"minecraft:farmer\"}}");
        VWorldGaps.Unspawned.State.startCompounds(
                spawn,
                profession,
                () -> VEntityKinds.compound(
                        "{Age:0,VillagerData:{type:\"minecraft:desert\",profession:\"minecraft:none\",level:1}}"));
        VEntityKinds.mergeInto(spawn, profession);
        check(
                spawn.equals(VEntityKinds.compound(
                        "{VillagerData:{type:\"minecraft:desert\",profession:\"minecraft:farmer\",level:1}}")),
                "a villager given only a profession before its spawn keeps its biome's type: " + spawn);
        java.util.Map<String, Object> helmet = new java.util.HashMap<>();
        helmet.put("id", "minecraft:iron_helmet");
        helmet.put("count", 1);
        java.util.Map<String, Object> equipment = new java.util.HashMap<>();
        equipment.put("head", helmet);
        java.util.Map<String, Object> data = new java.util.HashMap<>();
        data.put("equipment", equipment);
        zombie.keepData(new Object[] {data, 0.08, 0.0, 0.6, 1.95, -1.0, 20.0, 0.0, 0.0, null, 0.0});
        // without a server: a write that reached one would throw
        ((org.bukkit.entity.LivingEntity) zombie).getEquipment().setHelmet(null);
        // as Vanilla's canUseSlot, a removed pig's saddle slot is closed, its other slots stay open
        VEntity pig = (VEntity) VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.PIG);
        pig.keepData(new Object[] {
            new java.util.HashMap<String, Object>(), 0.08, 0.0, 0.9, 0.9, -1.0, 10.0, 0.0, 0.0, null, 0.0
        });
        org.bukkit.entity.LivingEntity gone = (org.bukkit.entity.LivingEntity) pig;
        boolean slots = !gone.canUseEquipmentSlot(org.bukkit.inventory.EquipmentSlot.SADDLE)
                && gone.canUseEquipmentSlot(org.bukkit.inventory.EquipmentSlot.HEAD);
        check(
                same
                        && slots
                        && equipment.isEmpty()
                        && VEntity.create(world, id, org.bukkit.entity.EntityType.ZOMBIE) != zombie,
                "a lookup answers the facade plugins hold; a removed mob's equipment keeps its last state");
    }

    /**
     * What a block logger reads of every dying entity (CoreProtect's EntityDeathListener) answers for every entity
     * type, and Bukkit's age lock is Paper's: an {@code AgeableMob}'s own (squids, dolphins, sulfur cubes), always
     * false for piglins and zoglins.
     */
    private static void deathReads(VWorld world) throws Exception {
        // CoreProtect 25.0's reads in EntityDeathListener.logEntityDeath: receiver type, then its methods.
        java.util.Map<Class<?>, java.util.List<String>> reads = new java.util.LinkedHashMap<>();
        reads.put(org.bukkit.entity.LivingEntity.class, java.util.List.of("getCustomName", "isCustomNameVisible"));
        reads.put(org.bukkit.entity.Ageable.class, java.util.List.of("getAge", "getAgeLock", "isAdult", "canBreed"));
        reads.put(org.bukkit.entity.AbstractVillager.class, java.util.List.of("getRecipes"));
        reads.put(
                org.bukkit.entity.Villager.class,
                java.util.List.of("getProfession", "getVillagerType", "getVillagerLevel", "getVillagerExperience"));
        reads.put(org.bukkit.entity.ZombieVillager.class, java.util.List.of("getVillagerProfession", "isBaby"));
        reads.put(org.bukkit.entity.Zombie.class, java.util.List.of("isBaby"));
        reads.put(org.bukkit.entity.Piglin.class, java.util.List.of("isBaby"));
        reads.put(org.bukkit.entity.Zoglin.class, java.util.List.of("isBaby"));
        reads.put(
                org.bukkit.entity.AbstractHorse.class,
                java.util.List.of("getDomestication", "getMaxDomestication", "getJumpStrength"));
        reads.put(org.bukkit.entity.ChestedHorse.class, java.util.List.of("isCarryingChest"));
        reads.put(org.bukkit.entity.Horse.class, java.util.List.of("getColor", "getStyle", "getInventory"));
        reads.put(org.bukkit.inventory.InventoryHolder.class, java.util.List.of("getInventory")); // Prism 4.5
        reads.put(org.bukkit.entity.Llama.class, java.util.List.of("getColor", "getInventory"));
        reads.put(org.bukkit.entity.Tameable.class, java.util.List.of("isTamed", "getOwner"));
        reads.put(org.bukkit.entity.Bee.class, java.util.List.of("getAnger", "hasNectar", "hasStung"));
        reads.put(org.bukkit.entity.Cat.class, java.util.List.of("getCatType", "getCollarColor", "isSitting"));
        reads.put(org.bukkit.entity.Wolf.class, java.util.List.of("getCollarColor", "isSitting"));
        reads.put(org.bukkit.entity.Fox.class, java.util.List.of("getFoxType", "isSitting"));
        reads.put(org.bukkit.entity.Creeper.class, java.util.List.of("isPowered"));
        reads.put(org.bukkit.entity.Enderman.class, java.util.List.of("getCarriedBlock"));
        reads.put(org.bukkit.entity.IronGolem.class, java.util.List.of("isPlayerCreated"));
        reads.put(org.bukkit.entity.MushroomCow.class, java.util.List.of("getVariant"));
        reads.put(org.bukkit.entity.Panda.class, java.util.List.of("getMainGene", "getHiddenGene"));
        reads.put(org.bukkit.entity.Parrot.class, java.util.List.of("getVariant"));
        reads.put(org.bukkit.entity.Phantom.class, java.util.List.of("getSize"));
        reads.put(org.bukkit.entity.Slime.class, java.util.List.of("getSize"));
        reads.put(org.bukkit.entity.Pig.class, java.util.List.of("hasSaddle"));
        reads.put(org.bukkit.entity.Raider.class, java.util.List.of("isPatrolLeader"));
        reads.put(org.bukkit.entity.Sheep.class, java.util.List.of("getColor", "isSheared"));
        reads.put(org.bukkit.entity.Spellcaster.class, java.util.List.of("getSpell"));
        reads.put(
                org.bukkit.entity.TropicalFish.class,
                java.util.List.of("getBodyColor", "getPattern", "getPatternColor"));
        java.util.List<String> stubs = new java.util.ArrayList<>();
        for (org.bukkit.entity.EntityType type : org.bukkit.entity.EntityType.values()) {
            Class<?> api = type.getEntityClass();
            if (api == null || !api.isInterface() || type == org.bukkit.entity.EntityType.PLAYER) {
                continue;
            }
            UUID id = UUID.randomUUID();
            VEntityKinds.DETACHED.put(id, new java.util.LinkedHashMap<>());
            try {
                org.bukkit.entity.Entity e = VEntity.create(world, id, type);
                for (var read : reads.entrySet()) {
                    if (!read.getKey().isInstance(e)) {
                        continue;
                    }
                    for (String name : read.getValue()) {
                        try {
                            read.getKey().getMethod(name).invoke(e);
                        } catch (java.lang.reflect.InvocationTargetException ex) {
                            if (ex.getCause() instanceof UnsupportedOperationException u
                                    && u.getMessage() != null
                                    && u.getMessage().contains("is not implemented yet")) {
                                stubs.add(type + "." + name);
                            }
                        }
                    }
                }
            } finally {
                VEntityKinds.DETACHED.remove(id);
            }
        }
        check(stubs.isEmpty(), "a death logger's entity reads answer for every entity type: " + stubs);
        for (org.bukkit.entity.EntityType type : java.util.List.of(
                org.bukkit.entity.EntityType.SQUID,
                org.bukkit.entity.EntityType.GLOW_SQUID,
                org.bukkit.entity.EntityType.DOLPHIN,
                org.bukkit.entity.EntityType.SULFUR_CUBE,
                org.bukkit.entity.EntityType.PIGLIN,
                org.bukkit.entity.EntityType.PIGLIN_BRUTE,
                org.bukkit.entity.EntityType.ZOGLIN)) {
            UUID id = UUID.randomUUID();
            java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
            data.put("AgeLocked", (byte) 1);
            VEntityKinds.DETACHED.put(id, data);
            try {
                var e = (org.bukkit.entity.Ageable) VEntity.create(world, id, type);
                boolean own = type == org.bukkit.entity.EntityType.SQUID
                        || type == org.bukkit.entity.EntityType.GLOW_SQUID
                        || type == org.bukkit.entity.EntityType.DOLPHIN
                        || type == org.bukkit.entity.EntityType.SULFUR_CUBE;
                boolean locked = e.getAgeLock();
                e.setAgeLock(false);
                check(
                        locked == own
                                && data.get("AgeLocked").equals((byte) (own ? 0 : 1))
                                && (type == org.bukkit.entity.EntityType.SQUID
                                        || type == org.bukkit.entity.EntityType.GLOW_SQUID
                                        || type == org.bukkit.entity.EntityType.DOLPHIN
                                        || !e.canBreed()),
                        type + " age lock and breeding as Paper: " + data);
            } finally {
                VEntityKinds.DETACHED.remove(id);
            }
        }
    }

    /**
     * Gone entities never answer null where Paper promises a value (#1067): every getter of every
     * entity type's API whose return is annotated non-null ({@link Impl#notNull}), called on an
     * entity that is not in a world, answers a value of its type or throws, as the generated
     * guards answer for removed and unloaded entities ({@link VEntity#goneValue}).
     */
    private static void goneNotNull(VWorld world) throws Exception {
        int getters = 0;
        java.util.List<String> nulls = new java.util.ArrayList<>();
        for (org.bukkit.entity.EntityType type : org.bukkit.entity.EntityType.values()) {
            Class<?> api = type.getEntityClass();
            if (api == null || !api.isInterface() || type == org.bukkit.entity.EntityType.PLAYER) {
                continue;
            }
            org.bukkit.entity.Entity e = VWorldGaps.Unspawned.create(
                    world, type, new org.bukkit.Location(world, 1, 2, 3), java.util.Map.of());
            for (java.lang.reflect.Method m : api.getMethods()) {
                String n = m.getName();
                if (m.getParameterCount() != 0
                        || m.getReturnType().isPrimitive()
                        || java.lang.reflect.Modifier.isStatic(m.getModifiers())
                        || !(n.startsWith("get") || n.startsWith("is") || n.startsWith("has"))
                        || !Impl.notNull(m)) {
                    continue;
                }
                Object value;
                try {
                    value = m.invoke(e);
                } catch (java.lang.reflect.InvocationTargetException ex) {
                    continue; // throwing is allowed (a type without an empty value, an unimplemented method)
                }
                if (value == null || !m.getReturnType().isInstance(value)) {
                    nulls.add(type + " " + n + " = " + value);
                }
                getters++;
            }
            VWorldGaps.Unspawned.release(e);
        }
        check(nulls.isEmpty(), "gone entities answer no non-null getter with null: " + nulls);
        check(getters > 1000, "gone entities answer every non-null getter with a value: " + getters + " getters");
        org.bukkit.entity.Entity e = VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.ARMOR_STAND);
        java.lang.reflect.Method location = org.bukkit.entity.Entity.class.getMethod("getLocation");
        check(
                Impl.notNull(location)
                        && VEntity.goneValue(e, org.bukkit.Location.class, new IllegalStateException("gone"))
                                instanceof org.bukkit.Location at
                        && at.getWorld() == world,
                "a gone armor stand never read answers a location in its world");
    }

    /** A facade of an entity another facade removed (the event's, while a handler removed it with its own) answers from that removal's kept state, as Paper's one object per entity does. */
    private static void removedShared(VWorld world) {
        UUID id = UUID.randomUUID();
        VEntity remover = (VEntity) VEntity.create(world, id, org.bukkit.entity.EntityType.ARMOR_STAND);
        VEntity held = (VEntity) VEntity.create(world, id, org.bukkit.entity.EntityType.ARMOR_STAND);
        VEntity other = (VEntity) VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.ARMOR_STAND);
        java.util.Map<String, Object> data = new java.util.HashMap<>();
        data.put("Tags", new java.util.ArrayList<>(java.util.List.of("kept")));
        remover.keepData(new Object[] {data, 0.08, 0.0, 0.5, 1.975, -1.0, 20.0, 0.0, 0.0, null, 7.0});
        VEntity.gone(held, new IllegalStateException("not loaded or not found"));
        check(
                held.getScoreboardTags().equals(java.util.Set.of("kept")) && held.getTicksLived() == 7,
                "a facade that finds its entity gone reads the kept data: " + held.getScoreboardTags());
        boolean otherThrows = false;
        try {
            VEntity.gone(other, new IllegalStateException("not loaded or not found"));
        } catch (IllegalStateException e) {
            otherThrows = true;
        }
        held.keep(org.openbukkit.abi.SoulEntities.PROP_HEIGHT, 1.0);
        check(
                !held.isValid()
                        && held.kept(org.openbukkit.abi.SoulEntities.PROP_WIDTH, 0) == 0.5
                        && remover.kept(org.openbukkit.abi.SoulEntities.PROP_HEIGHT, 0) == 1.0
                        && otherThrows,
                "a removed entity's other facade answers from the removal's kept state, another entity's does not");
    }

    /** An entity whose world was unloaded is valid until a plugin removes it, as on Paper. */
    private static void validAfterItsWorld(VWorld world) {
        VEntity stand = (VEntity) VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.ARMOR_STAND);
        world.leaving = java.util.List.of(() -> {
            stand.keep(org.openbukkit.abi.SoulEntities.PROP_HEALTH, 20);
            stand.keep(VEntityBase.KEPT_WORLD_LEFT, 1);
            stand.keepData(
                    new Object[] {new java.util.HashMap<>(), 0.08, 0.0, 0.5, 1.975, -1.0, 20.0, 0.0, 0.0, null, 7.0},
                    true);
        });
        UnloadedEntities.left(world);
        check(world.leaving == null && stand.isValid() && !stand.isDead(), "valid after its world was unloaded");
        stand.remove();
        check(!stand.isValid() && stand.isDead(), "not valid once a plugin removed it");
    }

    /** Every mixin setter of every entity type, given a value, makes its getter answer that value. */
    private static void entityRoundTrips(VWorld world) throws Exception {
        check(VEntityKinds.conflicts().isEmpty(), "entity mixins do not collide: " + VEntityKinds.conflicts());
        UUID curing = UUID.randomUUID();
        VEntityKinds.DETACHED.put(curing, new java.util.LinkedHashMap<>(java.util.Map.of("ConversionTime", 5)));
        try {
            check(
                    ((org.bukkit.entity.ZombieVillager)
                                    VEntity.create(world, curing, org.bukkit.entity.EntityType.ZOMBIE_VILLAGER))
                            .isConverting(),
                    "of two mixins the one that extends the other answers");
        } finally {
            VEntityKinds.DETACHED.remove(curing);
        }
        // setYield: a large fireball keeps whole powers; setLastDamage: the server keeps it (checked below and in
        // game).
        // The entities 1.3/1.4 properties (gliding, tame, anger, ...): only the server keeps them.
        // setKnockbackStrength, setPlayerSpawned (endermites, #736): as on Paper, they do nothing.
        java.util.Set<String> skip = java.util.Set.of(
                "setJumpStrength",
                "setAnger",
                "setYield",
                "setLastDamage",
                "setBodyYaw",
                "setSaddle",
                "setGliding",
                "setSwimming",
                "setTamed",
                "setPlayingDead",
                "setSpell",
                "setCurrentSpell",
                "setShivering",
                "setCharging",
                "setAngry",
                // A boat's wood is its entity type: Paper throws for a change.
                "setWoodType",
                "setBoatType",
                "setKnockbackStrength",
                "setPlayerSpawned",
                // The server's own state of hooks, eyes of ender and leads (entities 1.6): no detached data.
                "setDropItem",
                "setDespawnTimer",
                "setTargetLocation",
                "setHookedEntity",
                "setWaitTime",
                "setTimeUntilBite",
                "setLeashHolder");
        int pairs = 0;
        int types = 0;
        for (org.bukkit.entity.EntityType type : org.bukkit.entity.EntityType.values()) {
            Class<?> api = type.getEntityClass();
            if (api == null || !api.isInterface() || type == org.bukkit.entity.EntityType.PLAYER) {
                continue;
            }
            UUID id = UUID.randomUUID();
            VEntityKinds.DETACHED.put(id, new java.util.LinkedHashMap<>());
            org.bukkit.entity.Entity e = VEntity.create(world, id, type);
            check(api.isInstance(e), type + " is a " + api.getSimpleName());
            types++;
            // The mixins' own methods (the class's other members name Mojang's types without NMS mode).
            java.util.Map<String, java.lang.reflect.Method> defaults = new java.util.LinkedHashMap<>();
            java.util.ArrayDeque<Class<?>> todo =
                    new java.util.ArrayDeque<>(java.util.List.of(VEntityKinds.interfaces(type)));
            while (!todo.isEmpty()) {
                Class<?> i = todo.pop();
                todo.addAll(java.util.List.of(i.getInterfaces()));
                if (i.getName().startsWith("org.openbukkit.VEntity")) {
                    for (java.lang.reflect.Method m : i.getDeclaredMethods()) {
                        if (m.isDefault()) {
                            defaults.putIfAbsent(m.getName() + java.util.Arrays.toString(m.getParameterTypes()), m);
                        }
                    }
                }
            }
            for (java.lang.reflect.Method set : defaults.values()) {
                // Zombies, piglins, zoglins: Bukkit's age lock does nothing for them, as on Paper.
                if (!set.getName().startsWith("set")
                        || set.getParameterCount() != 1
                        || skip.contains(set.getName())
                        || SKIP_GAPS.contains(set.getName())
                        // #736: horse kinds are entity types (Paper throws for a change).
                        || set.getParameterTypes()[0] == org.bukkit.entity.Horse.Variant.class
                        || (e instanceof org.bukkit.entity.Zombie
                                        || e instanceof org.bukkit.entity.PiglinAbstract
                                        || e instanceof org.bukkit.entity.Zoglin)
                                && set.getName().equals("setAgeLock")) {
                    continue;
                }
                java.lang.reflect.Method get = getter(defaults, set);
                if (get == null) {
                    continue;
                }
                for (Object value : values(set.getParameterTypes()[0], world)) {
                    try {
                        set.invoke(e, value);
                    } catch (java.lang.reflect.InvocationTargetException ex) {
                        if (ex.getCause() instanceof UnsupportedOperationException u
                                && u.getMessage() != null
                                && (u.getMessage().startsWith("Open Bukkit Layer:")
                                        || u.getMessage().equals("Not supported by this entity.")
                                        // #739: boat tunings and hopper minecart cooldowns, which Paper no longer
                                        // supports either
                                        || u.getMessage().equals("Not supported anymore")
                                        || u.getMessage().equals("Hopper minecarts don't have cooldowns anymore"))) {
                            continue;
                        }
                        throw new AssertionError(type + " " + set.getName() + "(" + value + ")", ex.getCause());
                    }
                    Object back = get.invoke(e);
                    if (!same(value, back)) {
                        throw new AssertionError(
                                type + " " + set.getName() + "(" + value + ") then " + get.getName() + " = " + back);
                    }
                    pairs++;
                }
            }
            VEntityKinds.DETACHED.remove(id);
        }
        check(
                types > 100 && pairs > 600,
                "entity kinds: " + pairs + " setter and getter round trips on " + types + " types");
    }

    /** The entity data as Vanilla saves it, and values that are not their own getter's (part of {@link #entityKinds}). */
    private static void entityData(VWorld world) {
        // What the round trips cannot show: the data as Vanilla saves it, and values that are not their own getter's.
        UUID id = UUID.randomUUID();
        java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
        VEntityKinds.DETACHED.put(id, data);
        var stand = (org.bukkit.entity.ArmorStand) VEntity.create(world, id, org.bukkit.entity.EntityType.ARMOR_STAND);
        check(
                stand.getLeftArmRotations().equals(io.papermc.paper.math.Rotations.ofDegrees(-10, 0, -10)),
                "armor stand default pose");
        for (Runnable body : new Runnable[] {
            () -> stand.getItem(org.bukkit.inventory.EquipmentSlot.BODY),
            () -> stand.setItem(org.bukkit.inventory.EquipmentSlot.BODY, null)
        }) {
            String refused = "";
            try {
                body.run();
            } catch (IllegalArgumentException e) {
                refused = e.getMessage();
            }
            check(refused.matches("Cannot [gs]et body item"), "an armor stand has no body item: " + refused);
        }
        stand.setHeadRotations(io.papermc.paper.math.Rotations.ofDegrees(45, 0, 0));
        stand.setDisabledSlots(org.bukkit.inventory.EquipmentSlot.HEAD);
        stand.addEquipmentLock(org.bukkit.inventory.EquipmentSlot.FEET, org.bukkit.entity.ArmorStand.LockType.ADDING);
        check(
                Snbt.write(data).equals("{Pose:{Head:[45.0f,0.0f,0.0f]},DisabledSlots:1183760}")
                        && stand.isSlotDisabled(org.bukkit.inventory.EquipmentSlot.HEAD)
                        && !stand.isSlotDisabled(org.bukkit.inventory.EquipmentSlot.FEET)
                        && stand.hasEquipmentLock(
                                org.bukkit.inventory.EquipmentSlot.FEET, org.bukkit.entity.ArmorStand.LockType.ADDING)
                        // a stand without arms has its hands disabled too, as Vanilla's isDisabled
                        && stand.getDisabledSlots()
                                .equals(java.util.EnumSet.of(
                                        org.bukkit.inventory.EquipmentSlot.HEAD,
                                        org.bukkit.inventory.EquipmentSlot.HAND,
                                        org.bukkit.inventory.EquipmentSlot.OFF_HAND)),
                "armor stand pose and disabled slots as Vanilla saves them: " + Snbt.write(data));
        data.clear();
        var fish =
                (org.bukkit.entity.TropicalFish) VEntity.create(world, id, org.bukkit.entity.EntityType.TROPICAL_FISH);
        fish.setPattern(org.bukkit.entity.TropicalFish.Pattern.BETTY);
        fish.setBodyColor(org.bukkit.DyeColor.LIME);
        fish.setPatternColor(org.bukkit.DyeColor.BLACK);
        check(
                ((Number) data.get("Variant")).intValue() == (1 | 4 << 8 | 5 << 16 | 15 << 24),
                "tropical fish variant packing");
        data.clear();
        var horse = (org.bukkit.entity.Horse) VEntity.create(world, id, org.bukkit.entity.EntityType.HORSE);
        horse.setColor(org.bukkit.entity.Horse.Color.BROWN);
        horse.setStyle(org.bukkit.entity.Horse.Style.BLACK_DOTS);
        check(
                ((Number) data.get("Variant")).intValue() == (3 | 4 << 8)
                        && horse.getColor() == org.bukkit.entity.Horse.Color.BROWN,
                "horse color and style share one variant");
        data.clear();
        var villager = (org.bukkit.entity.Villager) VEntity.create(world, id, org.bukkit.entity.EntityType.VILLAGER);
        UUID friend = UUID.randomUUID();
        var rep = new com.destroystokyo.paper.entity.villager.Reputation();
        rep.setReputation(com.destroystokyo.paper.entity.villager.ReputationType.MAJOR_POSITIVE, 20);
        villager.setReputation(friend, rep);
        check(
                villager.getReputation(friend)
                                        .getReputation(
                                                com.destroystokyo.paper.entity.villager.ReputationType.MAJOR_POSITIVE)
                                == 20
                        && villager.getReputations().size() == 1
                        && data.get("Gossips") instanceof java.util.List<?> g
                        && g.size() == 1,
                "villager reputation as gossips");
        villager.clearReputations();
        check(villager.getReputations().isEmpty(), "villager reputations cleared");
        entityKindsMore(world, data);
        data.clear();
        var display =
                (org.bukkit.entity.ItemDisplay) VEntity.create(world, id, org.bukkit.entity.EntityType.ITEM_DISPLAY);
        display.setTransformationMatrix(
                new org.joml.Matrix4f().translation(1, 2, 3).scale(2));
        var t = display.getTransformation();
        check(
                t.getTranslation().equals(new org.joml.Vector3f(1, 2, 3))
                        && t.getScale().equals(new org.joml.Vector3f(2, 2, 2)),
                "display transformation from a matrix");
        data.clear();
        var bullet = (org.bukkit.entity.ShulkerBullet)
                VEntity.create(world, id, org.bukkit.entity.EntityType.SHULKER_BULLET);
        bullet.setCurrentMovementDirection(org.bukkit.block.BlockFace.WEST);
        check(((Number) data.get("Dir")).intValue() == 4, "shulker bullet direction as Vanilla's id");
        data.put("Owner", VEntityKinds.uuidNbt(friend));
        bullet.setShooter(null);
        check(!data.containsKey("Owner") && bullet.getShooter() == null, "a null shooter clears the saved owner");
        VEntityKinds.DETACHED.remove(id);
    }

    /** More entity kinds (#550): explosion powers as Vanilla saves them (whole ones on a large fireball). */
    static void entityKindsMore(VWorld world, java.util.Map<String, Object> data) {
        UUID id = UUID.randomUUID();
        VEntityKinds.DETACHED.put(id, data);
        data.clear();
        var tnt = (org.bukkit.entity.TNTPrimed) VEntity.create(world, id, org.bukkit.entity.EntityType.TNT);
        check(tnt.getYield() == 4.0f, "TNT's default yield is Vanilla's explosion power");
        tnt.setYield(2.5f);
        check(
                tnt.getYield() == 2.5f && Float.valueOf(2.5f).equals(data.get("explosion_power")),
                "TNT yield as explosion_power");
        data.clear();
        var fireball =
                (org.bukkit.entity.LargeFireball) VEntity.create(world, id, org.bukkit.entity.EntityType.FIREBALL);
        check(fireball.getYield() == 1, "a large fireball's default yield");
        fireball.setYield(3.7f);
        check(
                fireball.getYield() == 3 && Byte.valueOf((byte) 3).equals(data.get("ExplosionPower")),
                "fireball yield as ExplosionPower");
        VEntityKinds.DETACHED.remove(id);
    }

    /** Boss bars without a key, binary NBT of chunk reads, slime chunks (#529). */
    static void worldParts() {
        var bar = (VBossBars.PluginBar) Layer.server.createBossBar(
                "§cBoss",
                org.bukkit.boss.BarColor.RED,
                org.bukkit.boss.BarStyle.SEGMENTED_10,
                org.bukkit.boss.BarFlag.DARKEN_SKY);
        bar.setProgress(0.5);
        bar.addFlag(org.bukkit.boss.BarFlag.CREATE_FOG);
        bar.removeFlag(org.bukkit.boss.BarFlag.DARKEN_SKY);
        try {
            bar.setProgress(2);
            check(false, "boss bar progress above 1 is refused");
        } catch (IllegalArgumentException e) {
            check(bar.getProgress() == 0.5, "boss bar progress above 1 is refused");
        }
        UUID id = new UUID(1, 2);
        byte[] add = VBossBars.fields(id, VBossBars.ADD, bar.look()).out.toByteArray();
        // UUID, operation ADD, name (NBT), progress 0.5f, color RED (2), overlay NOTCHED_10 (2), flags fog (4).
        check(
                add.length > 16 + 1 + 4 + 3
                        && add[15] == 2
                        && add[16] == VBossBars.ADD
                        && java.util.Arrays.equals(
                                java.util.Arrays.copyOfRange(add, add.length - 7, add.length),
                                new byte[] {0x3f, 0, 0, 0, 2, 2, 4}),
                "boss bar add packet fields");
        byte[] style = VBossBars.fields(id, VBossBars.STYLE, bar.look()).out.toByteArray();
        check(
                style.length == 19 && style[16] == VBossBars.STYLE && style[17] == 2 && style[18] == 2,
                "boss bar style packet fields");
        check(
                bar.isVisible()
                        && bar.getPlayers().isEmpty()
                        && bar.hasFlag(org.bukkit.boss.BarFlag.CREATE_FOG)
                        && bar.getTitle().equals("§cBoss"),
                "boss bar without a key keeps its state");
        // A compound {block_entities:[{x:1,y:-2,z:3,id:"minecraft:chest"}]} as a region file frames it.
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        try (java.io.DataOutputStream out = new java.io.DataOutputStream(bytes)) {
            out.writeByte(10);
            out.writeUTF("");
            out.writeByte(9);
            out.writeUTF("block_entities");
            out.writeByte(10);
            out.writeInt(1);
            for (String k : new String[] {"x", "y", "z"}) {
                out.writeByte(3);
                out.writeUTF(k);
                out.writeInt(k.equals("x") ? 1 : k.equals("y") ? -2 : 3);
            }
            out.writeByte(8);
            out.writeUTF("id");
            out.writeUTF("minecraft:chest");
            out.writeByte(0);
            out.writeByte(0);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        check(
                Snbt.write(BinaryNbt.read(bytes.toByteArray()))
                        .equals("{block_entities:[{x:1,y:-2,z:3,id:\"minecraft:chest\"}]}"),
                "binary NBT of a chunk's block entities");
        Impl.of(VBridge.class); // the service class, generated before its first use as Layer.load does
        var parts = com.destroystokyo.paper.SkinParts.allParts();
        parts.setCapeEnabled(false);
        parts.setHatsEnabled(false);
        var frozen = parts.immutableCopy();
        parts.setCapeEnabled(true);
        check(
                frozen.getRaw() == 0x3e
                        && !frozen.hasCapeEnabled()
                        && frozen.hasJacketEnabled()
                        && parts.getRaw() == 0x3f
                        && VSkinParts.hidden(frozen.getRaw()).equals(java.util.List.of("cape", "hat"))
                        && VSkinParts.fromHidden(java.util.List.of("cape", "hat")) == 0x3e,
                "skin parts and hidden layers");
        int slimes = 0;
        for (int x = -50; x < 50; x++) {
            for (int z = -50; z < 50; z++) {
                slimes += VChunk.slime(12345L, x, z) ? 1 : 0;
            }
        }
        check(slimes > 900 && slimes < 1100, "about one chunk in ten is a slime chunk: " + slimes);
    }

    /** The getter of a setter in the mixins: get, is or has with the setter's type. */
    static java.lang.reflect.Method getter(
            java.util.Map<String, java.lang.reflect.Method> defaults, java.lang.reflect.Method set) {
        String name = set.getName().substring(3);
        for (String prefix : new String[] {"get", "is", "has"}) {
            java.lang.reflect.Method m = defaults.get(prefix + name + "[]");
            if (m != null && m.getReturnType() == set.getParameterTypes()[0]) {
                return m;
            }
        }
        return null;
    }

    /** Values to set of a type (none for types the test cannot make without the server). */
    static java.util.List<Object> values(Class<?> type, VWorld world) {
        if (type == boolean.class) {
            return java.util.List.of(true, false);
        }
        if (type == int.class) {
            return java.util.List.of(1);
        }
        if (type == long.class) {
            return java.util.List.of(7L);
        }
        if (type == float.class) {
            return java.util.List.of(0.5f);
        }
        if (type == double.class) {
            return java.util.List.of(1.5);
        }
        if (type == byte.class) {
            return java.util.List.of((byte) 5);
        }
        if (type == String.class) {
            return java.util.List.of("say hi");
        }
        if (type == UUID.class) {
            return java.util.List.of(UUID.randomUUID());
        }
        if (type == org.bukkit.Location.class) {
            return java.util.List.of(new org.bukkit.Location(world, 1, 2, 3));
        }
        if (type == org.bukkit.Color.class) {
            return java.util.List.of(org.bukkit.Color.fromARGB(0x7f102030));
        }
        if (type == org.bukkit.util.Vector.class) {
            return java.util.List.of(new org.bukkit.util.Vector(1, 2, 3));
        }
        if (type == org.bukkit.util.EulerAngle.class) {
            return java.util.List.of(new org.bukkit.util.EulerAngle(0.5, 0.25, -1));
        }
        if (type == io.papermc.paper.math.Rotations.class) {
            return java.util.List.of(io.papermc.paper.math.Rotations.ofDegrees(10, 20, 30));
        }
        if (type == org.bukkit.entity.Display.Brightness.class) {
            return java.util.List.of(new org.bukkit.entity.Display.Brightness(3, 4));
        }
        if (type == org.bukkit.util.Transformation.class) {
            return java.util.List.of(new org.bukkit.util.Transformation(
                    new org.joml.Vector3f(1, 2, 3),
                    new org.joml.Quaternionf(0, 0, 0.6f, 0.8f),
                    new org.joml.Vector3f(2, 2, 2),
                    new org.joml.Quaternionf()));
        }
        if (type == net.kyori.adventure.text.Component.class) {
            return java.util.List.of(net.kyori.adventure.text.Component.text("hi"));
        }
        if (type.isEnum() && type.getEnumConstants().length > 1) {
            return java.util.List.of(type.getEnumConstants()[1]);
        }
        return java.util.List.of();
    }

    static boolean same(Object a, Object b) {
        if (a instanceof org.bukkit.util.EulerAngle x && b instanceof org.bukkit.util.EulerAngle y) {
            return Math.abs(x.getX() - y.getX()) < 1e-5
                    && Math.abs(x.getY() - y.getY()) < 1e-5
                    && Math.abs(x.getZ() - y.getZ()) < 1e-5;
        }
        if (a instanceof org.bukkit.Location x && b instanceof org.bukkit.Location y) {
            return x.getWorld() == y.getWorld() && x.getX() == y.getX() && x.getY() == y.getY() && x.getZ() == y.getZ();
        }
        return java.util.Objects.equals(a, b);
    }

    /** World chunk queries and the server's ban lists and settings (#550), without a server. */
    static void worldServerAccess(World world) {
        check(
                world.getIntersectingChunks(new org.bukkit.util.BoundingBox(0, 0, -1, 16, 10, 31))
                                .size()
                        == 2 * 3,
                "World.getIntersectingChunks: the chunks a box touches");
        // Chunk pregenerators (Chunky) ask these; a generated stub throws, and Chunky counts a chunk
        // whose check fails as done, so a fresh world "finished" without generating anything (#564).
        for (var m : new Object[][] {
            {"getChunkGenerationStateAsync", int.class, int.class},
            {"getChunkGenerationState", int.class, int.class},
            {"isChunkGenerated", int.class, int.class},
            {"getChunkAtAsync", int.class, int.class, boolean.class, boolean.class, java.util.function.Consumer.class},
            {"isChunkLoaded", int.class, int.class},
            {"getChunkAt", int.class, int.class}
        }) {
            Class<?>[] params = java.util.Arrays.copyOfRange(m, 1, m.length, Class[].class);
            try {
                check(
                        world.getClass().getMethod((String) m[0], params).getDeclaringClass() != world.getClass(),
                        "World." + m[0] + " is implemented (chunk pregenerators)");
            } catch (NoSuchMethodException e) {
                check(false, "World." + m[0] + " exists");
            }
        }
        check(
                Layer.server.getBanList(org.bukkit.BanList.Type.IP) instanceof org.bukkit.ban.IpBanList
                        && Layer.server.getBanList(org.bukkit.BanList.Type.PROFILE)
                                instanceof org.bukkit.ban.ProfileBanList
                        && Layer.server.getBanList(io.papermc.paper.ban.BanListType.PROFILE)
                                == Layer.server.getBanList(org.bukkit.BanList.Type.NAME),
                "Server.getBanList: profile and IP lists");
        check(
                VBanList.IPS.parse("example.invalid") == null
                        && VBanList.IPS.parse("10.1.2.3") != null
                        && VBanList.IPS.parse("::1") != null,
                "IP ban list takes address literals only (no name lookup)");
        java.util.Date expires = new java.util.Date(4_000_000_000_000L);
        var listed = VBanEntry.listed(
                VBanList.IPS.parse("10.1.2.3"),
                org.openbukkit.abi.SoulServer.ACCESS_LIST_IP_BAN,
                new UUID(0, 0),
                "10.1.2.3",
                "spam",
                "Console",
                null,
                expires);
        check(
                expires.equals(listed.getExpiration())
                        && listed.getTarget().equals("10.1.2.3")
                        && "spam".equals(listed.getReason()),
                "listed ban entry keeps the list file's expiry, target and reason");
        check(
                Layer.server.getServerResourcePack() == null
                        || !Layer.server.getResourcePack().isEmpty(),
                "Server.getServerResourcePack: none without resource-pack");
    }

    /** NMS mode starts for plugins that reach Minecraft's internals in ways the class scan does not see (#521). */
    static void nmsDetection() throws Exception {
        check(
                Ctx.wrongPhase(new RuntimeException(new Ctx.WrongPhase("ServerTickManager failed with status 7")))
                        && !Ctx.wrongPhase(new IllegalStateException("x")),
                "a call the server cannot make while plugins load is told apart (Tweaks loads again)");
        File kept = File.createTempFile("selftest", ".jar");
        kept.deleteOnExit();
        File deleted = new File(kept.getParentFile(), "selftest-deleted-" + UUID.randomUUID() + ".jar");
        java.net.URL own = new File(kept.getParentFile(), "plugin.jar").toURI().toURL();
        check(
                Layer.addedJars(
                                new java.net.URL[] {
                                    own, kept.toURI().toURL(), deleted.toURI().toURL()
                                },
                                java.util.Set.of(own))
                        .equals(java.util.List.of(kept)),
                "a library jar a plugin added to its class loader and deleted (AxAPI) is not scanned");
        java.util.function.Function<java.util.Map<String, String>, String> scan = entries -> {
            try {
                File jar = File.createTempFile("selftest", ".jar");
                jar.deleteOnExit();
                try (var out = new java.util.jar.JarOutputStream(new java.io.FileOutputStream(jar))) {
                    for (var e : entries.entrySet()) {
                        out.putNextEntry(new java.util.jar.JarEntry(e.getKey()));
                        out.write(e.getValue().getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
                    }
                }
                return NmsMode.usesInternals(jar);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        };
        check(
                scan.apply(java.util.Map.of("a/A.class", "net.minecraft.server.\0org.bukkit.Bukkit")) == null,
                "a version check alone does not start NMS mode");
        check(
                scan.apply(java.util.Map.of(
                                "a/Reflex.class", "net.minecraft.world.item\0net.minecraft.nbt\0net.minecraft.core"))
                        != null,
                "Minecraft packages joined with class names start NMS mode (nightcore)");
        check(
                scan.apply(java.util.Map.of("x/depends/cloud/bukkit/internal/MinecraftArgumentTypes.class", ""))
                        != null,
                "cloud's argument types start NMS mode (AdvancedServerList)");
        check(
                scan.apply(java.util.Map.of("me/x/libs/particle/utils/PlayerConnectionCache.class", "")) != null,
                "ParticleLib starts NMS mode (BetterRTP)");
        check(
                scan.apply(java.util.Map.of(
                                "plugin.yml", "name: F\nlibraries:\n  - dev.jorel:commandapi-paper-shade:12.1.0\n"))
                        != null,
                "the CommandAPI library starts NMS mode (Freecam)");
        check(
                scan.apply(java.util.Map.of(
                                "a/Loader.class",
                                "io/papermc/paper/plugin/loader/PluginLoader\0org.incendo:cloud-paper:2.0.1"))
                        != null,
                "a Paper plugin loader that adds cloud starts NMS mode (Networks)");
        check(
                scan.apply(java.util.Map.of("x/lib/takenaka/accessor/platform/MapperPlatforms.class", "")) != null,
                "takenaka's accessors start NMS mode (ScreamingBedWars)");
        packetEventsMessages();
        java.util.logging.Logger plugin = Layer.pluginLogger("SelfTestPluginLog");
        check(
                plugin.getHandlers().length == 0 && plugin.getUseParentHandlers(),
                "a plugin's logger logs through its parents, which it can turn off (BetterRTP)");
        legacyBytecode();
    }

    /** A plugin whose PacketEvents cannot start is named with the reason and what to do (AntiPopup 13.3). */
    private static void packetEventsMessages() throws Exception {
        String release = "V_" + VServer.MINECRAFT.replace('.', '_');
        String[] tables = {"V_1_8_8\0V_1_21_11\0V_1_9", "V_1_21_11\0" + release};
        String[] newest = new String[tables.length];
        for (int i = 0; i < tables.length; i++) {
            File jar = File.createTempFile("selftest", ".jar");
            jar.deleteOnExit();
            try (var out = new java.util.jar.JarOutputStream(new java.io.FileOutputStream(jar))) {
                out.putNextEntry(new java.util.jar.JarEntry("x/libs/api/manager/server/ServerVersion.class"));
                out.write(tables[i].getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
            }
            try (var file = new java.util.jar.JarFile(jar)) {
                newest[i] = NmsMode.newestIfTooOld(file);
            }
        }
        check(
                "1.21.11".equals(newest[0])
                        && newest[1] == null
                        && NmsMode.packetEventsProblem("A.jar", newest[0], false)
                                .contains("only up to 1.21.11.")
                        && NmsMode.packetEventsProblem("A.jar", null, true).contains("nms = \"auto\"")
                        && NmsMode.packetEventsProblem("A.jar", null, false) == null,
                "a PacketEvents too old for the server or without NMS mode is explained");
    }

    /** Classes built against an older API: moved types get their new names, CraftBukkit's descriptors resolve (#521). */
    static void legacyBytecode() throws Exception {
        var mount = java.lang.constant.ClassDesc.of("org.spigotmc.event.entity.EntityMountEvent");
        byte[] old = java.lang.classfile.ClassFile.of()
                .build(
                        java.lang.constant.ClassDesc.of("a.Listener"),
                        c -> c.withMethodBody(
                                "on",
                                java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_void, mount),
                                java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_STATIC,
                                b -> b.return_()));
        var renamed = java.lang.classfile.ClassFile.of().parse(LegacyApi.rename(old, false, true));
        check(
                renamed.methods()
                        .getFirst()
                        .methodType()
                        .stringValue()
                        .equals("(Lorg/bukkit/event/entity/EntityMountEvent;)V"),
                "Spigot's old mount event becomes Bukkit's (Sit, Dominion)");
        check(
                org.bukkit.craftbukkit.entity.CraftEntity.class
                                .getDeclaredMethod("getPersistentDataContainer")
                                .getReturnType()
                        == org.bukkit.craftbukkit.persistence.CraftPersistentDataContainer.class,
                "CraftEntity's container descriptor (BetterModel)");
        check(VServerExtra.class.getMethod("syncCommands") != null, "CraftServer.syncCommands (PlugManX)");
        check(
                LegacyNames.renamedId("minecraft:grass", "org/bukkit/Material").equals("minecraft:short_grass")
                        && LegacyNames.renamedId("minecraft:stone", "org/bukkit/Material")
                                .equals("minecraft:stone"),
                "WorldEdit's DataFixer renames old block ids (FAWE's minecraft:grass)");
        check(
                LegacyNames.renamedId("minecraft:cobblestone_wall[east=false,up=true,west=true]", "org/bukkit/Material")
                        .equals("minecraft:cobblestone_wall[east=none,up=true,west=low]"),
                "WorldEdit's DataFixer converts old wall sides (FAWE)");
        boolean[] none = new boolean[1];
        PaperBootstrap.withoutServer(() -> none[0] = org.bukkit.Bukkit.getServer() == null);
        check(
                none[0] && org.bukkit.Bukkit.getServer() != null,
                "bootstrappers run before the server exists (CommandAPI)");
        check(
                org.bukkit.craftbukkit.entity.CraftLivingEntity.class.isAssignableFrom(
                        Class.forName("org.bukkit.craftbukkit.entity.CraftCreature")),
                "CraftCreature loads without Mojang's classes (LagFixer)");
        check(
                CraftEntities.unwritten().isEmpty(),
                "CraftBukkit entity hierarchy: every parent is written out " + CraftEntities.unwritten());
        // Plugins call API methods on CraftBukkit's classes (CraftPlayer.canSee, CraftLivingEntity.damage):
        // the JVM resolves them only through the classes' own interfaces.
        check(
                org.bukkit.entity.Player.class.isAssignableFrom(org.bukkit.craftbukkit.entity.CraftPlayer.class)
                        && org.bukkit.entity.LivingEntity.class.isAssignableFrom(
                                org.bukkit.craftbukkit.entity.CraftLivingEntity.class)
                        && org.bukkit.entity.Mob.class.isAssignableFrom(
                                Class.forName("org.bukkit.craftbukkit.entity.CraftMob")),
                "CraftPlayer, CraftLivingEntity and CraftMob implement their API interfaces");
        // Read from the class files: their signatures name Mojang's classes, which only NMS mode has.
        check(
                declared("org.bukkit.craftbukkit.block.CraftBiome")
                        .containsAll(java.util.List.of(
                                "bukkitToMinecraft(Lorg/bukkit/block/Biome;)Lnet/minecraft/world/level/biome/Biome;",
                                "bukkitToMinecraftHolder(Lorg/bukkit/block/Biome;)Lnet/minecraft/core/Holder;",
                                "minecraftToBukkit(Lnet/minecraft/world/level/biome/Biome;)Lorg/bukkit/block/Biome;",
                                "minecraftHolderToBukkit(Lnet/minecraft/core/Holder;)Lorg/bukkit/block/Biome;")),
                "CraftBiome's conversions (FartherViewDistance, BetterView)");
        check(
                declared("org.bukkit.craftbukkit.block.data.CraftBlockData")
                        .contains(
                                "createData(Lnet/minecraft/world/level/block/state/BlockState;)Lorg/bukkit/craftbukkit/block/data/CraftBlockData;"),
                "CraftBlockData.createData(BlockState) (FartherViewDistance)");
    }

    /** The public static methods a layer class declares, as name plus descriptor. */
    static java.util.Set<String> declared(String name) throws Exception {
        try (var in = SelfTest.class.getClassLoader().getResourceAsStream(name.replace('.', '/') + ".class")) {
            return java.lang.classfile.ClassFile.of().parse(in.readAllBytes()).methods().stream()
                    .filter(m -> m.flags().has(java.lang.reflect.AccessFlag.PUBLIC)
                            && m.flags().has(java.lang.reflect.AccessFlag.STATIC))
                    .map(m -> m.methodName().stringValue() + m.methodType().stringValue())
                    .collect(java.util.stream.Collectors.toSet());
        }
    }

    /** The API gaps the plugin test found (#521) that need no server. */
    static void apiGaps(World world) throws Exception {
        // Brigadier argument types: selectors and positions are read with Vanilla's rules. The
        // service class is generated before its first use, as Layer.load does.
        Impl.of(io.papermc.paper.command.brigadier.argument.OpenBukkitArguments.class);
        var args = io.papermc.paper.command.brigadier.argument.ArgumentTypes.class;
        check(
                io.papermc.paper.command.brigadier.argument.ArgumentTypes.players()
                                .parse(new com.mojang.brigadier.StringReader("@a[limit=2,distance=..5]"))
                        != null,
                "players selector with options");
        check(
                throwsSyntax(() -> io.papermc.paper.command.brigadier.argument.ArgumentTypes.player()
                        .parse(new com.mojang.brigadier.StringReader("@a"))),
                "player argument refuses @a");
        check(
                throwsSyntax(() -> io.papermc.paper.command.brigadier.argument.ArgumentTypes.players()
                        .parse(new com.mojang.brigadier.StringReader("@e"))),
                "players argument refuses @e");
        check(
                throwsSyntax(() -> io.papermc.paper.command.brigadier.argument.ArgumentTypes.blockPosition()
                        .parse(new com.mojang.brigadier.StringReader("~ ~1 ^"))),
                "block position refuses mixed ~ and ^");
        check(
                io.papermc.paper.command.brigadier.argument.ArgumentTypes.integerRange()
                                .parse(new com.mojang.brigadier.StringReader("1..5"))
                                .range()
                                .upperEndpoint()
                        == 5,
                "integer range " + args.getSimpleName());
        // Old enum names (LevelledMobs' EntityType.valueOf("ENDER_CRYSTAL")).
        check(
                LegacyNames.entityType("ENDER_CRYSTAL") == org.bukkit.entity.EntityType.END_CRYSTAL
                        && "END_CRYSTAL"
                                .equals(org.bukkit.Bukkit.getUnsafe()
                                        .get(org.bukkit.entity.EntityType.class, "ENDER_CRYSTAL")),
                "old EntityType names");
        // Names of older versions Paper answers too (Custom Bosses' EntityType.valueOf("PIG_ZOMBIE")).
        check(
                LegacyNames.entityType("PIG_ZOMBIE") == org.bukkit.entity.EntityType.ZOMBIFIED_PIGLIN
                        && LegacyNames.entityType("BOAT") == org.bukkit.entity.EntityType.OAK_BOAT
                        && LegacyNames.entityType("POTION") == org.bukkit.entity.EntityType.SPLASH_POTION,
                "EntityType names of older versions");
        org.bukkit.NamespacedKey key = new org.bukkit.NamespacedKey("selftest", "recipe");
        TestRecipe recipe = new TestRecipe(key);
        check(
                !Layer.server.addRecipe(recipe)
                        && SelfTest.refuses(() -> Layer.server.getRecipe(key), UnsupportedOperationException.class)
                        && SelfTest.refuses(() -> Layer.server.hasRecipe(key), UnsupportedOperationException.class)
                        && SelfTest.refuses(() -> Layer.server.removeRecipe(key), UnsupportedOperationException.class),
                "without a recipe registry the server rejects additions and cannot report or remove recipes");
        boolean console = false;
        for (net.kyori.adventure.audience.Audience a : Layer.server.audiences()) {
            console |= a == Layer.server.getConsoleSender();
        }
        check(console, "server audiences include the console");
        // Worlds builds its argument types' messages through Paper's MessageComponentSerializer.
        net.kyori.adventure.text.Component text = net.kyori.adventure.text.Component.text(
                "Bad duration", net.kyori.adventure.text.format.NamedTextColor.RED);
        var messages = io.papermc.paper.command.brigadier.MessageComponentSerializer.message();
        check(
                messages.deserialize(messages.serialize(text)).equals(text)
                        && messages.serialize(text).getString().equals("Bad duration"),
                "message component serializer");
        // InvSee++ lists the saved players by PlayerDataStorage's folder, which NMS mode sets from
        // the main world's folder before the worlds load.
        check(
                Layer.server.getWorlds().isEmpty()
                        && Layer.server.getLevelDirectory().equals(java.nio.file.Path.of("./world")),
                "main world folder before the worlds load");
        // The CommandAPI (Freecam) puts its topics straight into CraftBukkit's help map.
        check(
                Layer.server.getHelpMap() instanceof org.bukkit.craftbukkit.help.SimpleHelpMap map
                        && map.getClass().getSuperclass().getDeclaredField("helpTopics") != null,
                "help map is a SimpleHelpMap");
        org.bukkit.help.HelpTopic topic =
                new org.bukkit.craftbukkit.help.CustomHelpTopic("/freecam", "Camera", "Usage", "");
        Layer.server.getHelpMap().addTopic(topic);
        check(
                Layer.server.getHelpMap().getHelpTopic("/FREECAM") == topic
                        && topic.canSee(Layer.server.getConsoleSender()),
                "custom help topic");
        // WorldGuard asks who lit an exploding creeper; Vanilla does not record it.
        org.bukkit.entity.Creeper creeper = (org.bukkit.entity.Creeper)
                VEntity.create((VWorld) world, UUID.randomUUID(), org.bukkit.entity.EntityType.CREEPER);
        check(creeper.getIgniter() == null, "Creeper.getIgniter");
        batch6(world);
    }

    /** The gaps of the 300-plugin run (#548). */
    static void batch6(World world) {
        try {
            batch6Checks(world);
        } catch (ReflectiveOperationException | java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    static void batch6Checks(World world) throws ReflectiveOperationException, java.io.IOException {
        // BentoBox and Quests name banner patterns and effects as before 1.20.5 (the registries need a server).
        check(
                "RHOMBUS".equals(LegacyNames.newName("org/bukkit/block/banner/PatternType", "RHOMBUS_MIDDLE"))
                        && "SMALL_STRIPES"
                                .equals(LegacyNames.newName("org/bukkit/block/banner/PatternType", "STRIPE_SMALL"))
                        && "JUMP_BOOST".equals(LegacyNames.newName("org/bukkit/potion/PotionEffectType", "JUMP")),
                "old PatternType and effect names");
        // DeluxeHub, Duels and ItemEdit look for Spigot's configuration class.
        check(
                Class.forName("org.spigotmc.SpigotConfig").getField("bungee").getType() == boolean.class,
                "org.spigotmc.SpigotConfig");
        // UberEnchant asks the console whether it is in a conversation.
        org.bukkit.command.ConsoleCommandSender console = Layer.server.getConsoleSender();
        String[] got = new String[1];
        org.bukkit.conversations.Conversation talk =
                new org.bukkit.conversations.Conversation(null, console, new org.bukkit.conversations.StringPrompt() {
                    @Override
                    public String getPromptText(org.bukkit.conversations.ConversationContext context) {
                        return "Name?";
                    }

                    @Override
                    public org.bukkit.conversations.Prompt acceptInput(
                            org.bukkit.conversations.ConversationContext context, String input) {
                        got[0] = input;
                        return END_OF_CONVERSATION;
                    }
                });
        check(!console.isConversing(), "console not in a conversation");
        talk.begin();
        check(console.isConversing(), "console in a conversation");
        console.acceptConversationInput("Steve");
        check("Steve".equals(got[0]) && !console.isConversing(), "conversation takes the input and ends");
        // MinerTrack calls the Folia schedulers' methods by reflection.
        check(
                java.lang.reflect.Modifier.isPublic(Layer.server
                                .getGlobalRegionScheduler()
                                .getClass()
                                .getModifiers())
                        && java.lang.reflect.Modifier.isPublic(
                                Layer.server.getAsyncScheduler().getClass().getModifiers()),
                "Folia schedulers are public classes");
        // triumph-gui (NexusAuctionHouse) reads CraftMetaItem's displayName and lore fields.
        check(
                org.bukkit.craftbukkit.inventory.CraftMetaItem.class.getDeclaredField("displayName") != null
                        && org.bukkit.craftbukkit.inventory.CraftMetaItem.class.getDeclaredField("lore") != null,
                "CraftMetaItem fields");
        // They set the field with a text of its declared type, Mojang's in NMS mode (TPort, triumph-gui).
        try (var in = SelfTest.class
                .getClassLoader()
                .getResourceAsStream("org/bukkit/craftbukkit/inventory/CraftMetaItem.class")) {
            byte[] plain = in.readAllBytes();
            for (boolean mojang : new boolean[] {true, false}) {
                String type = mojang ? "net/minecraft/network/chat/Component" : "net/kyori/adventure/text/Component";
                var typed = java.lang.classfile.ClassFile.of()
                        .parse(org.openbukkit.boot.LayerLoader.metaTexts(plain, mojang));
                check(
                        typed.fields().stream()
                                .anyMatch(f -> f.fieldName().equalsString("displayName")
                                        && f.fieldType().equalsString("L" + type + ";")),
                        "CraftMetaItem.displayName is a " + type);
            }
        }
        // Dream Displays reads a command node's requirement directly (public in Paper's Brigadier).
        check(
                java.lang.reflect.Modifier.isPublic(com.mojang.brigadier.tree.CommandNode.class
                                .getDeclaredField("requirement")
                                .getModifiers())
                        || !(SelfTest.class.getClassLoader() instanceof org.openbukkit.boot.LayerLoader),
                "CommandNode.requirement is public in the layer");
        check(
                Layer.server.getResourcePack().isEmpty() && Layer.server.getServerResourcePack() == null,
                "no server resource pack");
    }

    interface SyntaxCall {
        void run() throws com.mojang.brigadier.exceptions.CommandSyntaxException;
    }

    static boolean throwsSyntax(SyntaxCall call) {
        try {
            call.run();
            return false;
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            return true;
        }
    }

    record TestRecipe(org.bukkit.NamespacedKey getKey) implements org.bukkit.inventory.Recipe, org.bukkit.Keyed {
        @Override
        public org.bukkit.inventory.ItemStack getResult() {
            return null;
        }
    }
}
