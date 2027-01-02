// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.probe;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Husk;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent.DamageModifier;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * Scenario queries of scripts/scenario-test.sh, the same on Paper and on Soulshale: the console
 * command {@code ssprobe <id> <query> <args...>} appends one JSON line {@code {"id", "result"}}
 * to {@code out.jsonl} in the probe's data folder. Queries: {@code player <name>},
 * {@code thread_pos <name>} (getLocation on a plugin's thread), {@code async_stat <name>} and
 * {@code async_stat_result <name>} (getStatistic on a thread of its own), {@code perm <name> <node>},
 * {@code blocks <world> <x1 y1 z1> <x2 y2 z2>}, {@code entities <world> <x y z> <radius>},
 * {@code bal <name>} (Vault), {@code papi <name> <text>} (PlaceholderAPI), {@code worlds},
 * {@code generated <world> <cx1 cz1> <cx2 cz2>} (generated chunks), the structure searches of
 * {@link LocateProbe} ({@code locate_mode}, {@code locate_seen}, {@code locate}), the arrow
 * pickups of {@link ArrowProbe} ({@code arrows_mode}, {@code arrows_seen}), the drops and picks of
 * {@link DropPickProbe} ({@code drops_mode}, {@code drops_seen}, {@code picks_mode}, {@code
 * picks_seen}, {@code held}, {@code item_types}), the vehicle events of
 * {@link VehicleProbe} ({@code vehicles_mode}, {@code vehicles_seen}, {@code vehicles_spawn}), the
 * visibility reads of {@link VisibilityProbe} ({@code visibility <viewer>}, {@code visibility_result}),
 * the voice clients of {@link VoiceProbe} ({@code voice <seconds> <names...>}, {@code voice_result},
 * {@code voice_heard})
 * and its packet thread's reads while a listener holds the world's tick ({@code voice_stalled <ms>},
 * {@code voice_stalled_result}).
 */
final class ScenarioProbe implements CommandExecutor {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private final ProbePlugin plugin;
    private InteractionDrops interactionDrops;
    private GameModeProbe gameMode;
    private VisibilityProbe visibility;
    private VoiceProbe voice;
    private volatile String asyncItem;
    private DeathAttributes deathAttributes;
    private BotProbe bot;
    private InteractionProbe interaction;
    private PlayerInventory previousInventory;
    private ItemStack previousStack;
    private volatile List<Object> inventoryResult;
    private volatile List<Boolean> oldReads;

    ScenarioProbe(ProbePlugin plugin) {
        this.plugin = plugin;
    }

    private static final class HuskDamage implements Listener {
        private final List<Double> values = new ArrayList<>();
        private Husk husk;

        List<Double> run(ProbePlugin plugin, Player player) {
            husk = player.getWorld().spawn(player.getLocation(), Husk.class, false, null);
            try {
                Bukkit.getPluginManager().registerEvents(this, plugin);
                husk.damage(1, player);
                values.add(round(husk.getHealth()));
                return values;
            } finally {
                HandlerList.unregisterAll(this);
                husk.remove();
            }
        }

        @EventHandler
        @SuppressWarnings("removal")
        public void onDamage(EntityDamageByEntityEvent event) {
            if (event.getEntity().getUniqueId().equals(husk.getUniqueId())) {
                values.add(round(event.getFinalDamage()));
                event.setDamage(3);
                values.add(event.getDamage());
                values.add(round(event.getDamage(DamageModifier.ARMOR)));
                values.add(round(event.getFinalDamage()));
            }
        }
    }

    private static final class DeathAttributes implements Listener {
        private volatile List<Number> result = List.of();
        /** A dying merchant's offer count and a dying ageable's age lock, by entity type (a block logger's reads). */
        private final java.util.Map<String, Object> reads = new java.util.concurrent.ConcurrentSkipListMap<>();

        @EventHandler
        public void onDeath(EntityDeathEvent event) {
            if (event.getEntity() instanceof org.bukkit.entity.Pig pig) {
                var health = pig.getAttribute(Attribute.MAX_HEALTH);
                result = List.of(
                        health.getBaseValue(),
                        health.getValue(),
                        health.getModifiers().size());
            }
            String type = event.getEntity().getType().getKey().getKey();
            if (event.getEntity() instanceof org.bukkit.entity.AbstractVillager merchant) {
                reads.put(type, merchant.getRecipes().size());
            } else if (event.getEntity() instanceof org.bukkit.entity.Ageable ageable) {
                reads.put(type, ageable.getAgeLock());
            }
        }
    }

    /** Where a respawning player is while {@code PlayerRespawnEvent} runs: Paper's dead player. */
    private static final class RespawnWorld implements Listener {
        private volatile String result;

        @EventHandler
        public void onRespawn(org.bukkit.event.player.PlayerRespawnEvent event) {
            Player player = event.getPlayer();
            result = player.getWorld().getEnvironment() + "/"
                    + player.getLocation().getWorld().getEnvironment() + "/"
                    + event.getRespawnLocation().getWorld().getEnvironment();
        }
    }

    private RespawnWorld respawnWorld;
    private GoneEquipmentProbe goneEquipment;
    private MobInventoryProbe mobInventories;

    private String listen(Listener listener) {
        Bukkit.getPluginManager().registerEvents(listener, plugin);
        return "started";
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof ConsoleCommandSender) || args.length < 2) {
            return false;
        }
        String[] rest = Arrays.copyOfRange(args, 2, args.length);
        Object result;
        try {
            result = args[1].startsWith("voice")
                    ? voice(args[1], rest)
                    : args[1].startsWith("player_data") ? PlayerDataProbe.query(args[1], rest) : query(args[1], rest);
        } catch (RuntimeException | ReflectiveOperationException e) {
            result = Map.of("error", String.valueOf(e));
        }
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("id", args[0]);
        line.put("result", result);
        try {
            Files.createDirectories(plugin.getDataFolder().toPath());
            Files.writeString(
                    plugin.getDataFolder().toPath().resolve("out.jsonl"),
                    json(line) + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            plugin.getLogger().severe("cannot write out.jsonl: " + e);
        }
        return true;
    }

    private Object query(String kind, String[] a) throws ReflectiveOperationException {
        return switch (kind) {
            case "player" -> player(a[0]);
            // Where a player stands horizontally (its height may depend on timing: falling).
            case "xz" -> {
                Player p = Bukkit.getPlayerExact(a[0]);
                yield p == null
                        ? null
                        : List.of(
                                round(p.getLocation().getX()),
                                round(p.getLocation().getZ()));
            }
            case "thread_pos" -> THREAD_POSITIONS.get(a[0]);
            case "interaction" -> {
                interaction = new InteractionProbe(plugin, Bukkit.getPlayerExact(a[0]));
                yield "started";
            }
            case "interaction_result" -> interaction.result();
            case "slabs_on_load" -> ProbePlugin.slabsOnLoad;
            case "coal_xp" -> {
                Bukkit.getPluginManager().registerEvents(new StatisticProbe.CoalExperience(), plugin);
                yield "started";
            }
            case "coal" -> StatisticProbe.coal(Bukkit.getPlayerExact(a[0]));
            case "break_stats" -> {
                Bukkit.getPluginManager().registerEvents(new StatisticProbe(), plugin);
                yield "started";
            }
            case "break_player" -> {
                Player player = Bukkit.getPlayerExact(a[0]);
                Bukkit.getScheduler().runTask(plugin, () -> StatisticProbe.breakBlock(plugin, player));
                yield "scheduled";
            }
            case "break_player_result" -> StatisticProbe.playerResult(Bukkit.getPlayerExact(a[0]));
            case "break_stats_result" -> StatisticProbe.result(Bukkit.getPlayerExact(a[0]));
            case "game_mode" -> {
                gameMode = new GameModeProbe();
                gameMode.start(plugin, Bukkit.getPlayerExact(a[0]));
                yield "started";
            }
            case "game_mode_result" -> gameMode.result();
            case "visibility" -> {
                visibility = new VisibilityProbe(plugin, Bukkit.getPlayerExact(a[0]));
                yield "started";
            }
            case "visibility_result" -> visibility.result();
            case "death_attributes" -> {
                deathAttributes = new DeathAttributes();
                Bukkit.getPluginManager().registerEvents(deathAttributes, plugin);
                yield "started";
            }
            case "death_attributes_result" -> deathAttributes.result;
            case "death_reads" -> deathAttributes.reads;
            case "respawn_world" -> listen(respawnWorld = new RespawnWorld());
            case "respawn_world_result" -> respawnWorld.result;
            case "async_stat" -> asyncStatistic(a[0]);
            case "async_stat_result" -> ASYNC_STATISTICS.get(a[0]);
            case "exact" -> exactRecipe(a);
            case "perm" -> {
                Player p = Bukkit.getPlayerExact(a[0]);
                yield p == null ? null : p.hasPermission(a[1]);
            }
            case "blocks" -> blocks(a);
            case "entities" -> entities(a);
            case "craft" -> craft(a);
            case "bal" -> balance(a[0]);
            case "papi" -> placeholders(a[0], String.join(" ", Arrays.copyOfRange(a, 1, a.length)));
            case "generated" -> {
                World w = Bukkit.getWorld(a[0]);
                int n = 0;
                for (int x = Integer.parseInt(a[1]); w != null && x <= Integer.parseInt(a[3]); x++) {
                    for (int z = Integer.parseInt(a[2]); z <= Integer.parseInt(a[4]); z++) {
                        n += w.isChunkGenerated(x, z) ? 1 : 0;
                    }
                }
                yield n;
            }
            case "worlds" -> {
                List<Object> out = new ArrayList<>();
                for (World w : Bukkit.getWorlds()) {
                    out.add(w.getName() + ":" + w.getEnvironment());
                }
                yield out;
            }
            case "registry" -> registry(a[0], a[1]);
            case "unspawned_attributes" -> unspawnedAttributes(a[0]);
            case "skin" -> {
                Player p = Bukkit.getPlayerExact(a[0]);
                yield p == null ? null : skin(p);
            }
            case "floodgate" -> floodgate(a[0]);
            case "plugins" -> {
                List<Object> enabled = new ArrayList<>();
                List<Object> disabled = new ArrayList<>();
                // Only the named plugins when names are given (the servers' own plugins differ).
                List<String> only = Arrays.asList(a);
                for (var p : Bukkit.getPluginManager().getPlugins()) {
                    if (only.isEmpty() || only.contains(p.getName())) {
                        (p.isEnabled() ? enabled : disabled).add(p.getName());
                    }
                }
                enabled.sort(null);
                disabled.sort(null);
                yield Map.of("enabled", enabled, "disabled", disabled);
            }
            case "locate_mode" -> LocateProbe.mode(a);
            case "locate_seen" -> LocateProbe.seen();
            case "locate" -> LocateProbe.locate(a);
            case "arrows_mode" -> ArrowProbe.mode(a);
            case "arrows_seen" -> ArrowProbe.seen();
            case "removal_data" ->
                new RemovalDataProbe().run(plugin, Bukkit.getPlayerExact(a[0]).getLocation());
            case "damage_glow" ->
                new DamageGlowProbe().run(plugin, Bukkit.getPlayerExact(a[0]).getLocation());
            case "husk_damage" -> new HuskDamage().run(plugin, Bukkit.getPlayerExact(a[0]));
            case "bundle" -> BundleProbe.run(Bukkit.getPlayerExact(a[0]), a[1]);
            case "bundle_result" -> BundleProbe.result(Bukkit.getPlayerExact(a[0]));
            case "vehicles_mode" -> VehicleProbe.mode(a);
            case "vehicles_seen" -> VehicleProbe.seen();
            case "vehicles_spawn" -> VehicleProbe.spawn(a);
            case "interaction_drop" -> {
                if (interactionDrops == null) {
                    interactionDrops = new InteractionDrops();
                    Bukkit.getPluginManager().registerEvents(interactionDrops, plugin);
                }
                yield interactionDrops.query(a);
            }
            case "drops_mode" -> DropPickProbe.dropsMode(a);
            case "drops_seen" -> DropPickProbe.dropsSeen();
            case "picks_mode" -> DropPickProbe.picksMode(a);
            case "picks_seen" -> DropPickProbe.picksSeen();
            case "held" -> DropPickProbe.held(a);
            case "item_types" -> DropPickProbe.itemTypes(a);
            case "loaddata" -> {
                Player p = Bukkit.getPlayerExact(a[0]);
                if (p != null) {
                    p.loadData();
                }
                yield p != null;
            }
            // saveData, then the inventory cleared, then loadData in one go: the saved items come back.
            case "saveload" -> {
                Player p = Bukkit.getPlayerExact(a[0]);
                if (p != null) {
                    p.saveData();
                    p.getInventory().clear();
                    p.loadData();
                }
                yield p != null;
            }
            default -> otherQuery(kind, a);
        };
    }

    private Object otherQuery(String kind, String[] a) throws ReflectiveOperationException {
        return switch (kind) {
            case "edits" -> edits().edits(Bukkit.getPlayerExact(a[0]));
            case "refuse_mobs" -> edits().mobs(Bukkit.getPlayerExact(a[0]));
            case "refuse" -> edits().refuse();
            case "refused" -> edits().refused();
            case "refused_left" -> edits().left(a[0]);
            case "fail_move" -> listen(new FailMoveProbe());
            case "fail_moves" -> FailMoveProbe.take();
            case "allow_flight" -> {
                Player p = Bukkit.getPlayerExact(a[0]);
                p.setAllowFlight(true);
                yield p.getAllowFlight();
            }
            case "area" -> AreaProbe.area(a);
            case "state_ids" -> AreaProbe.stateIds(a[0]);
            case "state_name" -> AreaProbe.stateName(Integer.parseInt(a[0]));
            case "grim_view" -> GrimProbe.view(a[0], Double.parseDouble(a[1]));
            // The world a player is in (its position follows a world's random spawn).
            case "world" -> {
                Player p = Bukkit.getPlayerExact(a[0]);
                yield p == null ? null : p.getWorld().getName();
            }
            // The entity id of the entity of a type (or the player of a name) nearest to a place.
            case "eid" -> eid(a);
            default -> inventoryQuery(kind, a);
        };
    }

    private EditProbe edits;

    private EditProbe edits() {
        if (edits == null) edits = new EditProbe(plugin);
        return edits;
    }

    private Object inventoryQuery(String kind, String[] a) {
        return switch (kind) {
            case "active_hand" -> {
                Player player = Bukkit.getPlayerExact(a[0]);
                yield player.hasActiveItem() ? player.getActiveItemHand().name() : "idle";
            }
            case "async_item" -> {
                Player player = Bukkit.getPlayerExact(a[0]);
                int slot = Integer.parseInt(a[1]);
                asyncItem = null;
                Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                    ItemStack item = player.getInventory().getItem(slot);
                    asyncItem = item == null ? "empty" : item.getType().name() + " x" + item.getAmount();
                });
                yield "started";
            }
            case "async_item_result" -> asyncItem;
            case "remember_inventory" -> {
                previousInventory = Bukkit.getPlayerExact(a[0]).getInventory();
                previousStack = previousInventory.getItem(7);
                yield items(previousInventory);
            }
            case "old_inventory" -> {
                PlayerInventory current = Bukkit.getPlayerExact(a[0]).getInventory();
                yield List.of(
                        previousInventory != current,
                        previousInventory.getHolder() != current.getHolder(),
                        previousInventory
                                .getHolder()
                                .getUniqueId()
                                .equals(current.getHolder().getUniqueId()),
                        rejected(() -> previousStack.setAmount(9)),
                        rejected(() -> previousInventory.setItem(7, new ItemStack(org.bukkit.Material.DIRT, 12))),
                        rejected(() -> previousInventory.setHeldItemSlot(2)),
                        rejectedReads(previousInventory));
            }
            case "inventory_session" -> {
                Player player = Bukkit.getPlayerExact(a[0]);
                inventoryResult = null;
                oldReads = null;
                Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                    PlayerInventory current = player.getInventory();
                    ItemStack stack = current.getItem(7);
                    oldReads = rejectedReads(previousInventory);
                    inventoryResult = List.of(
                            stack.getType() + " x" + stack.getAmount(), items(current), current.getHeldItemSlot());
                });
                yield "started";
            }
            case "inventory_session_result" -> inventoryResult;
            case "old_reads" -> oldReads;
            case "gone_equipment" -> listen(goneEquipment = new GoneEquipmentProbe(plugin));
            case "gone_equipment_result" -> goneEquipment.result();
            case "mob_inventories" -> listen(mobInventories = new MobInventoryProbe(plugin));
            case "mob_inventories_result" -> mobInventories.result();
            case "bot" -> {
                bot = new BotProbe(plugin, a[0]);
                yield "started";
            }
            case "dragon_bar" -> dragonBar();
            case "bot_result" -> bot.result();
            case "bot_effects" -> bot.effects();
            case "bot_hits" -> bot.hits();
            case "bot_now" -> bot.now();
            case "bot_walk" -> bot.walk();
            case "bot_effect" -> bot.effect(a[0], Integer.parseInt(a[1]), Integer.parseInt(a[2]));
            default -> Map.of("error", "unknown query " + kind);
        };
    }

    private Object voice(String kind, String[] a) throws ReflectiveOperationException {
        return switch (kind) {
            case "voice" -> {
                voice = new VoiceProbe(Integer.parseInt(a[0]), Arrays.copyOfRange(a, 1, a.length));
                yield "started";
            }
            case "voice_result" -> voice.result();
            case "voice_heard" -> voice.heard();
            case "voice_stalled" -> VoiceProbe.stalled(plugin, Integer.parseInt(a[0]));
            default -> VoiceProbe.stalledResult;
        };
    }

    /**
     * Player positions as a plugin's own thread reads them: voice chat plugins look up the players
     * in range on their UDP thread for every packet. This thread reads every online player each
     * 50 ms; {@code thread_pos} answers its last read.
     */
    private static final Map<String, Object> THREAD_POSITIONS = new java.util.concurrent.ConcurrentHashMap<>();

    private static final Map<String, Object> ASYNC_STATISTICS = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * {@code async_stat <name>}: reads the player's deaths and jumps on a thread of its own (as
     * leaderboard plugins do in async tasks); {@code async_stat_result <name>} answers them.
     */
    private static Object asyncStatistic(String name) {
        Player p = Bukkit.getPlayerExact(name);
        if (p == null) {
            return null;
        }
        Thread reader = new Thread(
                () -> {
                    try {
                        ASYNC_STATISTICS.put(
                                name,
                                List.of(
                                        p.getStatistic(org.bukkit.Statistic.DEATHS),
                                        p.getStatistic(org.bukkit.Statistic.LEAVE_GAME)));
                    } catch (RuntimeException e) {
                        ASYNC_STATISTICS.put(name, String.valueOf(e));
                    }
                },
                "probe statistics reader");
        reader.setDaemon(true);
        reader.start();
        return "started";
    }

    static void startPositionReader() {
        Thread reader = new Thread(
                () -> {
                    while (true) {
                        for (Player p : Bukkit.getOnlinePlayers()) {
                            try {
                                Location l = p.getLocation();
                                THREAD_POSITIONS.put(
                                        p.getName(),
                                        List.of(
                                                l.getWorld().getName(),
                                                round(l.getX()),
                                                round(l.getY()),
                                                round(l.getZ())));
                            } catch (RuntimeException e) {
                                THREAD_POSITIONS.put(p.getName(), String.valueOf(e));
                            }
                        }
                        try {
                            Thread.sleep(50);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                },
                "probe position reader");
        reader.setDaemon(true);
        reader.start();
    }

    /** An entry of a registry (e.g. {@code enchantment minecraft:sharpness}): whether it exists, an enchantment's levels. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object registry(String registry, String entry) {
        var key = io.papermc.paper.registry.RegistryKey.class;
        io.papermc.paper.registry.RegistryKey<?> found = null;
        for (var f : key.getFields()) {
            try {
                if (f.get(null) instanceof io.papermc.paper.registry.RegistryKey<?> k
                        && k.key().value().equals(registry)) {
                    found = k;
                }
            } catch (IllegalAccessException e) {
                return String.valueOf(e);
            }
        }
        if (found == null) {
            return "unknown registry";
        }
        Object value = io.papermc.paper.registry.RegistryAccess.registryAccess()
                .getRegistry((io.papermc.paper.registry.RegistryKey) found)
                .get(net.kyori.adventure.key.Key.key(entry));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("exists", value != null);
        if (value instanceof org.bukkit.enchantments.Enchantment e) {
            out.put("max_level", e.getMaxLevel());
        }
        if (value instanceof org.bukkit.potion.PotionType t) {
            out.put(
                    "effect_type",
                    t.getEffectType() == null
                            ? null
                            : t.getEffectType().getKey().toString());
            out.put("instant", t.isInstant());
            out.put(
                    "effects",
                    t.getPotionEffects().stream()
                            .map(e -> e.getType().getKey() + " " + e.getDuration() + " " + e.getAmplifier() + " "
                                    + e.isAmbient() + " " + e.hasParticles() + " " + e.hasIcon())
                            .toList());
        }
        return out;
    }

    /**
     * The attributes of an armor stand made outside the world (FreeMinecraftModels reads them
     * before it spawns), a base set then, and the base once it is added.
     */
    private static Object unspawnedAttributes(String player) {
        var at = Bukkit.getPlayerExact(player).getLocation();
        var stand = at.getWorld().createEntity(at, org.bukkit.entity.ArmorStand.class);
        var health = stand.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("max_health", health == null ? null : health.getBaseValue() + "/" + health.getValue());
        out.put("attack_damage", stand.getAttribute(org.bukkit.attribute.Attribute.ATTACK_DAMAGE) != null);
        var scale = stand.getAttribute(org.bukkit.attribute.Attribute.SCALE);
        out.put("scale", scale == null ? null : scale.getValue());
        if (scale != null) {
            scale.setBaseValue(2);
            out.put("scale_set", scale.getValue());
        }
        var added = at.getWorld().addEntity(stand);
        var after = added.getAttribute(org.bukkit.attribute.Attribute.SCALE);
        out.put("scale_added", after == null ? null : after.getBaseValue());
        added.remove();
        return out;
    }

    /** Who sees the bar of the End's dragon. */
    private static List<String> dragonBar() {
        return Bukkit.getWorlds().stream()
                .filter(w -> w.getEnderDragonBattle() != null)
                .flatMap(w -> w.getEnderDragonBattle().getBossBar().getPlayers().stream())
                .map(Player::getName)
                .sorted()
                .toList();
    }

    private static Object player(String name) {
        Player p = Bukkit.getPlayerExact(name);
        if (p == null) {
            return null;
        }
        Map<String, Object> m = new LinkedHashMap<>();
        Location l = p.getLocation();
        m.put("world", l.getWorld().getName());
        m.put("pos", List.of(round(l.getX()), round(l.getY()), round(l.getZ())));
        m.put("gamemode", p.getGameMode().name());
        m.put("health", round(p.getHealth()));
        m.put("food", p.getFoodLevel());
        m.put("flying", p.isFlying());
        m.put("allowFlight", p.getAllowFlight());
        m.put("op", p.isOp());
        m.put("invisible", p.isInvisible());
        m.put("pose", p.getPose().name());
        m.put(
                "vehicle",
                p.getVehicle() == null ? null : p.getVehicle().getType().name());
        m.put("displayName", PLAIN.serialize(p.displayName()));
        m.put("listName", PLAIN.serialize(p.playerListName()));
        m.put("inventory", items(p.getInventory()));
        Inventory top = p.getOpenInventory().getTopInventory();
        m.put("open", top.getType().name());
        m.put("openTitle", PLAIN.serialize(p.getOpenInventory().title()));
        m.put("openItems", items(top));
        return m;
    }

    /**
     * {@code exact add}: a plugin's shaped recipe of one exact stack (Bukkit's ExactChoice: a
     * diamond named "Probe Gem") to 3 emeralds; recipes apply at the next tick. {@code exact test}:
     * the recipe a crafting grid finds for that stack (also as a stack of 5), for a plain diamond
     * and for a diamond of another name, and what crafting the gem gives.
     */
    private static Object exactRecipe(String[] args) {
        org.bukkit.NamespacedKey key = new org.bukkit.NamespacedKey("openbukkitprobe", "exact_gem");
        if (args[0].equals("book")) {
            Player player = Bukkit.getPlayerExact(args[1]);
            List<org.bukkit.NamespacedKey> keys = List.of(key, key);
            return List.of(
                    player.discoverRecipes(keys),
                    player.hasDiscoveredRecipe(key),
                    player.discoverRecipe(key),
                    player.undiscoverRecipe(key),
                    player.discoverRecipe(key),
                    player.undiscoverRecipes(keys),
                    player.getDiscoveredRecipes().contains(key));
        }
        if (args[0].equals("add")) {
            org.bukkit.inventory.ShapedRecipe r =
                    new org.bukkit.inventory.ShapedRecipe(key, new ItemStack(org.bukkit.Material.EMERALD, 3));
            r.shape("G");
            r.setIngredient('G', new org.bukkit.inventory.RecipeChoice.ExactChoice(namedDiamond("Probe Gem")));
            return Bukkit.addRecipe(r);
        }
        World w = Bukkit.getWorlds().get(0);
        ItemStack five = namedDiamond("Probe Gem");
        five.setAmount(5);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("named", recipeFor(namedDiamond("Probe Gem"), w));
        m.put("named_five", recipeFor(five, w));
        m.put("plain", recipeFor(new ItemStack(org.bukkit.Material.DIAMOND), w));
        m.put("other_name", recipeFor(namedDiamond("Other Gem"), w));
        ItemStack result =
                Bukkit.craftItemResult(grid(namedDiamond("Probe Gem")), w).getResult();
        m.put("result", result.getType().name() + " x" + result.getAmount());
        return m;
    }

    private static ItemStack namedDiamond(String name) {
        ItemStack s = new ItemStack(org.bukkit.Material.DIAMOND);
        var meta = s.getItemMeta();
        meta.displayName(Component.text(name));
        s.setItemMeta(meta);
        return s;
    }

    /** A 3 by 3 crafting grid with the stack in its middle. */
    private static ItemStack[] grid(ItemStack middle) {
        ItemStack[] grid = new ItemStack[9];
        Arrays.fill(grid, new ItemStack(org.bukkit.Material.AIR));
        grid[4] = middle;
        return grid;
    }

    private static String recipeFor(ItemStack stack, World w) {
        org.bukkit.inventory.Recipe r = Bukkit.getCraftingRecipe(grid(stack), w);
        return r instanceof org.bukkit.Keyed k ? k.getKey().toString() : null;
    }

    /** The skin texture URL of a player's profile (its {@code textures} property), null for none. */
    private static Object skin(Player p) {
        for (var property : p.getPlayerProfile().getProperties()) {
            if (property.getName().equals("textures")) {
                String json =
                        new String(java.util.Base64.getDecoder().decode(property.getValue()), StandardCharsets.UTF_8);
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"url\"\\s*:\\s*\"([^\"]+)\"")
                        .matcher(json);
                return m.find() ? m.group(1) : "textures without a skin";
            }
        }
        return null;
    }

    /** What Floodgate's API answers: its prefix, whether the player is a Bedrock player, how many are online. */
    private static Object floodgate(String name) throws ReflectiveOperationException {
        var plugin = Bukkit.getPluginManager().getPlugin("floodgate");
        if (plugin == null || !plugin.isEnabled()) {
            return "floodgate is not enabled";
        }
        Class<?> api = Class.forName(
                "org.geysermc.floodgate.api.FloodgateApi",
                true,
                plugin.getClass().getClassLoader());
        Object instance = api.getMethod("getInstance").invoke(null);
        Player p = Bukkit.getPlayerExact(name);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("prefix", api.getMethod("getPlayerPrefix").invoke(instance));
        out.put(
                "bedrock",
                p == null
                        ? null
                        : api.getMethod("isFloodgatePlayer", java.util.UUID.class)
                                .invoke(instance, p.getUniqueId()));
        out.put(
                "bedrock_players",
                ((java.util.Collection<?>) api.getMethod("getPlayers").invoke(instance)).size());
        return out;
    }

    private static boolean rejected(Runnable action) {
        try {
            action.run();
            return false;
        } catch (IllegalStateException expected) {
            return true;
        }
    }

    private static List<Boolean> rejectedReads(PlayerInventory inventory) {
        return List.of(
                rejected(() -> inventory.getItem(7)),
                rejected(inventory::getContents),
                rejected(inventory::getHeldItemSlot));
    }

    static Map<String, String> items(Inventory inv) {
        Map<String, String> out = new TreeMap<>((x, y) -> Integer.compare(Integer.parseInt(x), Integer.parseInt(y)));
        if (inv.getType().name().equals("CRAFTING")) {
            return out;
        }
        ItemStack[] contents = inv.getContents();
        for (int i = 0; i < contents.length; i++) {
            ItemStack s = contents[i];
            if (s == null || s.getType().isAir()) {
                continue;
            }
            String name = s.hasItemMeta() && s.getItemMeta().hasDisplayName()
                    ? " '" + PLAIN.serialize(s.getItemMeta().displayName()) + "'"
                    : "";
            if (s.hasItemMeta() && s.getItemMeta().hasLore()) {
                name += " "
                        + s.getItemMeta().lore().stream().map(PLAIN::serialize).toList();
            }
            out.put(String.valueOf(i), s.getType().name() + " x" + s.getAmount() + name);
        }
        return out;
    }

    private static Object blocks(String[] a) {
        World w = Bukkit.getWorld(a[0]);
        if (w == null) {
            return null;
        }
        int[] c = new int[6];
        for (int i = 0; i < 6; i++) {
            c[i] = Integer.parseInt(a[i + 1]);
        }
        Map<String, Integer> counts = new TreeMap<>();
        for (int x = Math.min(c[0], c[3]); x <= Math.max(c[0], c[3]); x++) {
            for (int y = Math.min(c[1], c[4]); y <= Math.max(c[1], c[4]); y++) {
                for (int z = Math.min(c[2], c[5]); z <= Math.max(c[2], c[5]); z++) {
                    Block b = w.getBlockAt(x, y, z);
                    counts.merge(b.getBlockData().getAsString(), 1, Integer::sum);
                }
            }
        }
        return counts;
    }

    private static Object eid(String[] a) {
        World w = Bukkit.getWorld(a[0]);
        if (w == null) {
            return null;
        }
        Location at = new Location(w, Double.parseDouble(a[1]), Double.parseDouble(a[2]), Double.parseDouble(a[3]));
        double r = Double.parseDouble(a[4]);
        Entity best = null;
        for (Entity e : w.getNearbyEntities(at, r, r, r)) {
            boolean match = e instanceof Player p
                    ? p.getName().equals(a[5])
                    : e.getType().name().equals(a[5]);
            if (match
                    && (best == null
                            || e.getLocation().distanceSquared(at)
                                    < best.getLocation().distanceSquared(at))) {
                best = e;
            }
        }
        return best == null ? null : best.getEntityId();
    }

    private static Object entities(String[] a) {
        World w = Bukkit.getWorld(a[0]);
        if (w == null) {
            return null;
        }
        Location at = new Location(w, Double.parseDouble(a[1]), Double.parseDouble(a[2]), Double.parseDouble(a[3]));
        double r = Double.parseDouble(a[4]);
        Collection<Entity> near = w.getNearbyEntities(at, r, r, r);
        List<String> out = new ArrayList<>();
        for (Entity e : near) {
            if (e instanceof Player) {
                continue;
            }
            Component name = e.customName();
            out.add(e.getType().name() + (name == null ? "" : " '" + PLAIN.serialize(name) + "'"));
        }
        out.sort(null);
        return out;
    }

    /**
     * The entities near a place (not players) with the CraftBukkit entity classes among {@code a[5]}
     * (comma separated, without package) each is an instance of, and the class of its {@code getHandle()}.
     */
    private static Object craft(String[] a) {
        World w = Bukkit.getWorld(a[0]);
        if (w == null) {
            return null;
        }
        Location at = new Location(w, Double.parseDouble(a[1]), Double.parseDouble(a[2]), Double.parseDouble(a[3]));
        double r = Double.parseDouble(a[4]);
        String[] names = a[5].split(",");
        List<Class<?>> classes = new ArrayList<>();
        for (String n : names) {
            try {
                classes.add(Class.forName(
                        "org.bukkit.craftbukkit.entity." + n, false, ScenarioProbe.class.getClassLoader()));
            } catch (ClassNotFoundException | LinkageError e) {
                classes.add(null);
            }
        }
        List<String> out = new ArrayList<>();
        for (Entity e : w.getNearbyEntities(at, r, r, r)) {
            if (e instanceof Player) {
                continue;
            }
            StringBuilder line = new StringBuilder(e.getType().name());
            for (int i = 0; i < names.length; i++) {
                if (classes.get(i) != null && classes.get(i).isInstance(e)) {
                    line.append(' ').append(names[i]);
                }
            }
            String handle;
            try {
                handle =
                        e.getClass().getMethod("getHandle").invoke(e).getClass().getSimpleName();
            } catch (ReflectiveOperationException | RuntimeException | LinkageError x) {
                handle = x.getClass().getSimpleName();
            }
            out.add(line.append(" handle=").append(handle).toString());
        }
        out.sort(null);
        return out;
    }

    private static Object balance(String name) throws ReflectiveOperationException {
        for (Class<?> service : Bukkit.getServicesManager().getKnownServices()) {
            if (service.getName().equals("net.milkbowl.vault.economy.Economy")) {
                RegisteredServiceProvider<?> rsp = Bukkit.getServicesManager().getRegistration(service);
                if (rsp == null) {
                    return null;
                }
                Method get = service.getMethod("getBalance", OfflinePlayer.class);
                return round(((Number) get.invoke(rsp.getProvider(), Bukkit.getOfflinePlayer(name))).doubleValue());
            }
        }
        return Map.of("error", "no economy");
    }

    private static Object placeholders(String name, String text) throws ReflectiveOperationException {
        Class<?> api = Class.forName(
                "me.clip.placeholderapi.PlaceholderAPI",
                true,
                Bukkit.getPluginManager().getPlugin("PlaceholderAPI").getClass().getClassLoader());
        Method set = api.getMethod("setPlaceholders", OfflinePlayer.class, String.class);
        return set.invoke(null, Bukkit.getOfflinePlayer(name), text);
    }

    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }

    @SuppressWarnings("unchecked")
    private static String json(Object o) {
        if (o == null) {
            return "null";
        }
        if (o instanceof String s) {
            return ProbePlugin.quote(s);
        }
        if (o instanceof Number || o instanceof Boolean) {
            return String.valueOf(o);
        }
        StringBuilder b = new StringBuilder();
        if (o instanceof Map<?, ?> m) {
            b.append('{');
            for (Map.Entry<?, ?> e : m.entrySet()) {
                b.append(b.length() > 1 ? "," : "")
                        .append(ProbePlugin.quote(String.valueOf(e.getKey())))
                        .append(':')
                        .append(json(e.getValue()));
            }
            return b.append('}').toString();
        }
        if (o instanceof Collection<?> c) {
            b.append('[');
            for (Object x : c) {
                b.append(b.length() > 1 ? "," : "").append(json(x));
            }
            return b.append(']').toString();
        }
        return ProbePlugin.quote(String.valueOf(o));
    }
}
