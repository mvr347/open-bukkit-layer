// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.InputStream;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginDescriptionFile;
import org.openbukkit.jvm.Native;

/** Self test parts: event kinds, dialogs, item metas and components, and the calls that reach the server. */
final class SelfTestEvents {
    private SelfTestEvents() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    /**
     * The modifiers built from the damage event's reductions (events 1.41) take what the server
     * takes: 20 damage against 9 armour with 3 toughness, Resistance II and 4 absorption leave
     * 7.136 to the health ({@code CombatRules}, Resistance's fifths, then absorption).
     */
    static void damageModifiersFromTheEvent() {
        var m = DamageModifiers.of(null, 20.0, 0f, true, 9f, 3f, 1, 4.0);
        double left =
                m.values().values().stream().mapToDouble(Double::doubleValue).sum();
        float armored = 20f * (1f - 1.8f / 25f);
        double expected = armored * 15 / 25.0f - 4.0;
        check(Math.abs(left - expected) < 1e-4, "damage modifiers from the event's reductions: " + left);
        check(
                m.values().get(org.bukkit.event.entity.EntityDamageEvent.DamageModifier.HARD_HAT) == -0.0,
                "no helmet modifier without a type that damages helmets");
        var none = DamageModifiers.of(null, 20.0, 0f, false, 0f, 0f, -1, 0.0);
        check(
                none.values().get(org.bukkit.event.entity.EntityDamageEvent.DamageModifier.RESISTANCE) == -0.0,
                "no Resistance modifier for an amplifier of -1");
        check(
                m.values().keySet() == m.functions().keySet()
                        && none.values().keySet() == none.functions().keySet()
                        && none.values().keySet().equals(none.values().keySet()),
                "the values and functions share one key set (the event's constructor compares them)");
        var values = m.values().values();
        check(
                values.stream().allMatch(java.util.Objects::nonNull)
                        && !values.stream().allMatch(v -> v == 20.0)
                        && values.stream().toList().equals(java.util.List.copyOf(values)),
                "the modifiers' values answer allMatch and the other stream operations from the map");
    }

    /** Damage without an attacker or a block keeps only the causes Paper gives it then. */
    static void damageOfNobody() {
        for (String type : new String[] {"thrown", "arrow", "mob_attack", "indirect_magic", "in_fire", "explosion"}) {
            check(
                    WorldEvents.causeOfNobody("minecraft:" + type)
                            == org.bukkit.event.entity.EntityDamageEvent.DamageCause.CUSTOM,
                    type + " damage of nobody has the cause CUSTOM");
        }
        check(
                WorldEvents.causeOfNobody("minecraft:fall")
                                == org.bukkit.event.entity.EntityDamageEvent.DamageCause.FALL
                        && WorldEvents.causeOfNobody("minecraft:magic")
                                == org.bukkit.event.entity.EntityDamageEvent.DamageCause.MAGIC,
                "fall and magic damage of nobody keep their causes");
    }

    /** Bukkit plugins among themselves as on Paper; a hide outlasts a native plugin's change of the default. */
    private static void sightOfSeveralPlugins() {
        Sight hidden = Sight.with(null, "a", true, true, true);
        Sight both = Sight.with(hidden, "b", true, true, true);
        check(
                Sight.say(Sight.with(both, "a", false, true, true)) == 0
                        && Sight.with(hidden, "a", false, true, true) == null
                        && Sight.with(null, "a", false, true, true) == null,
                "an entity stays hidden until every plugin that hid it shows it");
        Sight shown = Sight.with(hidden, "b", false, false, true);
        check(
                Sight.sees(shown, false, -1)
                        && Sight.sees(Sight.with(shown, "a", true, false, true), false, -1)
                        && !Sight.sees(Sight.with(shown, "b", true, false, true), false, -1),
                "one hidden by default is seen while a plugin shows it");
        check(
                !Sight.sees(Sight.current(hidden, false), false, -1)
                        && !Sight.sees(Sight.current(hidden, true), true, -1)
                        && Sight.say(Sight.with(null, "a", true, false, true)) == 0
                        && Sight.with(null, "a", true, false, false) == null
                        && Sight.current(shown, true) == null,
                "a hide outlasts a native plugin's change of the default, a show does not");
        Sight seen = Sight.checked(shown, -1, true);
        check(
                Sight.checked(shown, -1, false) == shown
                        && Sight.checked(seen, -1, true).equals(seen)
                        && Sight.checked(seen, -1, false) == null
                        && Sight.checked(seen, 0, false) == seen,
                "a show the server had ends when a native plugin showed and hid the entity by default");
        check(
                Sight.known(seen, -1) && !Sight.known(seen, 0) && !Sight.known(shown, -1) && Sight.known(hidden, 0),
                "a show the server may not have any more is said again");
        check(
                !Sight.sees(null, true, 0) && Sight.sees(null, false, 1) && !Sight.sees(hidden, true, 1),
                "what native plugins say counts too");
    }

    /** The force of a shot as Paper has it, from a server that reports a bow's draw and from an older one. */
    static void shotForce() {
        sightOfSeveralPlugins();
        check(
                LivingEvents.force(false, true, 0.5f, true) == 0.5f
                        && LivingEvents.force(false, false, 1f, true) == 1f
                        && LivingEvents.force(false, true, 3f, false) == 1f
                        && LivingEvents.force(false, true, 1.5f, false) == 0.5f
                        && LivingEvents.force(false, false, 1.6f, false) == 1f,
                "a bow's force is its draw, divided once on a server that reports the arrow's speed");
        check(
                LivingEvents.force(true, true, 3.15f, true) == 1f && LivingEvents.force(true, false, 1.6f, false) == 1f,
                "a crossbow's force is 1");
    }

    /**
     * Resting native subscriptions (events 1.40): a kind rests only while no listener hears it, a
     * registration arms it again, and one that comes between the check and the rest arms it again
     * at once; a plugin's own {@code HandlerList.register} is redirected so that it arms them too.
     */
    static void restingEvents() throws Exception {
        java.util.List<String> calls = new java.util.ArrayList<>();
        RestingEvents.Arm arm = (handle, on) -> calls.add(handle + (on ? "+" : "-"));
        var k = new RestingEvents.Kind(org.openbukkit.abi.SoulEvents.EVENT_ENTITY_DAMAGE, new long[] {7, 8});
        check(
                k.rest(kind -> false, arm) && k.resting && calls.equals(java.util.List.of("7-", "8-")),
                "a kind without listeners rests all its subscriptions");
        calls.clear();
        k.wake(kind -> false, arm);
        check(k.resting && calls.isEmpty(), "a resting kind stays resting without a listener");
        k.wake(kind -> true, arm);
        check(!k.resting && calls.equals(java.util.List.of("7+", "8+")), "a listener arms a resting kind");
        calls.clear();
        check(
                !k.rest(kind -> true, arm) && !k.resting && calls.equals(java.util.List.of("7-", "8-", "7+", "8+")),
                "a listener registered while the kind goes to rest arms it again at once");
        var handlers = org.bukkit.event.entity.EntityDamageByEntityEvent.getHandlerList();
        boolean before = RestingEvents.heard(org.openbukkit.abi.SoulEvents.EVENT_ENTITY_DAMAGE);
        var plugin = (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
                SelfTest.class.getClassLoader(),
                new Class<?>[] {org.bukkit.plugin.Plugin.class},
                (proxy, m, a) -> switch (m.getName()) {
                    case "getName" -> "Test";
                    case "isEnabled" -> true;
                    default -> null;
                });
        var listener = new org.bukkit.plugin.RegisteredListener(
                new org.bukkit.event.Listener() {}, (l, e) -> {}, org.bukkit.event.EventPriority.NORMAL, plugin, false);
        ClassLoader rewriting = new ClassLoader(SelfTest.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!name.equals(ListenerSample.class.getName())) {
                    return super.loadClass(name, resolve);
                }
                synchronized (getClassLoadingLock(name)) {
                    Class<?> c = findLoadedClass(name);
                    if (c == null) {
                        try (InputStream in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                            byte[] b = ListenerCalls.rewrite(in.readAllBytes(), null);
                            c = defineClass(name, b, 0, b.length);
                        } catch (java.io.IOException e) {
                            throw new ClassNotFoundException(name, e);
                        }
                    }
                    return c;
                }
            }
        };
        byte[] original;
        try (InputStream in = SelfTest.class
                .getClassLoader()
                .getResourceAsStream(ListenerSample.class.getName().replace('.', '/') + ".class")) {
            original = in.readAllBytes();
        }
        boolean redirected =
                java.lang.classfile.ClassFile.of().parse(ListenerCalls.rewrite(original, null)).methods().stream()
                        .flatMap(m -> m.code().stream())
                        .flatMap(c -> c.elementList().stream())
                        .anyMatch(e -> e instanceof java.lang.classfile.instruction.InvokeInstruction ii
                                && ii.owner().asInternalName().equals("org/openbukkit/ListenerCalls"));
        rewriting
                .loadClass(ListenerSample.class.getName())
                .getMethod("add", org.bukkit.event.HandlerList.class, org.bukkit.plugin.RegisteredListener.class)
                .invoke(null, handlers, listener);
        boolean heard = RestingEvents.heard(org.openbukkit.abi.SoulEvents.EVENT_ENTITY_DAMAGE);
        handlers.unregister(listener);
        check(
                redirected && heard && RestingEvents.heard(org.openbukkit.abi.SoulEvents.EVENT_ENTITY_DAMAGE) == before,
                "HandlerList.register of a plugin class goes through the layer, and its listener hears the kind");
        var physics = org.bukkit.event.block.BlockPhysicsEvent.getHandlerList();
        int kind = org.openbukkit.abi.SoulEvents.EVENT_BLOCK_PHYSICS;
        boolean silent = !RestingEvents.heard(kind);
        physics.register(listener);
        boolean listened = RestingEvents.heard(kind);
        physics.unregister(listener);
        check(silent && listened, "physics events rest while no plugin listens to them");
    }

    /**
     * The events protection plugins rely on (#652): hanging, entity placing, armour stand,
     * bucket, sign and lingering potion actions, item drops; the pre-login events come with
     * their own native kind where the server has it, and a refusal there ends the login.
     */
    static void protectionEvents() {
        int action = org.openbukkit.abi.SoulEvents.EVENT_GAMEPLAY_ACTION;
        java.util.Map<Class<?>, Integer> expected = java.util.Map.ofEntries(
                java.util.Map.entry(org.bukkit.event.hanging.HangingPlaceEvent.class, action),
                java.util.Map.entry(org.bukkit.event.hanging.HangingBreakEvent.class, action),
                java.util.Map.entry(org.bukkit.event.hanging.HangingBreakByEntityEvent.class, action),
                java.util.Map.entry(org.bukkit.event.entity.EntityPlaceEvent.class, action),
                java.util.Map.entry(org.bukkit.event.player.PlayerArmorStandManipulateEvent.class, action),
                java.util.Map.entry(org.bukkit.event.player.PlayerBucketEntityEvent.class, action),
                java.util.Map.entry(io.papermc.paper.event.player.PlayerOpenSignEvent.class, action),
                java.util.Map.entry(org.bukkit.event.entity.LingeringPotionSplashEvent.class, action),
                java.util.Map.entry(
                        org.bukkit.event.player.PlayerDropItemEvent.class,
                        org.openbukkit.abi.SoulEvents.EVENT_PLAYER_DROP_ITEM),
                java.util.Map.entry(org.bukkit.event.player.AsyncPlayerPreLoginEvent.class, PreLogin.KIND),
                java.util.Map.entry(org.bukkit.event.player.PlayerPreLoginEvent.class, PreLogin.KIND));
        boolean all = true;
        for (var e : expected.entrySet()) {
            all &= e.getValue().equals(Events.KINDS.get(e.getKey().getName().replace('.', '/')));
        }
        check(all, "protection event classes map to their native events");
        check(
                PreLogin.refusal(java.util.UUID.randomUUID(), "Steve", "127.0.0.1", "") == null,
                "a pre-login nobody refuses goes on");
        var plugin = (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
                SelfTest.class.getClassLoader(),
                new Class<?>[] {org.bukkit.plugin.Plugin.class},
                (proxy, m, a) -> switch (m.getName()) {
                    case "getName" -> "Test";
                    case "isEnabled" -> true;
                    default -> null;
                });
        var listener = new org.bukkit.event.Listener() {};
        var handlers = org.bukkit.event.player.AsyncPlayerPreLoginEvent.getHandlerList();
        var banned = new org.bukkit.plugin.RegisteredListener(
                listener,
                (l, event) -> ((org.bukkit.event.player.AsyncPlayerPreLoginEvent) event)
                        .disallow(
                                org.bukkit.event.player.AsyncPlayerPreLoginEvent.Result.KICK_BANNED,
                                net.kyori.adventure.text.Component.text("banned")),
                org.bukkit.event.EventPriority.NORMAL,
                plugin,
                false);
        handlers.register(banned);
        try {
            check(
                    net.kyori.adventure.text.Component.text("banned")
                            .equals(PreLogin.refusal(java.util.UUID.randomUUID(), "Steve", "127.0.0.1", "")),
                    "a pre-login refusal and its message");
        } finally {
            handlers.unregister(banned);
        }
    }

    /**
     * The vehicle, menu, crafting and container events (#581): each class maps to its kind, and a
     * class whose handler list its subclasses share gets their kinds too.
     */
    static void menuEventKinds() {
        java.util.Map<Class<?>, Integer> expected = java.util.Map.ofEntries(
                java.util.Map.entry(
                        org.bukkit.event.vehicle.VehicleMoveEvent.class,
                        org.openbukkit.abi.SoulEvents.EVENT_VEHICLE_MOVE),
                java.util.Map.entry(
                        org.bukkit.event.vehicle.VehicleCollisionEvent.class,
                        org.openbukkit.abi.SoulEvents.EVENT_VEHICLE_ENTITY_COLLISION),
                java.util.Map.entry(
                        org.bukkit.event.inventory.PrepareInventoryResultEvent.class,
                        org.openbukkit.abi.SoulEvents.EVENT_PREPARE_RESULT),
                java.util.Map.entry(
                        org.bukkit.event.inventory.PrepareAnvilEvent.class,
                        org.openbukkit.abi.SoulEvents.EVENT_ANVIL_PREPARE),
                java.util.Map.entry(
                        org.bukkit.event.enchantment.PrepareItemEnchantEvent.class,
                        org.openbukkit.abi.SoulEvents.EVENT_ENCHANT_PREPARE),
                java.util.Map.entry(
                        org.bukkit.event.inventory.SmithItemEvent.class,
                        org.openbukkit.abi.SoulEvents.EVENT_INVENTORY_CLICK),
                java.util.Map.entry(
                        org.bukkit.event.block.BlockCookEvent.class, org.openbukkit.abi.SoulEvents.EVENT_CAMPFIRE_COOK),
                java.util.Map.entry(
                        io.papermc.paper.event.player.PlayerPurchaseEvent.class,
                        org.openbukkit.abi.SoulEvents.EVENT_PLAYER_TRADE),
                java.util.Map.entry(
                        io.papermc.paper.event.inventory.ItemCraftedEvent.class,
                        org.openbukkit.abi.SoulEvents.EVENT_CRAFT_ITEM),
                java.util.Map.entry(
                        com.destroystokyo.paper.event.player.PlayerRecipeBookClickEvent.class,
                        org.openbukkit.abi.SoulEvents.EVENT_PLAYER_RECIPE_BOOK_CLICK),
                java.util.Map.entry(
                        io.papermc.paper.event.player.PlayerLecternPageChangeEvent.class,
                        org.openbukkit.abi.SoulEvents.EVENT_LECTERN_PAGE));
        boolean all = true;
        for (var e : expected.entrySet()) {
            all &= e.getValue().equals(Events.KINDS.get(e.getKey().getName().replace('.', '/')));
        }
        check(all, "vehicle, menu and container event classes map to their native events");
        java.util.Set<Integer> kinds = new java.util.HashSet<>(java.util.Set.of(
                org.openbukkit.abi.SoulEvents.EVENT_PREPARE_RESULT,
                org.openbukkit.abi.SoulEvents.EVENT_CAMPFIRE_COOK,
                org.openbukkit.abi.SoulEvents.EVENT_BREWING_START));
        WorldEvents.implied(kinds);
        check(
                kinds.contains(org.openbukkit.abi.SoulEvents.EVENT_ANVIL_PREPARE)
                        && kinds.contains(org.openbukkit.abi.SoulEvents.EVENT_FURNACE_SMELT)
                        && kinds.contains(org.openbukkit.abi.SoulEvents.EVENT_FURNACE_START_SMELT)
                        && kinds.contains(org.openbukkit.abi.SoulEvents.EVENT_INVENTORY_OPEN)
                        && kinds.contains(org.openbukkit.abi.SoulEvents.EVENT_CRAFT_ITEM)
                        && !kinds.contains(org.openbukkit.abi.SoulEvents.EVENT_VEHICLE_MOVE),
                "shared handler lists imply their kinds");
    }

    /** The native events the layer delivers as Bukkit events (#529): each class maps to its kind. */
    static void eventKinds() {
        java.util.Map<Class<?>, Integer> expected = java.util.Map.of(
                org.bukkit.event.player.PlayerToggleSneakEvent.class,
                        org.openbukkit.abi.SoulEvents.EVENT_PLAYER_TOGGLE_SNEAK,
                org.bukkit.event.player.PlayerBedEnterEvent.class, org.openbukkit.abi.SoulEvents.EVENT_PLAYER_BED_ENTER,
                org.bukkit.event.entity.ProjectileHitEvent.class, org.openbukkit.abi.SoulEvents.EVENT_PROJECTILE_HIT,
                org.bukkit.event.vehicle.VehicleEnterEvent.class, org.openbukkit.abi.SoulEvents.EVENT_VEHICLE_ENTER,
                org.bukkit.event.block.BlockGrowEvent.class, org.openbukkit.abi.SoulEvents.EVENT_BLOCK_GROW,
                org.bukkit.event.world.ChunkLoadEvent.class, org.openbukkit.abi.SoulEvents.EVENT_CHUNK_LOAD,
                org.bukkit.event.weather.ThunderChangeEvent.class, org.openbukkit.abi.SoulEvents.EVENT_WEATHER_CHANGE,
                org.bukkit.event.inventory.FurnaceSmeltEvent.class, org.openbukkit.abi.SoulEvents.EVENT_FURNACE_SMELT,
                org.bukkit.event.inventory.CraftItemEvent.class, org.openbukkit.abi.SoulEvents.EVENT_CRAFT_ITEM,
                org.bukkit.event.block.BlockPlaceEvent.class, org.openbukkit.abi.SoulEvents.EVENT_BLOCK_PLACE);
        boolean all = true;
        for (var e : expected.entrySet()) {
            all &= e.getValue().equals(Events.KINDS.get(e.getKey().getName().replace('.', '/')));
        }
        check(all, "Bukkit event classes map to their native events");
        check(
                Integer.valueOf(org.openbukkit.abi.SoulEvents.EVENT_PROJECTILE_HIT)
                        .equals(Events.KINDS.get("com/destroystokyo/paper/event/entity/ProjectileCollideEvent")),
                "Paper's ProjectileCollideEvent comes with the projectile hit");
        menuEventKinds();
        protectionEvents();
        VStatistics.Parsed jump = VStatistics.parse("minecraft.custom:minecraft.jump");
        VStatistics.Parsed mined = VStatistics.parse("minecraft.mined:minecraft.stone");
        check(
                jump != null
                        && jump.statistic() == org.bukkit.Statistic.JUMP
                        && mined != null
                        && mined.statistic() == org.bukkit.Statistic.MINE_BLOCK
                        && mined.material() == org.bukkit.Material.STONE
                        && VStatistics.parse("minecraft:nothing") == null,
                "statistics by their ids");
        check(
                BlockEvents.tree(org.bukkit.Material.SPRUCE_SAPLING) == org.bukkit.TreeType.REDWOOD
                        && BlockEvents.tree(org.bukkit.Material.OAK_SAPLING) == org.bukkit.TreeType.TREE
                        && BlockEvents.tree(org.bukkit.Material.CRIMSON_FUNGUS) == org.bukkit.TreeType.CRIMSON_FUNGUS,
                "tree types of saplings");
        check(
                PlayerEvents.gameMode(3) == org.bukkit.GameMode.SPECTATOR
                        && PlayerEvents.gameMode(0) == org.bukkit.GameMode.SURVIVAL,
                "game modes by their ids");
    }

    static void scratchGrowth() throws Throwable {
        var descriptor = java.lang.foreign.FunctionDescriptor.ofVoid();
        var callback = Native.upcall(SelfTestEvents.class, "growScratch", descriptor);
        var s = Native.scratch();
        var text = s.str("outer");
        Native.LINKER.downcallHandle(callback, descriptor).invokeExact();
        check(Native.string(text).equals("outer"), "nested growth preserves the outer call");
        var large = s.reset().alloc(16);
        s.reset();
        Native.trimIdleBuffers();
        check(s.alloc(16).scope() == large.scope(), "recently used large scratch stays available");
        s.reset();
        Native.trimIdleBuffers();
        check(s.alloc(16).scope() != large.scope(), "idle large scratch is retired");
        s.reset();
        listsOnThePool();
        growingString();
    }

    /** A string that got longer again after the host named the size it needs (its world ticks on) is read whole. */
    private static void growingString() {
        int[] calls = {0};
        String read = Native.readString(buf -> {
            byte[] value =
                    "x".repeat(300 + 100 * Math.min(calls[0]++, 3)).getBytes(java.nio.charset.StandardCharsets.UTF_8);
            long cap = buf.get(java.lang.foreign.ValueLayout.JAVA_LONG, org.openbukkit.abi.SoulCore.StrBuf.cap);
            buf.set(java.lang.foreign.ValueLayout.JAVA_LONG, org.openbukkit.abi.SoulCore.StrBuf.len, value.length);
            if (value.length > cap) {
                return org.openbukkit.abi.SoulCore.STATUS_BUFFER_TOO_SMALL;
            }
            java.lang.foreign.MemorySegment.copy(
                    java.lang.foreign.MemorySegment.ofArray(value),
                    0,
                    buf.get(java.lang.foreign.ValueLayout.ADDRESS, org.openbukkit.abi.SoulCore.StrBuf.ptr)
                            .reinterpret(cap),
                    0,
                    value.length);
            return org.openbukkit.abi.SoulCore.STATUS_OK;
        });
        check(read != null && read.length() == 600, "a string that grows between two calls is read whole");
    }

    /**
     * A list result of the host arrives whole on the common pool's threads ({@code CompletableFuture.supplyAsync}),
     * which clear their thread-locals after each task, also while other threads call the host.
     */
    static void listsOnThePool() throws Throwable {
        var push = Native.LINKER.downcallHandle(org.openbukkit.abi.SoulCore.ListSink.PUSH);
        for (int task = 0; task < 64; task++) {
            var seen = new java.util.concurrent.atomic.AtomicInteger();
            java.util.concurrent.CompletableFuture.runAsync(() -> {
                        Native.scratch();
                        Native.forEach(
                                sink -> {
                                    try {
                                        Thread other = new Thread(Native::scratch);
                                        other.start();
                                        other.join();
                                        var fn = sink.get(
                                                java.lang.foreign.ValueLayout.ADDRESS,
                                                org.openbukkit.abi.SoulCore.ListSink.push);
                                        push.invokeExact(fn, java.lang.foreign.MemorySegment.NULL, sink);
                                    } catch (Throwable t) {
                                        throw Native.rethrow(t);
                                    }
                                    return 0;
                                },
                                item -> seen.incrementAndGet());
                    })
                    .get();
            check(seen.get() == 1, "a list result on the common pool keeps its elements (task " + task + ")");
        }
    }

    private static void growScratch() {
        Native.scratch().alloc(2 * 1024 * 1024);
        Native.scratch().alloc(128);
        Native.trimIdleBuffers();
    }

    /**
     * The parts of recipes, advancements and the main scoreboard over the ABI that need no server
     * (#529): records, number formats, display slots, requirements. Their calls need the server.
     */
    static void abi2Areas() {
        var s = org.openbukkit.jvm.Native.scratch();
        var at = s.alloc(org.openbukkit.abi.SoulRecipes.RecipeIngredient.SIZE);
        VRecipes.ingredient(s, at, org.bukkit.inventory.RecipeChoice.empty());
        check(VRecipes.choice(at) == org.bukkit.inventory.RecipeChoice.empty(), "empty recipe ingredient as a record");
        var styled = io.papermc.paper.scoreboard.numbers.NumberFormat.styled(
                net.kyori.adventure.text.format.Style.style(net.kyori.adventure.text.format.NamedTextColor.RED));
        var fixed =
                io.papermc.paper.scoreboard.numbers.NumberFormat.fixed(net.kyori.adventure.text.Component.text("x"));
        java.util.function.Function<
                        io.papermc.paper.scoreboard.numbers.NumberFormat,
                        io.papermc.paper.scoreboard.numbers.NumberFormat>
                trip = f -> VMainObjectives.format(
                VMainObjectives.formatKind(f),
                VMainObjectives.formatValue(f) == null
                        ? ""
                        : net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson()
                                .serialize(VMainObjectives.formatValue(f)));
        check(
                trip.apply(styled).equals(styled)
                        && trip.apply(fixed).equals(fixed)
                        && trip.apply(io.papermc.paper.scoreboard.numbers.NumberFormat.blank())
                                .equals(io.papermc.paper.scoreboard.numbers.NumberFormat.blank())
                        && trip.apply(null) == null,
                "score number formats as the server's");
        boolean slots = true;
        for (org.bukkit.scoreboard.DisplaySlot d : org.bukkit.scoreboard.DisplaySlot.values()) {
            slots &= VMainObjectives.slot(VPluginScoreboard.slotId(d)) == d;
        }
        check(slots, "display slots as the server's ids");
        check(
                new VAdvancements.VRequirement(java.util.List.of("a")).isStrict()
                        && !new VAdvancements.VRequirement(java.util.List.of("a", "b")).isStrict(),
                "advancement requirements");
    }

    /** What the 0.1.15 plugin run found (#595): parts that need no world. */
    static void pluginRun595() throws Exception {
        // A draft keeps its identity when its saved data already has a UUID.
        java.util.UUID id = new java.util.UUID(0x0000000100000002L, 0x0000000300000004L);
        check(
                VWorld.withUuid("", id).equals("{UUID:[I;1,2,3,4]}")
                        && VWorld.withUuid("{UUID:[I;0,0,0,0]}", id).equals("{UUID:[I;1,2,3,4]}")
                        && VWorld.withUuid("{Item:{id:\"minecraft:stone\"}}", id)
                                .equals("{UUID:[I;1,2,3,4],Item:{id:\"minecraft:stone\"}}"),
                "World.spawn from an event hook: the data with the chosen UUID");
        // Paper's brigadier: CommandNode.removeCommand (Typewriter unregisters its commands).
        var node = com.mojang.brigadier.builder.LiteralArgumentBuilder.<Object>literal("tw")
                .then(com.mojang.brigadier.builder.LiteralArgumentBuilder.<Object>literal("a"))
                .then(com.mojang.brigadier.builder.RequiredArgumentBuilder.<Object, Integer>argument(
                        "n", com.mojang.brigadier.arguments.IntegerArgumentType.integer()))
                .build();
        byte[] plainNode;
        try (InputStream in =
                SelfTest.class.getClassLoader().getResourceAsStream("com/mojang/brigadier/tree/CommandNode.class")) {
            plainNode = in.readAllBytes();
        }
        check(
                java.lang.classfile.ClassFile.of()
                        .parse(org.openbukkit.boot.LayerLoader.withRemoveCommand(plainNode))
                        .methods()
                        .stream()
                        .anyMatch(m -> m.methodName().equalsString("removeCommand")),
                "CommandNode declares removeCommand");
        if (node.getClass().getClassLoader() instanceof org.openbukkit.boot.LayerLoader) {
            java.lang.reflect.Method remove =
                    com.mojang.brigadier.tree.CommandNode.class.getMethod("removeCommand", String.class);
            remove.invoke(node, "a");
            remove.invoke(node, "n");
            check(
                    node.getChild("a") == null
                            && node.getChild("n") == null
                            && node.getChildren().isEmpty(),
                    "CommandNode.removeCommand");
        }
        // CraftCow.CraftVariant and the like are classes of their own: the name CraftCow is the
        // generated entity class's in NMS mode (MythicMobs' LinkageError).
        for (String name : new String[] {
            "CraftCat$CraftType",
            "CraftChicken$CraftVariant",
            "CraftCow$CraftVariant",
            "CraftFrog$CraftVariant",
            "CraftPig$CraftVariant",
            "CraftWolf$CraftVariant"
        }) {
            String outer = name.substring(0, name.indexOf('$'));
            check(
                    SelfTest.class.getClassLoader().getResource("org/bukkit/craftbukkit/entity/" + name + ".class")
                                    != null
                            && SelfTest.class
                                            .getClassLoader()
                                            .getResource("org/bukkit/craftbukkit/entity/" + outer + ".class")
                                    == null,
                    name + " without a class " + outer);
        }
        // Paper's feature flag provider is found (Worlds); its data comes from Mojang's registries.
        boolean provided;
        try {
            provided = org.bukkit.entity.EntityType.PIG.requiredFeatures().contains(org.bukkit.FeatureFlag.VANILLA);
        } catch (UnsupportedOperationException e) {
            provided = !NmsMode.running();
        }
        check(provided, "FeatureDependant.requiredFeatures through the provider");
        // EssentialsX 2.22 says "unsupported server version" for anything newer than 26.1.2.
        PluginDescriptionFile essentials = new PluginDescriptionFile("Essentials", "2.22.0-dev+1", "x.Main");
        check(
                "26.1.2".equals(PretendVersions.of(essentials, java.util.logging.Logger.getAnonymousLogger())),
                "EssentialsX 2.22 is told Minecraft 26.1.2");
        // Only a server newer than the told version tells it: a host of 1.21.11 tells the truth.
        check(
                PretendVersions.compare("1.21.11", "26.1.2") < 0
                        && PretendVersions.compare("26.4", "26.1.2") > 0
                        && PretendVersions.compare("26.1", "26.1.0") == 0,
                "release versions compare part by part");
    }

    /**
     * Paper's dialog API without a server (#551): Dialog.create through the service providers,
     * the SNBT definition the server gets, inputs of a custom click, layer callbacks.
     */
    static void dialogs() {
        io.papermc.paper.dialog.Dialog dialog = io.papermc.paper.dialog.Dialog.create(b -> b.empty()
                .base(io.papermc.paper.registry.data.dialog.DialogBase.builder(
                                net.kyori.adventure.text.Component.text("Settings"))
                        .body(java.util.List.of(io.papermc.paper.registry.data.dialog.body.DialogBody.plainMessage(
                                net.kyori.adventure.text.Component.text("Hello"))))
                        .inputs(java.util.List.of(
                                io.papermc.paper.registry.data.dialog.input.DialogInput.text(
                                                "name", net.kyori.adventure.text.Component.text("Name"))
                                        .maxLength(16)
                                        .build(),
                                io.papermc.paper.registry.data.dialog.input.DialogInput.bool(
                                                "sort", net.kyori.adventure.text.Component.text("Sort"))
                                        .initial(true)
                                        .build()))
                        .build())
                .type(io.papermc.paper.registry.data.dialog.type.DialogType.multiAction(java.util.List.of(
                                io.papermc.paper.registry.data.dialog.ActionButton.builder(
                                                net.kyori.adventure.text.Component.text("Save"))
                                        .action(io.papermc.paper.registry.data.dialog.action.DialogAction.customClick(
                                                net.kyori.adventure.key.Key.key("test:save"),
                                                net.kyori.adventure.nbt.api.BinaryTagHolder.binaryTagHolder(
                                                        "{page:2}")))
                                        .build(),
                                io.papermc.paper.registry.data.dialog.ActionButton.builder(
                                                net.kyori.adventure.text.Component.text("Help"))
                                        .action(io.papermc.paper.registry.data.dialog.action.DialogAction.staticAction(
                                                net.kyori.adventure.text.event.ClickEvent.openUrl(
                                                        "https://example.org")))
                                        .build()))
                        .columns(1)
                        .build()));
        var def = (java.util.Map<?, ?>) Snbt.parse(VDialogs.spec(dialog));
        var actions = (java.util.List<?>) def.get("actions");
        var save = (java.util.Map<?, ?>) ((java.util.Map<?, ?>) actions.get(0)).get("action");
        var help = (java.util.Map<?, ?>) ((java.util.Map<?, ?>) actions.get(1)).get("action");
        var inputs = (java.util.List<?>) def.get("inputs");
        check(
                "minecraft:multi_action".equals(def.get("type"))
                        && ((Number) def.get("columns")).intValue() == 1
                        && "minecraft:dynamic/custom".equals(save.get("type"))
                        && "test:save".equals(save.get("id"))
                        && ((Number) ((java.util.Map<?, ?>) save.get("additions")).get("page")).intValue() == 2
                        && "minecraft:open_url".equals(help.get("type"))
                        && "https://example.org".equals(help.get("url"))
                        && "minecraft:text".equals(((java.util.Map<?, ?>) inputs.get(0)).get("type"))
                        && ((Number) ((java.util.Map<?, ?>) inputs.get(0)).get("max_length")).intValue() == 16
                        && "minecraft:plain_message"
                                .equals(((java.util.Map<?, ?>) ((java.util.List<?>) def.get("body")).get(0))
                                        .get("type"))
                        && "close".equals(def.get("after_action")),
                "dialog as Vanilla's SNBT definition");
        var view = VDialogs.response("{name:\"Steve\",sort:1b,amount:2.5f}");
        check(
                "Steve".equals(view.getText("name"))
                        && Boolean.TRUE.equals(view.getBoolean("sort"))
                        && view.getFloat("amount") == 2.5f
                        && view.getText("none") == null,
                "dialog response view");
        String[] got = new String[1];
        var callback = io.papermc.paper.registry.data.dialog.action.DialogAction.customClick(
                (r, a) -> got[0] = r.getText("name"),
                net.kyori.adventure.text.event.ClickCallback.Options.builder()
                        .uses(1)
                        .build());
        String id = callback.id().asString();
        boolean ran = VDialogs.runCallback(id, "{name:\"Alex\"}", net.kyori.adventure.audience.Audience.empty());
        got[0] = "Alex".equals(got[0]) ? "first" : null;
        VDialogs.runCallback(id, "{name:\"Again\"}", net.kyori.adventure.audience.Audience.empty());
        check(
                ran
                        && "first".equals(got[0])
                        && !VDialogs.runCallback("test:save", "", net.kyori.adventure.audience.Audience.empty()),
                "dialog callbacks: run once, other ids are no callbacks");
        check(
                new VDialogs.Notice(null).action().width() == 150
                        && VDialogs.spec(io.papermc.paper.dialog.Dialog.create(b -> b.empty()
                                        .base(io.papermc.paper.registry.data.dialog.DialogBase.builder(
                                                        net.kyori.adventure.text.Component.text("x"))
                                                .build())
                                        .type(io.papermc.paper.registry.data.dialog.type.DialogType.notice())))
                                .contains("minecraft:notice"),
                "notice dialog with Vanilla's default button");
        // #1666: AuthMe's pre-join dialog goes out with the configuration's show_dialog (inline, network
        // NBT) and its answer comes back as a configuration custom_click_action.
        byte[] shown = ConfigurePhase.showDialogBody(0x12, dialog);
        java.util.Map<String, Object> inline = VDialogs.inline(dialog);
        byte[] clicked = {
            0x09, 0x09, 't', 'e', 's', 't', ':', 's', 'a', 'v', 'e', 0x0e, 0x0a, 0x08, 0x00, 0x04, 'n', 'a', 'm', 'e',
            0x00, 0x03, 'B', 'o', 'b', 0x00
        };
        var click = ConfigurePhase.Click.parse(clicked);
        var none = ConfigurePhase.Click.parse(new byte[] {0x09, 0x04, 'a', ':', 'b', 'c', 0x01, 0x00});
        byte[] tag = java.util.Arrays.copyOfRange(shown, 1, shown.length);
        var read = (java.util.Map<?, ?>) BinaryNbt.readNetwork(tag, Long.MAX_VALUE, 512);
        check(
                shown[0] == 0x12
                        && java.util.Arrays.equals(BinaryNbt.writeNetwork(read), tag)
                        && java.util.Arrays.equals(BinaryNbt.writeNetwork(inline), tag)
                        && "minecraft:multi_action".equals(read.get("type"))
                        && read.get("inputs") instanceof java.util.List<?> fields
                        && fields.size() == 2
                        && "test:save".equals(click.id())
                        && "Bob".equals(VDialogs.response(click.payload()).getText("name"))
                        && "a:bc".equals(none.id())
                        && none.payload().isEmpty()
                        && SelfTest.refuses(
                                () -> VDialogs.inline(new net.kyori.adventure.dialog.DialogLike() {}),
                                UnsupportedOperationException.class),
                "configuration dialogs: inline show_dialog body, custom click with and without inputs");
        // #2070: a plugin's resource packs in the configuration: resource_pack_push and _pop as Mojang encodes them.
        var pack = net.kyori.adventure.resource.ResourcePackInfo.resourcePackInfo(
                new java.util.UUID(1, 2), java.net.URI.create("http://a/ü"), "ab");
        byte[] push = ConfigurePacks.pushBody(0x09, pack, true, net.kyori.adventure.text.Component.text("Hi"));
        byte[] expected = {
            0x09, 0, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 2, 15, 'h', 't', 't', 'p', ':', '/', '/', 'a', '/', '%',
            'C', '3', '%', 'B', 'C', 2, 'a', 'b', 1, 1, 0x08, 0, 2, 'H', 'i'
        };
        check(
                java.util.Arrays.equals(push, expected)
                        && java.util.Arrays.equals(ConfigurePacks.popBody(0x08, null), new byte[] {0x08, 0})
                        && ConfigurePacks.popBody(0x08, pack.id()).length == 18
                        && ConfigurePacks.pushBody(0x09, pack, false, null)[36] == 0,
                "configuration resource packs: push with and without a prompt, pop of one and of all");
    }

    /** Item metas of the kinds over item components (#529). */
    static void itemMetas() {
        var book = (org.bukkit.inventory.meta.BookMeta) VItemMeta.create(org.bukkit.Material.WRITTEN_BOOK);
        book.setTitle("Story");
        book.setAuthor("Alex");
        book.addPages(net.kyori.adventure.text.Component.text("one"), net.kyori.adventure.text.Component.text("two"));
        book.setGeneration(org.bukkit.inventory.meta.BookMeta.Generation.COPY_OF_COPY);
        var copy = book.clone();
        check(
                copy.getTitle().equals("Story")
                        && copy.getAuthor().equals("Alex")
                        && copy.getPageCount() == 2
                        && copy.getPage(2).equals("two")
                        && copy.getGeneration() == org.bukkit.inventory.meta.BookMeta.Generation.COPY_OF_COPY
                        && copy.equals(book),
                "written book meta");
        var writable = (org.bukkit.inventory.meta.WritableBookMeta) VItemMeta.create(org.bukkit.Material.WRITABLE_BOOK);
        writable.addPage("draft");
        check(
                writable.getPages().equals(java.util.List.of("draft"))
                        && !((org.bukkit.inventory.meta.BookMeta) writable).hasTitle(),
                "writable book meta");
        var bottle = (org.bukkit.inventory.meta.OminousBottleMeta) VItemMeta.create(org.bukkit.Material.OMINOUS_BOTTLE);
        bottle.setAmplifier(3);
        var stand = (com.destroystokyo.paper.inventory.meta.ArmorStandMeta)
                VItemMeta.create(org.bukkit.Material.ARMOR_STAND);
        stand.setSmall(true);
        var map = (org.bukkit.inventory.meta.MapMeta) VItemMeta.create(org.bukkit.Material.FILLED_MAP);
        map.setMapId(7);
        map.setScaling(true);
        var recipes =
                (org.bukkit.inventory.meta.KnowledgeBookMeta) VItemMeta.create(org.bukkit.Material.KNOWLEDGE_BOOK);
        recipes.addRecipe(org.bukkit.NamespacedKey.minecraft("stick"));
        var axolotl =
                (org.bukkit.inventory.meta.AxolotlBucketMeta) VItemMeta.create(org.bukkit.Material.AXOLOTL_BUCKET);
        axolotl.setVariant(org.bukkit.entity.Axolotl.Variant.BLUE);
        check(
                bottle.getAmplifier() == 3
                        && stand.isSmall()
                        && !stand.isMarker()
                        && map.getMapId() == 7
                        && map.isScaling()
                        && recipes.getRecipes().equals(java.util.List.of(org.bukkit.NamespacedKey.minecraft("stick")))
                        && axolotl.getVariant() == org.bukkit.entity.Axolotl.Variant.BLUE
                        && VItemMeta.create(org.bukkit.Material.SHIELD) instanceof org.bukkit.inventory.meta.ShieldMeta
                        && VItemMeta.create(org.bukkit.Material.SHIELD)
                                instanceof org.bukkit.inventory.meta.BlockStateMeta
                        && !(VItemMeta.create(org.bukkit.Material.WHITE_BANNER)
                                instanceof org.bukkit.inventory.meta.ShieldMeta),
                "item meta kinds over their components");
    }

    /** Armor trims, legacy potion data, Spigot's book pages, map views and mount inventories (#550). */
    static void itemMetasMore() throws ReflectiveOperationException {
        var armor = (org.bukkit.inventory.meta.ArmorMeta)
                Impl.of(VMetaKinds.VArmorMeta.class).getDeclaredConstructor().newInstance();
        // Trim entries come from the server's registries, which this test has not: the component as read.
        ((VItemMeta) armor)
                .tags()
                .put(
                        "minecraft:trim",
                        new java.util.LinkedHashMap<>(
                                java.util.Map.of("material", "minecraft:gold", "pattern", "minecraft:coast")));
        var trim = ((VItemMeta) armor).toComponents().get("minecraft:trim");
        check(
                armor.hasTrim()
                        && trim instanceof java.util.Map<?, ?> t
                        && "minecraft:gold".equals(t.get("material"))
                        && "minecraft:coast".equals(t.get("pattern")),
                "armor trim component");
        armor.setTrim(null);
        check(!armor.hasTrim(), "armor trim removed");

        var potion = (org.bukkit.inventory.meta.PotionMeta) VItemMeta.create(org.bukkit.Material.POTION);
        potion.setBasePotionData(new org.bukkit.potion.PotionData(org.bukkit.potion.PotionType.SWIFTNESS, true, false));
        // Reading the potion back needs the server's registries: the component as written.
        check(
                String.valueOf(((VItemMeta) potion).toComponents().get("minecraft:potion_contents"))
                        .contains("minecraft:long_swiftness"),
                "legacy potion data writes the long_ potion");

        var book = (org.bukkit.inventory.meta.BookMeta) VItemMeta.create(org.bukkit.Material.WRITTEN_BOOK);
        book.spigot()
                .setPages(new net.md_5.bungee.api.chat.BaseComponent[] {new net.md_5.bungee.api.chat.TextComponent("hi")
                });
        book.spigot().addPage(new net.md_5.bungee.api.chat.BaseComponent[] {
            new net.md_5.bungee.api.chat.TextComponent("there")
        });
        check(
                book.getPageCount() == 2
                        && book.getPage(2).equals("there")
                        && net.md_5.bungee.api.chat.BaseComponent.toPlainText(
                                        book.spigot().getPage(1))
                                .equals("hi"),
                "Spigot's book pages");

        var map = (org.bukkit.inventory.meta.MapMeta) VItemMeta.create(org.bukkit.Material.FILLED_MAP);
        check(!map.hasMapView() && map.getMapView() == null, "map without a view");
        map.setMapView(VMapView.of(9));
        check(
                map.hasMapView()
                        && map.getMapId() == 9
                        && map.getMapView().getId() == 9
                        && !map.getMapView().isVirtual(),
                "map view by id");

        var egg = (org.bukkit.inventory.meta.SpawnEggMeta) VItemMeta.create(org.bukkit.Material.PIG_SPAWN_EGG);
        try {
            egg.getSpawnedType();
            check(false, "spawn egg type as Paper");
        } catch (UnsupportedOperationException e) {
            check(e.getMessage().contains("item type"), "spawn egg type as Paper");
        }
        check(!((org.bukkit.inventory.meta.BlockDataMeta) egg).hasBlockData(), "block data meta without block state");
        check(
                org.bukkit.inventory.LlamaInventory.class.isAssignableFrom(
                                Impl.of(VMountInventory.VLlamaInventory.class))
                        && org.bukkit.inventory.HorseInventory.class.isAssignableFrom(
                                Impl.of(VMountInventory.VHorseInventory.class)),
                "mount inventories");
    }

    /** Paper's data component values over Vanilla's components (#529): built, written and read back. */
    static void dataComponents() {
        Impl.of(io.papermc.paper.datacomponent.item.OpenBukkitItemComponents.class);
        var food = io.papermc.paper.datacomponent.item.FoodProperties.food()
                .nutrition(4)
                .saturation(2.5f)
                .canAlwaysEat(true)
                .build();
        check(
                VMoreComponents.read(
                                        io.papermc.paper.datacomponent.item.FoodProperties.class,
                                        VMoreComponents.write(food))
                                .equals(food)
                        && food.toBuilder().nutrition(6).build().nutrition() == 6,
                "food component");
        var book = io.papermc.paper.datacomponent.item.WrittenBookContent.writtenBookContent("Title", "Alex")
                .addPage(net.kyori.adventure.text.Component.text("page"))
                .generation(1)
                .build();
        var back = (io.papermc.paper.datacomponent.item.WrittenBookContent) VMoreComponents.read(
                io.papermc.paper.datacomponent.item.WrittenBookContent.class, VMoreComponents.write(book));
        check(
                back.title().raw().equals("Title")
                        && back.author().equals("Alex")
                        && back.generation() == 1
                        && back.pages().getFirst().raw().equals(net.kyori.adventure.text.Component.text("page")),
                "written book component");
        var equip = io.papermc.paper.datacomponent.item.Equippable.equippable(org.bukkit.inventory.EquipmentSlot.HEAD)
                .assetId(net.kyori.adventure.key.Key.key("test:hat"))
                .build();
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> nbt = (java.util.Map<String, Object>) VMoreComponents.write(equip);
        check(
                nbt.get("slot").equals("head")
                        && nbt.get("asset_id").equals("test:hat")
                        && Boolean.TRUE.equals(nbt.get("swappable"))
                        && VMoreComponents.read(io.papermc.paper.datacomponent.item.Equippable.class, nbt)
                                .equals(equip),
                "equippable component");
        var weapon = io.papermc.paper.datacomponent.item.Weapon.weapon()
                .itemDamagePerAttack(2)
                .build();
        var cooldown = io.papermc.paper.datacomponent.item.UseCooldown.useCooldown(1.5f)
                .build();
        check(
                VMoreComponents.read(io.papermc.paper.datacomponent.item.Weapon.class, VMoreComponents.write(weapon))
                                .equals(weapon)
                        && VMoreComponents.read(
                                        io.papermc.paper.datacomponent.item.UseCooldown.class,
                                        VMoreComponents.write(cooldown))
                                .equals(cooldown),
                "weapon and cooldown components");
    }

    /** Paper's components for using items (#529): built through the bridges, written as Vanilla's and read back. */
    static void useComponents() {
        Impl.of(io.papermc.paper.datacomponent.item.OpenBukkitItemComponents.class);
        java.util.function.BiFunction<Class<?>, Object, Object> round =
                (c, v) -> VUseComponents.read(c, Snbt.parse(Snbt.write(VUseComponents.write(v))));
        var block = io.papermc.paper.registry.TypedKey.create(
                io.papermc.paper.registry.RegistryKey.BLOCK, net.kyori.adventure.key.Key.key("stone"));
        var tag = io.papermc.paper.registry.tag.TagKey.create(
                io.papermc.paper.registry.RegistryKey.DAMAGE_TYPE, "is_fire");
        var fire = new VUseComponents.TagSet<>(tag);
        var tool = io.papermc.paper.datacomponent.item.Tool.tool()
                .damagePerBlock(2)
                .defaultMiningSpeed(1.5f)
                .addRule(io.papermc.paper.datacomponent.item.Tool.rule(
                        io.papermc.paper.registry.set.RegistrySet.keySet(
                                io.papermc.paper.registry.RegistryKey.BLOCK, block),
                        8f,
                        net.kyori.adventure.util.TriState.TRUE))
                .build();
        check(round.apply(io.papermc.paper.datacomponent.item.Tool.class, tool).equals(tool), "tool component");
        var consumable = io.papermc.paper.datacomponent.item.Consumable.consumable()
                .consumeSeconds(0.8f)
                .animation(io.papermc.paper.datacomponent.item.consumable.ItemUseAnimation.DRINK)
                .addEffect(io.papermc.paper.datacomponent.item.consumable.ConsumeEffect.teleportRandomlyEffect(8))
                .addEffect(io.papermc.paper.datacomponent.item.consumable.ConsumeEffect.clearAllStatusEffects())
                .addEffect(io.papermc.paper.datacomponent.item.consumable.ConsumeEffect.playSoundConsumeEffect(
                        org.bukkit.Sound.ENTITY_CAT_AMBIENT))
                .build();
        @SuppressWarnings("unchecked")
        var nbt = (java.util.Map<String, Object>) VUseComponents.write(consumable);
        check(
                "drink".equals(nbt.get("animation"))
                        && round.apply(io.papermc.paper.datacomponent.item.Consumable.class, consumable)
                                .equals(consumable)
                        && consumable.toBuilder().consumeSeconds(2).build().consumeSeconds() == 2,
                "consumable component");
        var death = io.papermc.paper.datacomponent.item.DeathProtection.deathProtection(java.util.List.of(
                io.papermc.paper.datacomponent.item.consumable.ConsumeEffect.clearAllStatusEffects()));
        check(
                round.apply(io.papermc.paper.datacomponent.item.DeathProtection.class, death)
                        .equals(death),
                "death protection component");
        var blocking = io.papermc.paper.datacomponent.item.BlocksAttacks.blocksAttacks()
                .blockDelaySeconds(0.25f)
                .addDamageReduction(io.papermc.paper.datacomponent.item.blocksattacks.DamageReduction.damageReduction()
                        .base(1)
                        .factor(0.5f)
                        .build())
                .itemDamage(io.papermc.paper.datacomponent.item.blocksattacks.ItemDamageFunction.itemDamageFunction()
                        .threshold(3)
                        .base(1)
                        .factor(1)
                        .build())
                .bypassedBy(fire)
                .blockSound(org.bukkit.Sound.ITEM_SHIELD_BLOCK)
                .build();
        @SuppressWarnings("unchecked")
        var blockingNbt = (java.util.Map<String, Object>) VUseComponents.write(blocking);
        check(
                "#minecraft:is_fire".equals(blockingNbt.get("bypassed_by"))
                        && round.apply(io.papermc.paper.datacomponent.item.BlocksAttacks.class, blocking)
                                .equals(blocking)
                        && blocking.itemDamage().damageToApply(2) == 0
                        && blocking.itemDamage().damageToApply(4.5f) == 5,
                "blocks attacks component");
        var kinetic = io.papermc.paper.datacomponent.item.KineticWeapon.kineticWeapon()
                .delayTicks(5)
                .damageConditions(io.papermc.paper.datacomponent.item.KineticWeapon.condition(20, 0.5f, 0.1f))
                .damageMultiplier(1.5f)
                .build();
        var piercing = io.papermc.paper.datacomponent.item.PiercingWeapon.piercingWeapon()
                .dismounts(true)
                .build();
        var range = io.papermc.paper.datacomponent.item.AttackRange.attackRange()
                .maxReach(4)
                .build();
        var swing = io.papermc.paper.datacomponent.item.SwingAnimation.swingAnimation()
                .type(io.papermc.paper.datacomponent.item.SwingAnimation.Animation.STAB)
                .duration(10)
                .build();
        var use = io.papermc.paper.datacomponent.item.UseEffects.useEffects()
                .canSprint(true)
                .speedMultiplier(0.5f)
                .build();
        check(
                round.apply(io.papermc.paper.datacomponent.item.KineticWeapon.class, kinetic)
                                .equals(kinetic)
                        && round.apply(io.papermc.paper.datacomponent.item.PiercingWeapon.class, piercing)
                                .equals(piercing)
                        && round.apply(io.papermc.paper.datacomponent.item.AttackRange.class, range)
                                .equals(range)
                        && round.apply(io.papermc.paper.datacomponent.item.SwingAnimation.class, swing)
                                .equals(swing)
                        && round.apply(io.papermc.paper.datacomponent.item.UseEffects.class, use)
                                .equals(use),
                "weapon components");
        useComponentsMore(round, block, fire);
    }

    /** Number, set, sign, predicate and profile components (the rest of {@link #useComponents}). */
    private static void useComponentsMore(
            java.util.function.BiFunction<Class<?>, Object, Object> round,
            io.papermc.paper.registry.TypedKey<org.bukkit.block.BlockType> block,
            VUseComponents.TagSet<org.bukkit.damage.DamageType> fire) {
        var resistant = io.papermc.paper.datacomponent.item.DamageResistant.damageResistant(fire);
        var enchantable = io.papermc.paper.datacomponent.item.Enchantable.enchantable(15);
        var visibility = io.papermc.paper.datacomponent.item.MobVisibility.mobVisibility(
                io.papermc.paper.registry.set.RegistrySet.keySet(
                        io.papermc.paper.registry.RegistryKey.ENTITY_TYPE,
                        io.papermc.paper.registry.TypedKey.create(
                                io.papermc.paper.registry.RegistryKey.ENTITY_TYPE,
                                net.kyori.adventure.key.Key.key("zombie"))),
                0.5f);
        check(
                round.apply(io.papermc.paper.datacomponent.item.DamageResistant.class, resistant)
                                .equals(resistant)
                        && round.apply(io.papermc.paper.datacomponent.item.Enchantable.class, enchantable)
                                .equals(enchantable)
                        && round.apply(io.papermc.paper.datacomponent.item.MobVisibility.class, visibility)
                                .equals(visibility)
                        && round.apply(
                                        io.papermc.paper.datacomponent.item.VillagerFood.class,
                                        io.papermc.paper.datacomponent.item.VillagerFood.villagerFood(4))
                                .equals(io.papermc.paper.datacomponent.item.VillagerFood.villagerFood(4))
                        && round.apply(
                                        io.papermc.paper.datacomponent.item.MapId.class,
                                        io.papermc.paper.datacomponent.item.MapId.mapId(7))
                                .equals(io.papermc.paper.datacomponent.item.MapId.mapId(7)),
                "number and set components");
        var sign = io.papermc.paper.datacomponent.item.SignText.signText()
                .line(1, net.kyori.adventure.text.Component.text("Hi"))
                .color(org.bukkit.DyeColor.RED)
                .hasGlowingText(true)
                .build();
        check(
                round.apply(io.papermc.paper.datacomponent.item.SignText.class, sign)
                                .equals(sign)
                        && sign.lines().get(1).equals(net.kyori.adventure.text.Component.text("Hi")),
                "sign text component");
        var predicate = io.papermc.paper.datacomponent.item.ItemAdventurePredicate.itemAdventurePredicate()
                .addPredicate(io.papermc.paper.block.BlockPredicate.predicate()
                        .blocks(io.papermc.paper.registry.set.RegistrySet.keySet(
                                io.papermc.paper.registry.RegistryKey.BLOCK, block))
                        .build())
                .build();
        var predicateBack = (io.papermc.paper.datacomponent.item.ItemAdventurePredicate)
                round.apply(io.papermc.paper.datacomponent.item.ItemAdventurePredicate.class, predicate);
        check(predicateBack.predicates().getFirst().blocks().contains(block), "adventure predicate component");
        var skin = io.papermc.paper.datacomponent.item.ResolvableProfile.resolvableProfile()
                .name("Alex")
                .skinPatch(p -> p.body(net.kyori.adventure.key.Key.key("entity/player/wide/alex"))
                        .model(org.bukkit.profile.PlayerTextures.SkinModel.SLIM))
                .build();
        var skinBack = (io.papermc.paper.datacomponent.item.ResolvableProfile) VComponents.read(
                "minecraft:profile", Snbt.parse(Snbt.write(VComponents.write("minecraft:profile", skin))));
        check(
                skinBack.skinPatch().model() == org.bukkit.profile.PlayerTextures.SkinModel.SLIM
                        && skinBack.skinPatch().body().asString().equals("minecraft:entity/player/wide/alex"),
                "profile skin patch");
        var byName = VProfile.create(null, "ProfileTest");
        check(
                byName.completeFromCache(false, false)
                        && byName.getId()
                                .equals(java.util.UUID.nameUUIDFromBytes(
                                        "OfflinePlayer:ProfileTest".getBytes(java.nio.charset.StandardCharsets.UTF_8))),
                "profile completes from the cache (offline UUID)");
        check(
                io.papermc.paper.datacomponent.item.attribute.AttributeModifierDisplay.hidden()
                        == VUseComponents.Display.HIDDEN,
                "attribute modifier display bridge");
    }

    private static void clearedFields(VWorld world) {
        var here = new org.bukkit.Location(world, 1, 2, 3);
        var arrow = world.createEntity(here, org.bukkit.entity.Arrow.class);
        var cloud = world.createEntity(here, org.bukkit.entity.AreaEffectCloud.class);
        var creeper = world.createEntity(here, org.bukkit.entity.Creeper.class);
        try {
            VEntityKinds.merge(
                    arrow,
                    Snbt.compound(
                            "{item:{components:{'minecraft:potion_contents':{potion:'minecraft:water',custom_color:42,custom_name:'test'}}}}"));
            arrow.setColor(null);
            check(
                    arrow.getColor() == null
                            && Snbt.write(VEntityKinds.nbt(arrow)).contains("minecraft:water"),
                    "clear arrow color only");
            arrow.setBasePotionType(null);
            String data = Snbt.write(VEntityKinds.nbt(arrow));
            check(!data.contains("minecraft:water") && data.contains("custom_name"), "clear arrow potion only");
            VEntityKinds.merge(cloud, java.util.Map.of("potion_contents", "minecraft:water"));
            cloud.setBasePotionType(null);
            check(!VEntityKinds.nbt(cloud).containsKey("potion_contents"), "clear short potion");
            cloud.setColor(org.bukkit.Color.BLUE);
            cloud.setColor(null);
            check(!Snbt.write(VEntityKinds.nbt(cloud)).contains("custom_color"), "clear cloud color");
            creeper.ignite(arrow);
            check(creeper.getIgniter() == arrow && creeper.isIgnited(), "creeper ignition source");
            creeper.setIgnited(false);
            check(creeper.getIgniter() == null && !creeper.isIgnited(), "clear ignition source");
        } finally {
            VWorldGaps.Unspawned.release(arrow);
            VWorldGaps.Unspawned.release(cloud);
            VWorldGaps.Unspawned.release(creeper);
        }
    }

    /**
     * Entity, living entity and player members of #529 that need no server: brain memories and
     * entity data as Vanilla saves them, and a player's input keys.
     */
    static void entityMore(VWorld world) {
        SelfTestPortals.run(world);
        SelfTestSmallThings.run();
        VPlayer distant = VPlayer.create(world, UUID.randomUUID(), "Distant");
        check(
                SelfTest.refuses(distant::getViewDistance, IllegalStateException.class)
                        && SelfTest.refuses(distant::getSimulationDistance, IllegalStateException.class)
                        && SelfTest.refuses(distant::getHealth, IllegalStateException.class)
                        && SelfTest.refuses(() -> distant.giveExpLevels(1), IllegalStateException.class)
                        && SelfTest.refuses(distant::getCurrentInput, IllegalStateException.class)
                        && SelfTest.refuses(distant::getPotentialRespawnLocation, IllegalStateException.class)
                        && !distant.teleport(new org.bukkit.Location(world, 1, 2, 3))
                        && !distant.teleportAsync(new org.bukkit.Location(world, 1, 2, 3))
                                .getNow(true),
                "an inactive player has no live properties and cannot receive levels or teleport");
        var turned = io.papermc.paper.entity.TeleportFlag.Relative.VELOCITY_ROTATION;
        var kept = io.papermc.paper.entity.TeleportFlag.Relative.VELOCITY_X;
        var state = io.papermc.paper.entity.TeleportFlag.EntityState.RETAIN_PASSENGERS;
        check(
                Teleports.bits() == 0
                        && Teleports.bits(state) == 0
                        && Teleports.bits(turned, state, kept) == (256 | 32)
                        && Teleports.relatives(256 | 32).equals(java.util.Set.of(turned, kept)),
                "a teleport's velocity flags are the host's");
        check(
                VWorld.typeOf(org.bukkit.entity.Minecart.class) == org.bukkit.entity.EntityType.MINECART
                        && VWorld.typeOf(org.bukkit.entity.AbstractHorse.class) == org.bukkit.entity.EntityType.HORSE
                        && VWorld.typeOf(org.bukkit.entity.ThrownPotion.class)
                                == org.bukkit.entity.EntityType.SPLASH_POTION
                        && VWorld.typeOf(org.bukkit.entity.minecart.StorageMinecart.class)
                                == org.bukkit.entity.EntityType.CHEST_MINECART,
                "a class several entity types share spawns Paper's type");
        clearedFields(world);
        // #588: an entity created outside the world keeps its data in the layer until it is added.
        var created = world.createEntity(new org.bukkit.Location(world, 1, 2, 3), org.bukkit.entity.Zombie.class);
        check(
                !created.isInWorld()
                        && !created.isValid()
                        && created.getOrigin() == null
                        // as Paper, which gives the reason with the spawn
                        && created.getEntitySpawnReason() == null
                        && java.util.List.of(1.0, 2.0, 3.0)
                                .equals(VEntityKinds.nbt(created).get("Pos")),
                "createEntity: outside the world, its data in the layer: " + VEntityKinds.nbt(created));
        UUID id = UUID.randomUUID();
        java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
        VEntityKinds.DETACHED.put(id, data);
        try {
            var villager =
                    (org.bukkit.entity.Villager) VEntity.create(world, id, org.bukkit.entity.EntityType.VILLAGER);
            villager.setMemory(org.bukkit.entity.memory.MemoryKey.LAST_SLEPT, 1200L);
            villager.setMemory(org.bukkit.entity.memory.MemoryKey.GOLEM_DETECTED_RECENTLY, true);
            check(
                    Snbt.write(data)
                                    .equals("{Brain:{memories:{\"minecraft:last_slept\":{value:1200L},"
                                            + "\"minecraft:golem_detected_recently\":{value:1b}}}}")
                            && villager.getMemory(org.bukkit.entity.memory.MemoryKey.LAST_SLEPT) == 1200L
                            && villager.getMemory(org.bukkit.entity.memory.MemoryKey.GOLEM_DETECTED_RECENTLY)
                            && villager.getMemory(org.bukkit.entity.memory.MemoryKey.HOME) == null,
                    "brain memories as Vanilla saves them: " + Snbt.write(data));
            villager.setMemory(org.bukkit.entity.memory.MemoryKey.LAST_SLEPT, null);
            check(
                    villager.getMemory(org.bukkit.entity.memory.MemoryKey.LAST_SLEPT) == null
                            && villager.getMemory(org.bukkit.entity.memory.MemoryKey.GOLEM_DETECTED_RECENTLY),
                    "clear one memory");
            villager.setNoDamageTicks(7);
            villager.setInvulnerableTime(3);
            check(
                    villager.getNoDamageTicks() == 7 && villager.getInvulnerableTime() == 3,
                    "no damage ticks apart from the invulnerable time, as Paper");
            check(
                    villager.getAsString().startsWith("{Brain:")
                            && villager.getAsString().contains(",id:\"minecraft:villager\",")
                            && !villager.getAsString().contains("UUID")
                            && villager.createSnapshot().getEntityType() == org.bukkit.entity.EntityType.VILLAGER,
                    "entity as a summon string (sorted keys, as Paper): " + villager.getAsString());
        } finally {
            VEntityKinds.DETACHED.remove(id);
        }
        var zombie = (org.bukkit.entity.Zombie)
                VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.ZOMBIE);
        var pathfinder = zombie.getPathfinder();
        check(
                pathfinder.getEntity() == zombie && Layer.server.getMobGoals() == VMobGoals.INSTANCE,
                "mob pathfinder and mob goals");
        try {
            pathfinder.findPath(new org.bukkit.Location(world, 0, 64, 0));
            throw new AssertionError("A path query for an unavailable mob must fail");
        } catch (IllegalStateException | UnsupportedOperationException expected) {
            // An unavailable mob (here: no server) is distinct from a successful search without a path.
        }
        var input = new VPlayerMore.Input(
                org.openbukkit.abi.SoulPlayers.INPUT_KEY_FORWARD | org.openbukkit.abi.SoulPlayers.INPUT_KEY_SHIFT);
        check(input.isForward() && input.isSneak() && !input.isJump() && !input.isBackward(), "player input keys");
    }

    /**
     * API calls that threw on Soulshale where Paper answers (#683) and the player inventory's
     * body and saddle slots (#685), as far as they need no server.
     */
    static void unsupported683(VWorld world) {
        Player player = VPlayer.create(world, UUID.randomUUID(), "Steve");
        check(player.getInventory().getSize() == 43, "player inventory has Paper's 43 slots (body 41, saddle 42)");
        var zombie = (org.bukkit.entity.Zombie)
                VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.ZOMBIE);
        var pig = VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.PIG);
        var item = VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.ITEM);
        var bolt = VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.LIGHTNING_BOLT);
        check(
                zombie.soundSource() == net.kyori.adventure.sound.Sound.Source.HOSTILE
                        && pig.soundSource() == net.kyori.adventure.sound.Sound.Source.NEUTRAL
                        && item.soundSource() == net.kyori.adventure.sound.Sound.Source.AMBIENT
                        && bolt.soundSource() == net.kyori.adventure.sound.Sound.Source.WEATHER
                        && player.soundSource() == net.kyori.adventure.sound.Sound.Source.PLAYER,
                "entity sound sources");
        check(
                !zombie.canBreed()
                        && !zombie.getAgeLock()
                        && zombie.getVillagerProfession() == null
                        && item.getWeapon() == null,
                "zombie Ageable members and a non-living entity's weapon");
        UUID id = UUID.randomUUID();
        java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("DeathLootTable", "minecraft:entities/pig");
        VEntityKinds.DETACHED.put(id, data);
        try {
            var cow = (org.bukkit.entity.Cow) VEntity.create(world, id, org.bukkit.entity.EntityType.COW);
            cow.setSeed(9L);
            cow.setLootTable(null);
            check(
                    cow.getSeed() == 9L && Byte.valueOf((byte) 0).equals(data.get("DeathLootTable")),
                    "mob loot table seed, cleared table as Vanilla reads none: " + data);
        } finally {
            VEntityKinds.DETACHED.remove(id);
        }
        var links = (VServerLinks) Layer.server.getServerLinks();
        var bug = links.addLink(org.bukkit.ServerLinks.Type.REPORT_BUG, java.net.URI.create("https://example.org/bug"));
        links.setLink(org.bukkit.ServerLinks.Type.REPORT_BUG, java.net.URI.create("https://example.org/bugs"));
        var own = links.addLink(
                net.kyori.adventure.text.Component.text("Map"), java.net.URI.create("https://example.org/map"));
        check(
                links.getLinks().size() == 2
                        && !links.removeLink(bug)
                        && links.copy().getLinks().size() == 2
                        && links.getLink(org.bukkit.ServerLinks.Type.REPORT_BUG)
                                .getUrl()
                                .toString()
                                .endsWith("/bugs")
                        && links.removeLink(own)
                        && links.removeLink(links.getLink(org.bukkit.ServerLinks.Type.REPORT_BUG))
                        && links.getLinks().isEmpty(),
                "server links");
        var meta = VItemMeta.create(org.bukkit.Material.WRITTEN_BOOK);
        meta.setCanDestroy(java.util.EnumSet.of(org.bukkit.Material.STONE));
        boolean stone = meta.getCanDestroy().equals(java.util.Set.of(org.bukkit.Material.STONE))
                && meta.getDestroyableKeys().equals(java.util.Set.of(org.bukkit.NamespacedKey.minecraft("stone")))
                && meta.tags().get("minecraft:can_break") instanceof java.util.Map<?, ?> m
                && "minecraft:stone".equals(m.get("blocks"));
        meta.setPlaceableKeys(java.util.List.of(new com.destroystokyo.paper.NamespacedTag("minecraft", "logs")));
        meta.setCanDestroy(java.util.Set.of());
        check(
                stone
                        && meta.hasPlaceableKeys()
                        && meta.getCanPlaceOn().isEmpty()
                        && !meta.hasDestroyableKeys()
                        && meta.tags().get("minecraft:can_place_on") instanceof java.util.Map<?, ?> p
                        && "#minecraft:logs".equals(p.get("blocks")),
                "adventure predicates as Bukkit's block lists");
        meta.setDamageResistantTypes(io.papermc.paper.registry.set.RegistrySet.keySet(
                io.papermc.paper.registry.RegistryKey.DAMAGE_TYPE,
                io.papermc.paper.registry.TypedKey.create(
                        io.papermc.paper.registry.RegistryKey.DAMAGE_TYPE,
                        net.kyori.adventure.key.Key.key("minecraft:fall"))));
        check(
                meta.getDamageResistantTypes().values().size() == 1
                        && meta.tags().get("minecraft:damage_resistant") instanceof java.util.Map<?, ?> d
                        && "minecraft:fall".equals(d.get("types")),
                "damage resistant types");
        var console = Layer.server.getConsoleSender();
        boolean opChange;
        try {
            console.setOp(false);
            opChange = true;
        } catch (UnsupportedOperationException e) {
            opChange = false;
        }
        check(
                console.hasPermission("any.node") && !console.isPermissionSet("any.node") && !opChange,
                "console permissions are an operator's PermissibleBase");
        var offline = Layer.server.getOfflinePlayer(UUID.randomUUID());
        boolean typed = false;
        boolean amount = false;
        try {
            offline.decrementStatistic(org.bukkit.Statistic.MINE_BLOCK);
        } catch (IllegalArgumentException e) {
            typed = true;
        }
        try {
            offline.incrementStatistic(org.bukkit.Statistic.JUMP, 0);
        } catch (IllegalArgumentException e) {
            amount = true;
        }
        check(typed && amount, "offline player statistics check their arguments as Paper");
    }

    /** The remaining Paper methods of #692: what the layer answers itself, and that the rest reaches the server. */
    @SuppressWarnings("deprecation")
    static void unsupported692(VWorld world) throws java.io.IOException {
        Player player = VPlayer.create(world, UUID.randomUUID(), "Steve");
        Player other = VPlayer.create(world, UUID.randomUUID(), "Alex");
        var zombie = (org.bukkit.entity.Zombie)
                VEntity.create(world, UUID.randomUUID(), org.bukkit.entity.EntityType.ZOMBIE);
        // The deprecated item tag container is a view of the persistent data container.
        var meta = VItemMeta.create(org.bukkit.Material.WRITTEN_BOOK);
        var tags = meta.getCustomTagContainer();
        var key = new org.bukkit.NamespacedKey("test", "level");
        var nestedKey = new org.bukkit.NamespacedKey("test", "nested");
        tags.setCustomTag(key, org.bukkit.inventory.meta.tags.ItemTagType.INTEGER, 7);
        var nested = tags.getAdapterContext().newTagContainer();
        nested.setCustomTag(key, org.bukkit.inventory.meta.tags.ItemTagType.STRING, "x");
        tags.setCustomTag(nestedKey, org.bukkit.inventory.meta.tags.ItemTagType.TAG_CONTAINER, nested);
        var back = tags.getCustomTag(nestedKey, org.bukkit.inventory.meta.tags.ItemTagType.TAG_CONTAINER);
        check(
                Integer.valueOf(7)
                                .equals(meta.getPersistentDataContainer()
                                        .get(key, org.bukkit.persistence.PersistentDataType.INTEGER))
                        && tags.hasCustomTag(key, org.bukkit.inventory.meta.tags.ItemTagType.INTEGER)
                        && !tags.hasCustomTag(key, org.bukkit.inventory.meta.tags.ItemTagType.STRING)
                        && back != null
                        && "x".equals(back.getCustomTag(key, org.bukkit.inventory.meta.tags.ItemTagType.STRING))
                        && meta.getPersistentDataContainer()
                                .has(nestedKey, org.bukkit.persistence.PersistentDataType.TAG_CONTAINER),
                "item tag container over the persistent data container");
        tags.removeCustomTag(key);
        tags.removeCustomTag(nestedKey);
        check(tags.isEmpty() && meta.getPersistentDataContainer().isEmpty(), "item tag container removes");
        // A plugin's permission manager in place of the server's.
        var pm = Layer.server.getPluginManager();
        var fixed = new org.bukkit.permissions.Permission("test.fixed");
        var manager = (io.papermc.paper.plugin.PermissionManager) java.lang.reflect.Proxy.newProxyInstance(
                SelfTest.class.getClassLoader(),
                new Class<?>[] {io.papermc.paper.plugin.PermissionManager.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getPermission" -> fixed;
                    case "hashCode" -> 1;
                    case "equals" -> proxy == args[0];
                    default -> null;
                });
        pm.overridePermissionManager(null, manager);
        boolean overridden = pm.getPermission("any.thing") == fixed;
        pm.overridePermissionManager(null, null);
        check(overridden && pm.getPermission("any.thing") == null, "overridePermissionManager and its reset");
        // Argument checks Paper makes before anything happens.
        check(
                SelfTest.refuses(() -> world.getHighestBlockYAt(0, 0, null), NullPointerException.class)
                        && SelfTest.refuses(
                                () -> Layer.server.craftItemResult(new org.bukkit.inventory.ItemStack[8], world),
                                IllegalArgumentException.class)
                        && SelfTest.refuses(
                                () -> Layer.server.getCraftingRecipe(new org.bukkit.inventory.ItemStack[4], world),
                                IllegalArgumentException.class)
                        && SelfTest.refuses(() -> Layer.server.setMaxPlayers(-1), IllegalArgumentException.class)
                        && SelfTest.refuses(
                                () -> player.openInventory(other.getOpenInventory()), IllegalArgumentException.class)
                        && SelfTest.refuses(
                                () -> ((VPlayer) player).startRiptideAttack(0, 1, null), IllegalArgumentException.class)
                        && SelfTest.refuses(
                                () -> player.openSign(null, org.bukkit.block.sign.Side.FRONT),
                                IllegalArgumentException.class)
                        && SelfTest.refuses(() -> player.listPlayer(null), NullPointerException.class),
                "#692 argument checks");
        player.openInventory((org.bukkit.inventory.InventoryView) null);
        check(
                !Layer.server.isTickingWorlds()
                        && world.getListeningPluginChannels().isEmpty(),
                "ticking worlds and channels");
        // Combat entries and fall locations.
        var source = new VBridge.VDamageSource(
                org.bukkit.damage.DamageType.FALL, null, null, null, net.kyori.adventure.pointer.Pointers.empty());
        var entry = VEntityCombat.create(source, 3f, io.papermc.paper.world.damagesource.FallLocationType.LADDER, 4f);
        check(
                entry.getDamageSource() == source
                        && entry.getDamage() == 3f
                        && entry.getFallDistance() == 4f
                        && VEntityCombat.fall("ladder") == io.papermc.paper.world.damagesource.FallLocationType.LADDER
                        && VEntityCombat.fall("unknown") == null,
                "combat entries");
        // Offline statistics in the player's statistics file.
        UUID id = UUID.randomUUID();
        var offline = Layer.server.getOfflinePlayer(id);
        java.nio.file.Path file = Layer.server
                .getLevelDirectory()
                .resolve("players")
                .resolve("stats")
                .resolve(id + ".json");
        offline.setStatistic(org.bukkit.Statistic.JUMP, 5);
        offline.incrementStatistic(org.bukkit.Statistic.JUMP, 2);
        offline.incrementStatistic(org.bukkit.Statistic.DEATHS);
        offline.decrementStatistic(org.bukkit.Statistic.DEATHS);
        boolean belowZero = SelfTest.refuses(
                () -> offline.decrementStatistic(org.bukkit.Statistic.DEATHS), IllegalArgumentException.class);
        String json = java.nio.file.Files.readString(file);
        check(
                belowZero
                        && offline.getStatistic(org.bukkit.Statistic.JUMP) == 7
                        && offline.getStatistic(org.bukkit.Statistic.DEATHS) == 0
                        && offline.getStatistic(org.bukkit.Statistic.LEAVE_GAME) == 0
                        && json.contains("\"minecraft:custom\":{\"minecraft:jump\":7,\"minecraft:deaths\":0}"),
                "offline statistics file: " + json);
        java.nio.file.Files.delete(file);
        check(
                SelfTest.refuses(() -> Layer.server.setRespawnWorld(world), IllegalStateException.class),
                "setRespawnWorld rejects a world that is not loaded");
        // What needs the server's newer interface versions reaches them.
        java.util.Map<String, Runnable> calls = new java.util.LinkedHashMap<>();
        calls.put("isVoidDamageEnabled", world::isVoidDamageEnabled);
        calls.put("getTileEntityCount", world::getTileEntityCount);
        calls.put("findLightningRod", () -> world.findLightningRod(new org.bukkit.Location(world, 0, 64, 0)));
        calls.put("world PDC", () -> world.getPersistentDataContainer().isEmpty());
        calls.put("getCombatTracker", () -> player.getCombatTracker().isInCombat());
        calls.put("getFrictionState", zombie::getFrictionState);
        calls.put("getPossibleExperienceReward", zombie::getPossibleExperienceReward);
        calls.put("isInDaylight", zombie::isInDaylight);
        calls.put("setMaxPlayers", () -> Layer.server.setMaxPlayers(30));
        calls.put("setPauseWhenEmptyTime", () -> Layer.server.setPauseWhenEmptyTime(60));
        calls.put("updateResources", Layer.server::updateResources);
        calls.put("craftItemResult", () -> Layer.server.craftItemResult(new org.bukkit.inventory.ItemStack[9], world));
        calls.put("setWardenWarningLevel", () -> player.setWardenWarningLevel(1));
        calls.put("setEnchantmentSeed", () -> player.setEnchantmentSeed(1));
        calls.put("getSentChunkKeys", player::getSentChunkKeys);
        Layer.server.players.put(player.getUniqueId(), (VPlayer) player);
        try {
            calls.forEach((name, call) -> check(SelfTest.wired(call), name + " reaches the server"));
            check(player.getVirtualHost() == null, "no virtual host from an older server");
        } finally {
            Layer.server.players.remove(player.getUniqueId(), player);
        }
        check(
                SelfTest.refuses(() -> Layer.server.setRespawnWorld(world), IllegalStateException.class),
                "setRespawnWorld rejects an unloaded world");
        var worlds = Layer.server.worlds;
        try {
            Layer.server.worlds = java.util.List.of(world);
            Layer.server.setRespawnWorld(world);
            throw new AssertionError("setRespawnWorld succeeded without a server");
        } catch (UnsupportedOperationException e) {
            check(e.getMessage().contains("worlds.spawn"), "setRespawnWorld reads the loaded world's spawn");
        } finally {
            Layer.server.worlds = worlds;
        }
    }

    /** Particles and level events as Vanilla takes them (#529). */
    static void worldEffects() {
        String dust = VParticles.text(
                org.bukkit.Particle.DUST, new org.bukkit.Particle.DustOptions(org.bukkit.Color.RED, 1.5f));
        check(
                dust.startsWith("minecraft:dust{") && dust.contains("color:16711680") && dust.contains("scale:1.5"),
                "dust particle: " + dust);
        String trail = VParticles.text(
                org.bukkit.Particle.TRAIL,
                new org.bukkit.Particle.Trail(new org.bukkit.Location(null, 1, 2, 3), org.bukkit.Color.BLUE, 20));
        check(trail.contains("duration:20") && trail.contains("color:255"), "trail particle: " + trail);
        check(VParticles.text(org.bukkit.Particle.FLAME, null).equals("minecraft:flame"), "plain particle");
        boolean missing = false;
        try {
            VParticles.text(org.bukkit.Particle.DUST, null);
        } catch (IllegalArgumentException e) {
            missing = true;
        }
        check(missing, "particle without its data is refused");
        check(
                VParticles.effectData(org.bukkit.Effect.SMOKE, org.bukkit.block.BlockFace.WEST) == 4
                        && VParticles.effectData(org.bukkit.Effect.BONE_MEAL_USE, 15) == 15,
                "level event data");
    }
}
