// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.internals;

import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.PlainMessageBodyImpl;
import io.papermc.paper.registry.data.dialog.input.TextDialogInput;
import io.papermc.paper.registry.data.dialog.input.TextDialogInputImpl;
import io.papermc.paper.registry.data.dialog.type.MultiActionType;
import io.papermc.paper.registry.data.dialog.type.MultiActionTypeImpl;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiConsumer;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Nameable;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.block.TileState;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.event.CraftEventFactory;
import org.bukkit.craftbukkit.inventory.CraftContainer;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.loot.LootTable;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Paper's internals as plugins built against Paper's server call them, from the console ({@code
 * it <step>}): CraftBukkit's event factory for blocks a plugin places (Axiom), mobs it aims (LagFixer)
 * and entities it moves (TARDIS), with a listener that sees each event and cancels it on the second
 * call, and the menu type CraftContainer gives an inventory (menu title updates: CrazyCrates); Mojang's
 * damage sources of Bukkit's (VillagersRemember), map decoration types (ImageFrame), Paper's executor of the
 * server thread (FastAsyncWorldEdit), written books with pages as Mojang's texts (TPort) and the mend event
 * (eco); particles with their data as Mojang's options (ProtocolLib, PacketEvents), potion effect and damage
 * types (ProtocolLib), classes plugins look up by name (PacketEvents, ViaVersion, DiscordSRV, EssentialsX) and a
 * Bukkit inventory opened as a Mojang menu with a title of the plugin's own (Bookshelf, TPort); workstation
 * menus a plugin runs through CraftBukkit's typed inventories and views (InventoryFramework: {@link Workstations});
 * trades as Mojang's offers and back (ProtocolLib); a plugin's own subclass of CraftBukkit's block state in the
 * place events (Axiom) and a chunk sent again to a player (CoordinateOffset). The
 * Mojang handles are looked up by name ({@code getHandle()}), the internals are linked directly. A
 * dialog built from Paper's Impl classes (NpcPlugin) whose custom click SimplePets' dialog library
 * answers (it reads PaperDialogResponseView's payload by reflection) and the CommandAPI's block state
 * and loot table arguments, driven through its own classes. Mojang entities of the plugin's own
 * classes with their own CraftBukkit entity objects ({@link Pets}). The scenario test compares the
 * reports of both servers.
 */
public final class InternalsPlugin extends JavaPlugin implements Listener {
    private boolean recording;
    /** The inventory of the {@code container} step and what its listeners saw. */
    private Inventory container;

    private final List<String> clicks = new java.util.ArrayList<>();
    private boolean cancel;
    private String seen = "none";
    private Workstations workstations;
    private Goods goods;
    private final LoginChannels logins = new LoginChannels();

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
        // Only where a scenario asks for it: the handler has the bots' packets tapped.
        if (new java.io.File(getDataFolder(), "login-channels").exists()) {
            getServer().getPluginManager().registerEvents(logins, this);
        }
        workstations = new Workstations(getLogger());
        getServer().getPluginManager().registerEvents(workstations, this);
        goods = new Goods(getLogger());
        getServer().getPluginManager().registerEvents(goods, this);
        if (getServer().getPluginManager().getPlugin("CommandAPI") != null) {
            try {
                commandApi();
            } catch (ReflectiveOperationException e) {
                getLogger().warning("capi: " + e);
            }
        }
    }

    private void saw(Event e, String what) {
        if (recording) {
            seen = e.getEventName() + " " + what;
            if (cancel && e instanceof Cancellable c) {
                c.setCancelled(true);
            }
        }
    }

    @EventHandler
    public void place(BlockPlaceEvent e) {
        saw(e, e.getPlayer().getName() + " at " + e.getBlockPlaced().getY());
    }

    @EventHandler
    public void target(EntityTargetLivingEntityEvent e) {
        saw(
                e,
                e.getEntity().getType() + " -> "
                        + (e.getTarget() == null ? "nobody" : e.getTarget().getName()));
    }

    @EventHandler
    public void teleport(EntityTeleportEvent e) {
        saw(
                e,
                e.getEntity().getType() + " to " + e.getTo().getBlockX() + ","
                        + e.getTo().getBlockZ());
    }

    @EventHandler
    public void click(org.bukkit.event.inventory.InventoryClickEvent e) throws ReflectiveOperationException {
        if (opensOnClick) {
            opensOnClick = false;
            e.setCancelled(true);
            openContainer((Player) e.getWhoClicked());
            return;
        }
        if (container != null && e.getInventory() == container) {
            clicks.add("click " + e.getRawSlot() + " " + e.getClick() + " own inventory "
                    + (e.getView().getTopInventory() == container) + " current "
                    + (e.getCurrentItem() == null ? "none" : e.getCurrentItem().getType()));
        }
    }

    @EventHandler
    public void close(org.bukkit.event.inventory.InventoryCloseEvent e) {
        if (container != null && e.getInventory() == container) {
            clicks.add("close own inventory " + (e.getView().getTopInventory() == container));
        }
    }

    @EventHandler
    public void mend(org.bukkit.event.player.PlayerItemMendEvent e) {
        saw(e, e.getPlayer().getName() + " " + e.getItem().getType() + " by " + e.getRepairAmount());
    }

    @EventHandler
    public void damaged(org.bukkit.event.entity.EntityDamageEvent e) {
        if (recording && e.getEntity() instanceof Zombie) {
            seen = e.getEventName() + " " + source(e.getDamageSource());
        }
    }

    /** Mojang's source of a Bukkit damage source, as plugins cast for it. */
    private static String source(org.bukkit.damage.DamageSource source) {
        var h = ((org.bukkit.craftbukkit.damage.CraftDamageSource) source).getHandle();
        return h.typeHolder().getRegisteredName() + " entity " + name(h.getEntity()) + " direct "
                + name(h.getDirectEntity()) + " at " + h.sourcePositionRaw();
    }

    private static String name(Entity e) {
        return e == null
                ? "none"
                : e.getType().builtInRegistryHolder().getRegisteredName() + " " + e.getScoreboardName();
    }

    static Object handle(Object bukkit) throws ReflectiveOperationException {
        return bukkit.getClass().getMethod("getHandle").invoke(bukkit);
    }

    /** Runs {@code call} twice, the listener cancelling the second time, and reports both. */
    private void twice(String step, ThrowingSupplier<Event> call) throws ReflectiveOperationException {
        for (boolean c : new boolean[] {false, true}) {
            seen = "none";
            cancel = c;
            recording = true;
            Event e;
            try {
                e = call.get();
            } finally {
                recording = false;
            }
            getLogger()
                    .info(step + (c ? " cancelling" : "") + ": " + describe(e) + "; listener saw " + seen
                            + "; cancelled " + ((Cancellable) e).isCancelled());
        }
    }

    private static String describe(Event e) {
        return switch (e) {
            case org.bukkit.event.block.BlockMultiPlaceEvent m ->
                "multi " + m.getReplacedBlockStates().size()
                        + " blocks, against " + m.getBlockAgainst().getType() + ", item "
                        + m.getItemInHand().getType()
                        + ", hand " + m.getHand() + ", can build " + m.canBuild();
            case BlockPlaceEvent p ->
                "placed " + p.getBlockPlaced().getX() + "," + p.getBlockPlaced().getY() + ","
                        + p.getBlockPlaced().getZ() + " replacing "
                        + p.getBlockReplacedState().getType()
                        + ", against " + p.getBlockAgainst().getType() + ", item "
                        + p.getItemInHand().getType()
                        + ", hand " + p.getHand() + ", can build " + p.canBuild();
            case EntityTargetLivingEntityEvent t ->
                "target " + (t.getTarget() == null ? "nobody" : t.getTarget().getName()) + ", reason " + t.getReason();
            case EntityTeleportEvent t ->
                "from " + t.getFrom().getBlockX() + "," + t.getFrom().getBlockY() + ","
                        + t.getFrom().getBlockZ() + " to " + t.getTo().getX() + ","
                        + t.getTo().getY() + ","
                        + t.getTo().getZ();
            case org.bukkit.event.player.PlayerItemMendEvent m ->
                m.getItem().getType() + " damage "
                        + ((org.bukkit.inventory.meta.Damageable) m.getItem().getItemMeta()).getDamage()
                        + ", slot " + m.getSlot() + ", orb "
                        + m.getExperienceOrb().getExperience()
                        + ", repair " + m.getRepairAmount() + ", consumed " + m.getConsumedExperience();
            default -> e.getEventName();
        };
    }

    @FunctionalInterface
    private interface ThrowingSupplier<T> {
        T get() throws ReflectiveOperationException;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            Player player = Bukkit.getPlayerExact(args.length > 1 ? args[1] : "pt00000");
            World world = Bukkit.getWorlds().getFirst();
            ServerLevel level = (ServerLevel) handle(world);
            switch (args.length == 0 ? "" : args[0]) {
                case "place" -> {
                    BlockState before = world.getBlockAt(2, 200, -2).getState();
                    var who = (net.minecraft.world.entity.player.Player) handle(player);
                    twice(
                            "place",
                            () -> CraftEventFactory.callBlockPlaceEvent(
                                    level, who, InteractionHand.MAIN_HAND, before, new BlockPos(2, 199, -2)));
                }
                case "multiplace" -> {
                    List<BlockState> before = List.of(
                            world.getBlockAt(2, 200, -2).getState(),
                            world.getBlockAt(2, 201, -2).getState());
                    var who = (net.minecraft.world.entity.player.Player) handle(player);
                    twice(
                            "multiplace",
                            () -> CraftEventFactory.callBlockMultiPlaceEvent(
                                    level, who, InteractionHand.OFF_HAND, before, new BlockPos(2, 199, -2)));
                }
                case "mobs" -> mobs(world, player);
                case "menus" -> menus(player);
                case "dialog" -> dialog(player);
                case "damage" -> damage(world, player);
                case "mapcursors" -> mapCursors();
                case "executor" -> executor();
                case "book" -> book();
                case "mend" -> mend(world, player);
                case "particles" -> particles(level);
                case "plparticles" -> protocolLibParticles();
                case "converters" -> converters();
                case "helpers" -> helpers(player);
                case "tracking" -> tracking(world);
                case "extras" -> extras(world, player);
                case "lower" -> lowerRanked();
                case "schedulers" -> schedulers(player);
                case "names" -> names();
                case "metatexts" -> metaTexts();
                case "hidden" -> hiddenContainer(player);
                case "hidden_after" -> hiddenAfter(player);
                case "container" -> openContainer(player);
                case "container_after" -> containerAfter(player);
                case "carried" -> carried(player, args.length > 2);
                case "carried_after" -> carriedAfter(player);
                case "merchant" -> merchant();
                case "workstation" -> workstations.workstation(player);
                case "workstation_after" -> workstations.after(player);
                case "goods" ->
                    goods.open(
                            player,
                            (net.minecraft.server.level.ServerPlayer) handle(player),
                            args.length > 2 ? args[2] : "");
                case "goods_click" ->
                    goods.clicked(
                            (net.minecraft.server.level.ServerPlayer) handle(player),
                            args[args.length - 2],
                            args[args.length - 1]);
                case "goods_after" -> goods.after(player);
                case "own_inventory" ->
                    goods.ownInventory(player, (net.minecraft.server.level.ServerPlayer) handle(player));
                case "stations" ->
                    workstations.stations(player, (net.minecraft.server.level.ServerPlayer) handle(player));
                case "placing" -> placing(world, level, player);
                case "pets" -> Pets.run(getLogger(), world, level);
                case "keepalive" -> KeepAlives.run(getLogger(), level);
                case "refresh" -> refresh(world, player);
                case "logins" -> logins.report(getLogger());
                default -> {
                    return false;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            getLogger().warning(String.join(" ", args) + " failed: " + e);
        }
        return true;
    }

    private void dialog(Player player) throws ReflectiveOperationException {
        var body = new PlainMessageBodyImpl(Component.text("Pet name"));
        TextDialogInput input = new TextDialogInputImpl.BuilderImpl("name", Component.text("Name"))
                .width(150)
                .build();
        ActionButton ok = ActionButton.builder(Component.text("OK"))
                .action(DialogAction.customClick(Key.key("scenario", "dialog"), null))
                .build();
        MultiActionType type =
                new MultiActionTypeImpl.BuilderImpl(List.of(ok)).columns(1).build();
        player.showDialog(Dialog.create(b -> b.empty()
                .base(DialogBase.builder(Component.text("Scenario"))
                        .body(List.of(body))
                        .inputs(List.of(input))
                        .build())
                .type(type)));
        getLogger()
                .info("dialog body " + body.width() + " input " + input.width() + "/" + input.maxLength() + " columns "
                        + type.columns());
        Plugin pets = Bukkit.getPluginManager().getPlugin("SimplePets");
        Class<?> uni = Class.forName(
                "simplepets.brainsynder.libs.bsdev.pluginutils.dialog.UniDialog",
                true,
                pets.getClass().getClassLoader());
        BiConsumer<UUID, Map<String, String>> answer = (who, values) -> {
            Player p = Bukkit.getPlayer(who);
            if (p != null) {
                p.sendMessage("dialog: " + new TreeMap<>(values));
            }
        };
        uni.getMethod("registerAction", String.class, String.class, BiConsumer.class)
                .invoke(null, "scenario", "dialog", answer);
    }

    private void mobs(World world, Player player) throws ReflectiveOperationException {
        Zombie zombie = world.spawn(new Location(world, 6.5, 200, -2.5), Zombie.class, z -> {
            z.setAI(false);
            z.setSilent(true);
        });
        try {
            Entity mob = (Entity) handle(zombie);
            LivingEntity target = (LivingEntity) handle(player);
            twice(
                    "target",
                    () -> CraftEventFactory.callEntityTargetLivingEvent(
                            mob, target, EntityTargetEvent.TargetReason.CLOSEST_PLAYER));
            twice(
                    "untarget",
                    () -> CraftEventFactory.callEntityTargetLivingEvent(
                            mob, null, EntityTargetEvent.TargetReason.FORGOT_TARGET));
            twice("teleport", () -> CraftEventFactory.callEntityTeleportEvent(mob, 10.5, 201, -3.5));
        } finally {
            zombie.remove();
        }
    }

    private void menus(Player player) {
        List<Inventory> inventories = List.of(
                Bukkit.createInventory(null, 9),
                Bukkit.createInventory(null, 27),
                Bukkit.createInventory(null, 54),
                Bukkit.createInventory(null, InventoryType.HOPPER),
                Bukkit.createInventory(null, InventoryType.DISPENSER),
                Bukkit.createInventory(null, InventoryType.DROPPER),
                Bukkit.createInventory(null, InventoryType.ENDER_CHEST),
                Bukkit.createInventory(null, InventoryType.SHULKER_BOX),
                player.getInventory());
        StringBuilder out = new StringBuilder("menus:");
        for (Inventory inv : inventories) {
            out.append(' ')
                    .append(inv.getType())
                    .append('/')
                    .append(inv.getSize())
                    .append('=')
                    .append(BuiltInRegistries.MENU.getKey(CraftContainer.getNotchInventoryType(inv)));
        }
        getLogger().info(out.toString());
    }

    private void damage(World world, Player player) throws ReflectiveOperationException {
        var built = org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.MAGIC)
                .withCausingEntity(player)
                .withDirectEntity(player)
                .build();
        getLogger().info("damage built: " + source(built));
        var at = org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.EXPLOSION)
                .withDamageLocation(new Location(world, 1.5, 70, -2.5))
                .build();
        getLogger().info("damage at: " + source(at));
        var craft = (org.bukkit.craftbukkit.damage.CraftDamageSource) built;
        var first = craft.getHandle();
        var second = craft.getHandle();
        getLogger().info("damage same handle: " + (first == second));
        Zombie zombie = world.spawn(new Location(world, 6.5, 200, -2.5), Zombie.class, z -> {
            z.setAI(false);
            z.setSilent(true);
        });
        try {
            seen = "none";
            recording = true;
            zombie.damage(2.0, player);
            recording = false;
            getLogger().info("damage event: " + seen);
        } finally {
            recording = false;
            zombie.remove();
        }
    }

    private void mapCursors() {
        StringBuilder out = new StringBuilder("map cursors:");
        for (var type : List.of(
                org.bukkit.map.MapCursor.Type.PLAYER,
                org.bukkit.map.MapCursor.Type.FRAME,
                org.bukkit.map.MapCursor.Type.RED_X,
                org.bukkit.map.MapCursor.Type.BANNER_WHITE,
                org.bukkit.map.MapCursor.Type.TARGET_POINT)) {
            var holder = org.bukkit.craftbukkit.map.CraftMapCursor.CraftType.bukkitToMinecraftHolder(type);
            out.append(' ')
                    .append(holder.getRegisteredName())
                    .append(holder.value().showOnItemFrame() ? "/frame" : "");
        }
        getLogger().info(out.toString());
    }

    /** Paper's executor of the server thread, called there and from another thread. */
    private void executor() {
        List<String> order = new java.util.ArrayList<>();
        io.papermc.paper.util.MCUtil.MAIN_EXECUTOR.execute(() -> order.add("task"));
        order.add("after");
        getLogger().info("executor on the server thread: " + order);
        Bukkit.getScheduler()
                .runTaskAsynchronously(
                        this,
                        () -> io.papermc.paper.util.MCUtil.MAIN_EXECUTOR.execute(() -> getLogger()
                                .info("executor from another thread: on the server thread "
                                        + Bukkit.isPrimaryThread())));
    }

    /** A written book as TPort makes it: title, author and pages as Mojang's texts through the meta's own method. */
    private void book() throws ReflectiveOperationException {
        var item = new org.bukkit.inventory.ItemStack(org.bukkit.Material.WRITTEN_BOOK);
        var meta = (org.bukkit.craftbukkit.inventory.CraftMetaBookSigned) item.getItemMeta();
        meta.setAuthor("Spaceman");
        boolean titled = meta.setTitle("TPort docs");
        var add = org.bukkit.craftbukkit.inventory.CraftMetaBookSigned.class.getDeclaredMethod(
                "internalAddPage", net.minecraft.network.chat.Component.class);
        add.setAccessible(true);
        add.invoke(
                meta,
                org.bukkit.craftbukkit.util.CraftChatMessage.fromJSON("{\"text\":\"page one\",\"color\":\"gold\"}"));
        add.invoke(
                meta,
                org.bukkit.craftbukkit.util.CraftChatMessage.fromJSON("[\"two \",{\"text\":\"bold\",\"bold\":true}]"));
        item.setItemMeta(meta);
        var after = (org.bukkit.inventory.meta.BookMeta) item.getItemMeta();
        getLogger()
                .info("book: titled " + titled + ", " + after.getTitle() + " by " + after.getAuthor() + ", "
                        + after.getPageCount() + " pages, signed meta "
                        + (after instanceof org.bukkit.craftbukkit.inventory.CraftMetaBookSigned)
                        + ", writable signed meta "
                        + (new org.bukkit.inventory.ItemStack(org.bukkit.Material.WRITABLE_BOOK).getItemMeta()
                                instanceof org.bukkit.craftbukkit.inventory.CraftMetaBookSigned));
        getLogger()
                .info("book content: "
                        + org.bukkit.craftbukkit.inventory.CraftItemStack.asNMSCopy(item)
                                .get(net.minecraft.core.component.DataComponents.WRITTEN_BOOK_CONTENT));
    }

    /** eco's mend event for an orb repairing the item in the player's hand. */
    private void mend(World world, Player player) throws ReflectiveOperationException {
        var tool = new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND_PICKAXE);
        tool.editMeta(org.bukkit.inventory.meta.Damageable.class, d -> d.setDamage(100));
        player.getInventory().setItemInMainHand(tool);
        var orb = world.spawn(
                new Location(world, 6.5, 200, -2.5), org.bukkit.entity.ExperienceOrb.class, o -> o.setExperience(7));
        try {
            var who = (net.minecraft.world.entity.player.Player) handle(player);
            var mojangOrb = (net.minecraft.world.entity.ExperienceOrb) handle(orb);
            var stack = who.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND);
            twice(
                    "mend",
                    () -> CraftEventFactory.callPlayerItemMendEvent(
                            who, mojangOrb, stack, net.minecraft.world.entity.EquipmentSlot.MAINHAND, 6, 3));
        } finally {
            orb.remove();
            player.getInventory().setItemInMainHand(null);
        }
    }

    /** Particles with their data as Mojang's options (ProtocolLib's WrappedParticle), encoded with Mojang's codec. */
    private void particles(ServerLevel level) {
        var ops = level.registryAccess().createSerializationContext(net.minecraft.nbt.NbtOps.INSTANCE);
        var stone = Bukkit.createBlockData(org.bukkit.Material.STONE);
        var at = new Location(Bukkit.getWorlds().getFirst(), 1.5, 201, -2.5);
        List<Object[]> cases = List.of(
                new Object[] {org.bukkit.Particle.FLAME, null},
                new Object[] {org.bukkit.Particle.DUST, new org.bukkit.Particle.DustOptions(org.bukkit.Color.RED, 1.5f)
                },
                new Object[] {
                    org.bukkit.Particle.DUST_COLOR_TRANSITION,
                    new org.bukkit.Particle.DustTransition(org.bukkit.Color.BLUE, org.bukkit.Color.LIME, 2f)
                },
                new Object[] {org.bukkit.Particle.ITEM, new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND)
                },
                new Object[] {org.bukkit.Particle.BLOCK, stone},
                new Object[] {org.bukkit.Particle.SCULK_CHARGE, 0.5f},
                new Object[] {org.bukkit.Particle.SHRIEK, 7},
                new Object[] {org.bukkit.Particle.ENTITY_EFFECT, org.bukkit.Color.fromARGB(128, 10, 20, 30)},
                new Object[] {org.bukkit.Particle.EFFECT, new org.bukkit.Particle.Spell(org.bukkit.Color.AQUA, 0.25f)},
                new Object[] {org.bukkit.Particle.TRAIL, new org.bukkit.Particle.Trail(at, org.bukkit.Color.ORANGE, 30)
                },
                new Object[] {
                    org.bukkit.Particle.VIBRATION,
                    new org.bukkit.Vibration(new org.bukkit.Vibration.Destination.BlockDestination(at), 20)
                });
        for (Object[] c : cases) {
            var particle = (org.bukkit.Particle) c[0];
            String out;
            try {
                var options = org.bukkit.craftbukkit.CraftParticle.createParticleParam(particle, c[1]);
                out = net.minecraft.core.particles.ParticleTypes.CODEC
                        .encodeStart(ops, options)
                        .getOrThrow()
                        .toString();
                var type = org.bukkit.craftbukkit.CraftParticle.bukkitToMinecraft(particle);
                out += " back " + org.bukkit.craftbukkit.CraftParticle.minecraftToBukkit(type);
            } catch (RuntimeException e) {
                out = "failed: " + e.getClass().getSimpleName();
            }
            getLogger().info("particle " + particle + ": " + out);
        }
        try {
            org.bukkit.craftbukkit.CraftParticle.createParticleParam(org.bukkit.Particle.DUST, null);
            getLogger().info("particle dust without data: accepted");
        } catch (RuntimeException e) {
            getLogger().info("particle dust without data: " + e.getClass().getSimpleName());
        }
    }

    /** ProtocolLib's WrappedParticle, which converts through CraftParticle by reflection. */
    private void protocolLibParticles() throws ReflectiveOperationException {
        Class<?> wrapped = Class.forName("com.comphenix.protocol.wrappers.WrappedParticle");
        var create = wrapped.getMethod("create", org.bukkit.Particle.class, Object.class);
        var fromHandle = wrapped.getMethod("fromHandle", Object.class);
        for (Object[] c : List.of(
                new Object[] {org.bukkit.Particle.FLAME, null},
                new Object[] {org.bukkit.Particle.DUST, new org.bukkit.Particle.DustOptions(org.bukkit.Color.RED, 1.5f)
                },
                new Object[] {org.bukkit.Particle.BLOCK, Bukkit.createBlockData(org.bukkit.Material.OAK_PLANKS)})) {
            Object w = create.invoke(null, c[0], c[1]);
            Object handle = wrapped.getMethod("getHandle").invoke(w);
            Object back = fromHandle.invoke(null, handle);
            Object data = wrapped.getMethod("getData").invoke(back);
            getLogger()
                    .info("protocollib particle " + c[0] + ": handle "
                            + BuiltInRegistries.PARTICLE_TYPE.getKey(
                                    ((net.minecraft.core.particles.ParticleOptions) handle).getType())
                            + ", back " + wrapped.getMethod("getParticle").invoke(back) + " data "
                            + (data == null ? "none" : data.getClass().getSimpleName()));
        }
    }

    /** Bukkit's potion effect and damage types and Mojang's (ProtocolLib's converters). */
    private void converters() {
        var speed = org.bukkit.craftbukkit.potion.CraftPotionEffectType.bukkitToMinecraft(
                org.bukkit.potion.PotionEffectType.SPEED);
        var fall = org.bukkit.craftbukkit.damage.CraftDamageType.bukkitToMinecraftHolder(
                org.bukkit.damage.DamageType.FALL);
        getLogger()
                .info("converters: speed " + BuiltInRegistries.MOB_EFFECT.getKey(speed) + " back "
                        + org.bukkit.craftbukkit.potion.CraftPotionEffectType.minecraftToBukkit(speed)
                                .getKey()
                        + ", fall " + ((net.minecraft.world.damagesource.DamageType) fall.value()).msgId() + " back "
                        + org.bukkit.craftbukkit.damage.CraftDamageType.minecraftHolderToBukkit(fall)
                                .getKey());
    }

    /**
     * Registry converters and small CraftBukkit helpers plugins call (eco, Nova, InteractiveChat's DiscordSRV
     * addon, MagicSpells, MyPet, TerraformGenerator, BetterHud, BetterModel, AxMinions).
     */
    private void helpers(Player player) {
        var log = getLogger();
        var sharp = org.bukkit.craftbukkit.enchantments.CraftEnchantment.bukkitToMinecraftHolder(
                org.bukkit.enchantments.Enchantment.SHARPNESS);
        var zombie = org.bukkit.craftbukkit.entity.CraftEntityType.bukkitToMinecraftHolder(
                org.bukkit.entity.EntityType.ZOMBIE);
        var gold = org.bukkit.craftbukkit.inventory.trim.CraftTrimMaterial.bukkitToMinecraftHolder(
                org.bukkit.inventory.meta.trim.TrimMaterial.GOLD);
        var coast = org.bukkit.craftbukkit.inventory.trim.CraftTrimPattern.bukkitToMinecraftHolder(
                org.bukkit.inventory.meta.trim.TrimPattern.COAST);
        var creeper = org.bukkit.craftbukkit.block.banner.CraftPatternType.bukkitToMinecraftHolder(
                org.bukkit.block.banner.PatternType.CREEPER);
        var angry = org.bukkit.craftbukkit.entity.CraftWolf$CraftSoundVariant.bukkitToMinecraftHolder(
                org.bukkit.entity.Wolf.SoundVariant.ANGRY);
        log.info("helpers: holders " + sharp.getRegisteredName() + " " + zombie.getRegisteredName() + " "
                + gold.getRegisteredName() + " " + coast.getRegisteredName() + " " + creeper.getRegisteredName()
                + " " + angry.getRegisteredName() + "; back "
                + org.bukkit.craftbukkit.enchantments.CraftEnchantment.minecraftHolderToBukkit(sharp)
                        .getKey() + " "
                + org.bukkit.craftbukkit.entity.CraftWolf$CraftSoundVariant.minecraftHolderToBukkit(angry)
                        .getKey());
        var effect = org.bukkit.craftbukkit.potion.CraftPotionUtil.fromBukkit(new org.bukkit.potion.PotionEffect(
                org.bukkit.potion.PotionEffectType.SPEED, 200, 1, true, false, true));
        log.info("helpers: effect " + effect.getEffect().getRegisteredName() + " " + effect.getDuration() + " "
                + effect.getAmplifier() + " " + effect.isAmbient() + " " + effect.isVisible() + " "
                + effect.showIcon() + " back "
                + bukkitEffect(org.bukkit.craftbukkit.potion.CraftPotionUtil.toBukkit(effect)));
        var stack = new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND_SWORD, 1);
        stack.addEnchantment(org.bukkit.enchantments.Enchantment.SHARPNESS, 2);
        var craft = org.bukkit.craftbukkit.inventory.CraftItemStack.getCraftStack(stack);
        var template = org.bukkit.craftbukkit.inventory.CraftItemStack.asTemplate(stack);
        log.info("helpers: template " + template.item().getRegisteredName() + " x" + template.count() + " "
                + template.components().size() + " changes, clone "
                + craft.clone().getClass().getSimpleName() + " "
                + craft.clone().equals(craft));
        var pos = org.bukkit.craftbukkit.util.CraftLocation.toBlockPos(new Location(player.getWorld(), 1.5, -2.5, 3.9));
        var text = org.bukkit.craftbukkit.util.CraftChatMessage.fromStringOrNull("§cRed\nline", false);
        var lines = org.bukkit.craftbukkit.util.CraftChatMessage.fromString("§aOne\nTwo\n", false);
        log.info(
                "helpers: pos " + pos.toShortString() + ", text '" + text.getString() + "' " + lines.length + " lines '"
                        + lines[lines.length - 1].getString() + "' "
                        + org.bukkit.craftbukkit.util.CraftChatMessage.fromStringOrNull("", true));
        var random = new org.bukkit.craftbukkit.util.RandomSourceWrapper(new java.util.Random(42));
        String fork;
        try {
            fork = "forked " + random.fork().nextInt();
        } catch (UnsupportedOperationException e) {
            fork = "no fork";
        }
        log.info("helpers: random " + random.nextInt(100) + " " + random.nextLong() + " " + random.nextBoolean() + " "
                + random.nextFloat() + " " + random.nextDouble() + " " + fork);
        var list = new org.bukkit.craftbukkit.util.UnsafeList<String>();
        list.add("a");
        list.add("b");
        var craftPlayer = (org.bukkit.craftbukkit.entity.CraftPlayer) player;
        player.setHealthScale(40);
        float scaled = craftPlayer.getScaledHealth();
        player.setHealthScaled(false);
        log.info("helpers: list " + list + ", scaled health " + scaled + " plain " + craftPlayer.getScaledHealth()
                + ", channels " + craftPlayer.channels().containsAll(player.getListeningPluginChannels()));
    }

    private static String bukkitEffect(org.bukkit.potion.PotionEffect e) {
        return e.getType().getKey() + " " + e.getDuration() + " " + e.getAmplifier() + " " + e.isAmbient() + " "
                + e.hasParticles() + " " + e.hasIcon();
    }

    /**
     * Trim materials as CraftTrimMaterial (InteractiveChatDiscordSrvAddon), Paper's AdventureComponent
     * (scoreboard-library), the world's Mojang entities (RoseStacker), CraftServer.reloadCount (Nova)
     * and the class ProAntiTab looks up to tell Paper from Spigot.
     */
    private void extras(World world, Player player) throws ReflectiveOperationException {
        var log = getLogger();
        var gold = (net.minecraft.world.item.equipment.trim.TrimMaterial)
                ((org.bukkit.craftbukkit.inventory.trim.CraftTrimMaterial)
                                org.bukkit.inventory.meta.trim.TrimMaterial.GOLD)
                        .getHandle();
        log.info("extras: trim " + gold.description().getContents() + " "
                + gold.description().getStyle().getColor());
        var adventure = net.kyori.adventure.text.Component.text(
                        "Hi", net.kyori.adventure.text.format.NamedTextColor.RED)
                .append(net.kyori.adventure.text.Component.text("!"));
        var wrapped = new io.papermc.paper.adventure.AdventureComponent(adventure);
        log.info("extras: adventure '" + wrapped.getString() + "' "
                + wrapped.getStyle().getColor() + " "
                + wrapped.getSiblings().size() + " siblings, same "
                + (io.papermc.paper.adventure.PaperAdventure.asAdventure(wrapped) == adventure) + ", equal "
                + wrapped.equals(io.papermc.paper.adventure.PaperAdventure.asVanilla(adventure)));
        Zombie zombie = world.spawn(new Location(world, 7.5, 200, -2.5), Zombie.class, z -> z.setAI(false));
        try {
            Object mob = handle(zombie);
            boolean found = false;
            for (Entity e : ((org.bukkit.craftbukkit.CraftWorld) world).getNMSEntities()) {
                found |= e == mob;
            }
            log.info("extras: nms entities have the zombie " + found);
        } finally {
            zombie.remove();
        }
        var made = ((org.bukkit.craftbukkit.CraftWorld) world)
                .createEntity(new Location(world, 2.5, 201, 1.5, 90, 10), org.bukkit.entity.ArmorStand.class, false);
        var mob = ((org.bukkit.craftbukkit.CraftWorld) world)
                .createEntity(new Location(world, 3.5, 201, 1.5), Zombie.class, true);
        log.info("extras: created " + BuiltInRegistries.ENTITY_TYPE.getKey(made.getType()) + " at " + made.getX() + " "
                + made.getY() + " " + made.getZ() + " " + made.getYRot() + " " + made.getXRot() + ", in world "
                + (Bukkit.getEntity(made.getUUID()) != null) + ", "
                + BuiltInRegistries.ENTITY_TYPE.getKey(mob.getType())
                + " in world " + (Bukkit.getEntity(mob.getUUID()) != null));
        log.info("extras: reloads "
                + Bukkit.getServer().getClass().getField("reloadCount").getInt(Bukkit.getServer()) + ", paper metrics "
                + Class.forName("com.destroystokyo.paper.Metrics").getSimpleName());
    }

    /**
     * Internals of lower ranked plugins: AsyncCatcher (Craftorithm), RandomWrapper (ore-control),
     * CraftLocation of Vec3i/Vec3 and PaperAdventure's serializer, CraftStructureType (ValhallaMMO),
     * EvenMoreFish's item JSON read back by MCUtil, and the scheduler class Towny looks for.
     */
    private void lowerRanked() {
        var log = getLogger();
        org.spigotmc.AsyncCatcher.catchOp("on the main thread");
        String off;
        try {
            java.util.concurrent.CompletableFuture.runAsync(() -> org.spigotmc.AsyncCatcher.catchOp("Recipe Add"))
                    .join();
            off = "passed";
        } catch (java.util.concurrent.CompletionException e) {
            off = e.getCause().getMessage();
        }
        var random = new org.bukkit.craftbukkit.util.RandomSourceWrapper.RandomWrapper(
                net.minecraft.util.RandomSource.create(42));
        log.info("lower: async " + off + ", random " + random.nextInt(1000) + " " + random.nextInt(5, 9) + " "
                + random.nextLong() + " " + random.nextBoolean());
        var at = org.bukkit.craftbukkit.util.CraftLocation.toBukkit(new net.minecraft.core.Vec3i(1, 2, 3));
        var vec = org.bukkit.craftbukkit.util.CraftLocation.toBukkit(new net.minecraft.world.phys.Vec3(1.5, 2, 3));
        var text = net.kyori.adventure.text.Component.text("Hi", net.kyori.adventure.text.format.NamedTextColor.RED);
        var serializer = io.papermc.paper.adventure.PaperAdventure.WRAPPER_AWARE_SERIALIZER;
        log.info("lower: locations " + at.getX() + " " + at.getY() + " " + at.getZ() + " " + vec.getX() + " "
                + (at.getWorld() == null) + ", text '"
                + serializer.serialize(text).getString() + "' back "
                + serializer.deserialize(serializer.serialize(text)).equals(text) + ", empty '"
                + io.papermc.paper.adventure.PaperAdventure.asVanillaNullToEmpty(null)
                        .getString() + "'");
        var jigsaw = org.bukkit.craftbukkit.generator.structure.CraftStructureType.minecraftToBukkit(
                net.minecraft.world.level.levelgen.structure.StructureType.JIGSAW);
        var item = new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND_SWORD, 1);
        item.editMeta(m -> m.customName(net.kyori.adventure.text.Component.text("Fish")));
        String json = org.bukkit.craftbukkit.util.CraftMagicNumbers.INSTANCE
                .serializeItemAsJson(item)
                .toString();
        net.minecraft.nbt.CompoundTag tag;
        try {
            tag = net.minecraft.nbt.TagParser.parseCompoundFully(json);
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            throw new IllegalStateException(e);
        }
        var back = io.papermc.paper.util.MCUtil.deserializeItem(tag);
        log.info("lower: structure " + jigsaw.getKey() + ", item " + back.getType() + " " + back.getAmount() + " "
                + back.isSimilar(item) + ", async scheduler "
                + (Bukkit.getAsyncScheduler()
                        instanceof io.papermc.paper.threadedregions.scheduler.FoliaAsyncScheduler));
    }

    /**
     * The plugin's waiting tasks counted as MagicSpells does: the global scheduler's {@code
     * tasksByDeadline} and the entity task lists of {@code MinecraftServer.entitySchedulerTickList},
     * read through private VarHandles; before and after cancelling them.
     */
    private void schedulers(Player player) throws ReflectiveOperationException {
        var global = Bukkit.getGlobalRegionScheduler().runDelayed(this, t -> {}, 200);
        var repeating = Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, t -> {}, 200, 20);
        var own = player.getScheduler().runDelayed(this, t -> {}, null, 200);
        getLogger().info("schedulers: waiting global " + globalTasks() + " entity " + entityTasks());
        global.cancel();
        repeating.cancel();
        own.cancel();
        getLogger().info("schedulers: cancelled global " + globalTasks() + " entity " + entityTasks());
    }

    private long globalTasks() throws ReflectiveOperationException {
        var type = io.papermc.paper.threadedregions.scheduler.FoliaGlobalRegionScheduler.class;
        var lookup = java.lang.invoke.MethodHandles.privateLookupIn(type, java.lang.invoke.MethodHandles.lookup());
        var tasks = (it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<?>)
                lookup.findVarHandle(type, "tasksByDeadline", it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap.class)
                        .get((Object) Bukkit.getGlobalRegionScheduler());
        return tasks.values().stream()
                .flatMap(l -> ((List<?>) l).stream())
                .filter(t -> ((io.papermc.paper.threadedregions.scheduler.ScheduledTask) t).getOwningPlugin() == this)
                .count();
    }

    private long entityTasks() throws ReflectiveOperationException {
        var type = Class.forName("io.papermc.paper.threadedregions.EntityScheduler");
        var lookup = java.lang.invoke.MethodHandles.privateLookupIn(type, java.lang.invoke.MethodHandles.lookup());
        var delayed =
                lookup.findVarHandle(type, "oneTimeDelayed", it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap.class);
        var executing = lookup.findVarHandle(type, "currentlyExecuting", java.util.ArrayDeque.class);
        var run = lookup.findVarHandle(
                lookup.findClass("io.papermc.paper.threadedregions.EntityScheduler$ScheduledTask"),
                "run",
                java.util.function.Consumer.class);
        var server = net.minecraft.server.MinecraftServer.class;
        Object list = server.getField("entitySchedulerTickList")
                .get(server.getMethod("getServer").invoke(null));
        Object[] all = (Object[]) list.getClass().getMethod("getAllSchedulers").invoke(list);
        long count = 0;
        for (Object scheduler : all) {
            List<Object> tasks = new java.util.ArrayList<>();
            for (Object l : ((it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<?>) delayed.get(scheduler)).values()) {
                tasks.addAll((List<?>) l);
            }
            tasks.addAll((java.util.ArrayDeque<?>) executing.get(scheduler));
            for (Object t : tasks) {
                if (((io.papermc.paper.threadedregions.scheduler.ScheduledTask) run.get(t)).getOwningPlugin() == this) {
                    count++;
                }
            }
        }
        return count;
    }

    /** Spigot's tracking range of an entity for the range Vanilla gives its type (BetterStructures, EliteMobs). */
    private void tracking(World world) throws ReflectiveOperationException {
        Zombie zombie = world.spawn(new Location(world, 6.5, 200, -2.5), Zombie.class, z -> z.setAI(false));
        try {
            Entity mob = (Entity) handle(zombie);
            int vanilla = mob.getType().clientTrackingRange() * 16;
            getLogger()
                    .info("tracking: zombie " + vanilla + " -> "
                            + org.spigotmc.TrackingRange.getEntityTrackingRange(mob, vanilla));
        } finally {
            zombie.remove();
        }
    }

    /** Classes plugins look up by name to choose their way (PacketEvents, ViaVersion, DiscordSRV, EssentialsX). */
    private void names() throws ReflectiveOperationException {
        Class<?> events = Class.forName("io.papermc.paper.network.ConnectionEvent");
        getLogger()
                .info("names: connection events " + java.util.Arrays.toString(events.getEnumConstants())
                        + ", compression "
                        + events.getDeclaredField("COMPRESSION_THRESHOLD_SET").get(null));
        Class.forName("io.papermc.paper.commands.FeedbackForwardingSender");
        Class.forName("io.papermc.paper.adventure.providers.ComponentLoggerProviderImpl");
        List<String> feedback = new java.util.ArrayList<>();
        var sender = Bukkit.createCommandSender(
                c -> feedback.add(net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                        .serialize(c)));
        sender.sendMessage(net.kyori.adventure.text.Component.text("forwarded"));
        getLogger().info("names: feedback sender " + sender.getName() + " got " + feedback);
        getComponentLogger().info(net.kyori.adventure.text.Component.text("names: component logger"));
    }

    /**
     * A Bukkit inventory opened as a Mojang menu under a title of the plugin's own, as Bookshelf and TPort
     * do: a diamond in its first slot for the client to take.
     */
    private void openContainer(Player player) throws ReflectiveOperationException {
        clicks.clear();
        container = Bukkit.createInventory(null, 9);
        container.setItem(0, new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND, 3));
        var who = (net.minecraft.server.level.ServerPlayer) handle(player);
        // Paper's ServerPlayer.nextContainerCounter() returns the id and initMenu is public there.
        var lookup = java.lang.invoke.MethodHandles.publicLookup();
        int id;
        try {
            id = (int) lookup.findVirtual(
                            net.minecraft.server.level.ServerPlayer.class,
                            "nextContainerCounter",
                            java.lang.invoke.MethodType.methodType(int.class))
                    .invoke(who);
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
        var menu = new CraftContainer(container, who, id);
        who.connection.send(new net.minecraft.network.protocol.game.ClientboundOpenScreenPacket(
                menu.containerId,
                CraftContainer.getNotchInventoryType(container),
                net.minecraft.network.chat.Component.literal("Internals menu")));
        who.containerMenu = menu;
        net.minecraft.server.level.ServerPlayer.class
                .getMethod("initMenu", net.minecraft.world.inventory.AbstractContainerMenu.class)
                .invoke(who, menu);
        getLogger()
                .info("container: open " + (player.getOpenInventory().getTopInventory() == container) + ", "
                        + menu.slots.size() + " slots, top "
                        + menu.getSlot(0).getItem().getCount() + " "
                        + BuiltInRegistries.ITEM.getKey(
                                menu.getSlot(0).getItem().getItem()));
    }

    /**
     * A menu a plugin assigns without telling the client (TPort's packet finds no method to send with): it
     * is the open inventory all the same. The stack the cursor held is neither lost nor doubled.
     */
    private void hiddenContainer(Player player) throws ReflectiveOperationException {
        container = Bukkit.createInventory(null, 9);
        container.setItem(0, new org.bukkit.inventory.ItemStack(org.bukkit.Material.EMERALD, 3));
        var who = (net.minecraft.server.level.ServerPlayer) handle(player);
        who.getInventory();
        player.setItemOnCursor(new org.bukkit.inventory.ItemStack(org.bukkit.Material.GOLD_INGOT, 5));
        Bukkit.getScheduler()
                .runTaskLater(
                        this,
                        () -> {
                            var menu = new CraftContainer(container, who, 77);
                            who.containerMenu = menu;
                            try {
                                net.minecraft.server.level.ServerPlayer.class
                                        .getMethod(
                                                "initMenu", net.minecraft.world.inventory.AbstractContainerMenu.class)
                                        .invoke(who, menu);
                            } catch (ReflectiveOperationException e) {
                                throw new IllegalStateException(e);
                            }
                            getLogger()
                                    .info("hidden: open "
                                            + (player.getOpenInventory().getTopInventory() == container));
                        },
                        5);
    }

    private void hiddenAfter(Player player) {
        var cursor = player.getItemOnCursor();
        getLogger()
                .info("hidden after: open "
                        + (player.getOpenInventory().getTopInventory() == container) + ", gold "
                        + (player.getInventory().all(org.bukkit.Material.GOLD_INGOT).values().stream()
                                        .mapToInt(org.bukkit.inventory.ItemStack::getAmount)
                                        .sum()
                                + (cursor.getType() == org.bukkit.Material.GOLD_INGOT ? cursor.getAmount() : 0)));
        player.setItemOnCursor(null);
        player.getInventory().remove(org.bukkit.Material.GOLD_INGOT);
    }

    /** An item's name and lore set through CraftMetaItem's fields, as triumph-gui and TPort do. */
    private void metaTexts() throws ReflectiveOperationException {
        Class<?> type = Class.forName("org.bukkit.craftbukkit.inventory.CraftMetaItem");
        var name = type.getDeclaredField("displayName");
        var lore = type.getDeclaredField("lore");
        name.setAccessible(true);
        lore.setAccessible(true);
        var stack = new org.bukkit.inventory.ItemStack(org.bukkit.Material.PAPER);
        var meta = stack.getItemMeta();
        name.set(meta, org.bukkit.craftbukkit.util.CraftChatMessage.fromJSON("{\"text\":\"Named\",\"color\":\"red\"}"));
        lore.set(
                meta,
                new java.util.ArrayList<>(java.util.List.of(org.bukkit.craftbukkit.util.CraftChatMessage.fromJSON(
                        "{\"translate\":\"block.minecraft.stone\"}"))));
        stack.setItemMeta(meta);
        var read = stack.getItemMeta();
        getLogger()
                .info("metatexts: " + name.getType().getName() + ", " + read.displayName() + ", " + read.lore() + ", "
                        + ((net.minecraft.network.chat.Component) name.get(read)).getString() + ", "
                        + ((java.util.List<?>) lore.get(read)).size());
    }

    private boolean opensOnClick;

    /** A plugin's menu opens over the own inventory while its cursor holds a stack, at once or in the next click's event. */
    private void carried(Player player, boolean inEvent) throws ReflectiveOperationException {
        player.getInventory().clear();
        for (var item : player.getWorld().getEntitiesByClass(org.bukkit.entity.Item.class)) {
            item.remove();
        }
        player.setItemOnCursor(new org.bukkit.inventory.ItemStack(org.bukkit.Material.GOLD_INGOT, 5));
        opensOnClick = inEvent;
        if (!inEvent) {
            openContainer(player);
        }
    }

    /** The gold the player has: the inventory, the cursor and what lies on the ground. */
    private void carriedAfter(Player player) {
        int gold = java.util.stream.Stream.concat(
                        java.util.stream.Stream.concat(
                                java.util.Arrays.stream(player.getInventory().getContents()),
                                java.util.stream.Stream.of(player.getItemOnCursor())),
                        player.getWorld().getEntitiesByClass(org.bukkit.entity.Item.class).stream()
                                .map(org.bukkit.entity.Item::getItemStack))
                .filter(i -> i != null && i.getType() == org.bukkit.Material.GOLD_INGOT)
                .mapToInt(org.bukkit.inventory.ItemStack::getAmount)
                .sum();
        getLogger().info("carried after: gold " + gold);
    }

    /** What the container and the player hold after the client's clicks, and what the listeners saw. */
    private void containerAfter(Player player) {
        getLogger()
                .info("container after: inventory "
                        + java.util.Arrays.stream(container.getContents())
                                .map(i -> i == null || i.isEmpty() ? "-" : i.getType() + "x" + i.getAmount())
                                .toList()
                        + ", player diamonds "
                        + player.getInventory().all(org.bukkit.Material.DIAMOND).values().stream()
                                .mapToInt(org.bukkit.inventory.ItemStack::getAmount)
                                .sum()
                        + ", cursor " + player.getItemOnCursor().getType() + ", events " + clicks);
    }

    /** ProtocolLib's converter of trade lists: Bukkit's recipes to Mojang's offers and back. */
    private void merchant() throws ReflectiveOperationException {
        var named = new org.bukkit.inventory.ItemStack(org.bukkit.Material.BOOK, 2);
        named.editMeta(m -> m.displayName(net.kyori.adventure.text.Component.text("Ledger")));
        var recipe = new org.bukkit.inventory.MerchantRecipe(
                new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND, 3), 3, 12, false, 5, 0.2f, 4, -2, true);
        recipe.addIngredient(new org.bukkit.inventory.ItemStack(org.bukkit.Material.EMERALD, 7));
        recipe.addIngredient(named);
        var craft = org.bukkit.craftbukkit.inventory.CraftMerchantRecipe.fromBukkit(recipe);
        getLogger()
                .info("merchant same recipe: "
                        + (org.bukkit.craftbukkit.inventory.CraftMerchantRecipe.fromBukkit(craft) == craft));
        net.minecraft.world.item.trading.MerchantOffer offer = craft.toMinecraft();
        getLogger().info("merchant offer: " + offer(offer));
        getLogger().info("merchant back: " + recipe(asBukkit(offer)));
        var single = new org.bukkit.inventory.MerchantRecipe(
                new org.bukkit.inventory.ItemStack(org.bukkit.Material.APPLE), 1);
        single.addIngredient(new org.bukkit.inventory.ItemStack(org.bukkit.Material.EMERALD));
        getLogger()
                .info("merchant single: "
                        + offer(org.bukkit.craftbukkit.inventory.CraftMerchantRecipe.fromBukkit(single)
                                .toMinecraft()));
        var mojang = new net.minecraft.world.item.trading.MerchantOffer(
                new net.minecraft.world.item.trading.ItemCost(net.minecraft.world.item.Items.EMERALD, 5),
                java.util.Optional.empty(),
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SADDLE),
                1,
                10,
                2,
                0.05f);
        getLogger().info("merchant from mojang: " + recipe(asBukkit(mojang)));
        try {
            org.bukkit.craftbukkit.inventory.CraftMerchantRecipe.fromBukkit(new org.bukkit.inventory.MerchantRecipe(
                            new org.bukkit.inventory.ItemStack(org.bukkit.Material.APPLE), 1))
                    .toMinecraft();
            getLogger().info("merchant no ingredients: made");
        } catch (IllegalStateException e) {
            getLogger().info("merchant no ingredients: " + e.getMessage());
        }
    }

    private static org.bukkit.inventory.MerchantRecipe asBukkit(net.minecraft.world.item.trading.MerchantOffer offer)
            throws ReflectiveOperationException {
        return (org.bukkit.inventory.MerchantRecipe)
                offer.getClass().getMethod("asBukkit").invoke(offer);
    }

    private static String offer(net.minecraft.world.item.trading.MerchantOffer o) throws ReflectiveOperationException {
        return "a=" + cost(o.getItemCostA()) + " b=" + o.getItemCostB().map(InternalsPlugin::cost) + " result="
                + o.getResult() + " uses="
                + o.getUses() + "/" + o.getMaxUses() + " exp=" + o.shouldRewardExp() + " xp=" + o.getXp()
                + " multiplier=" + o.getPriceMultiplier() + " demand=" + o.getDemand() + " special="
                + o.getSpecialPriceDiff() + " ignoreDiscounts="
                + o.getClass().getField("ignoreDiscounts").getBoolean(o);
    }

    /** A trade's cost: its item and count, its name and whether it takes the plain item and the named one. */
    private static String cost(net.minecraft.world.item.trading.ItemCost c) {
        var named = new net.minecraft.world.item.ItemStack(c.item(), c.count());
        named.set(
                net.minecraft.core.component.DataComponents.CUSTOM_NAME,
                net.minecraft.network.chat.Component.literal("Ledger"));
        var name = c.itemStack().get(net.minecraft.core.component.DataComponents.CUSTOM_NAME);
        return c.item().getRegisteredName() + "x" + c.count() + (name == null ? "" : " '" + name.getString() + "'")
                + " plain=" + c.test(new net.minecraft.world.item.ItemStack(c.item(), c.count())) + " named="
                + c.test(named);
    }

    private static String recipe(org.bukkit.inventory.MerchantRecipe r) {
        return r.getClass().getSimpleName() + " ingredients="
                + r.getIngredients().stream().map(InternalsPlugin::stack).toList() + " result=" + stack(r.getResult())
                + " uses=" + r.getUses() + "/" + r.getMaxUses() + " exp=" + r.hasExperienceReward() + " xp="
                + r.getVillagerExperience() + " multiplier=" + r.getPriceMultiplier() + " demand=" + r.getDemand()
                + " special=" + r.getSpecialPrice() + " ignoreDiscounts=" + r.shouldIgnoreDiscounts();
    }

    private static String stack(org.bukkit.inventory.ItemStack s) {
        return s.getType() + "x" + s.getAmount()
                + (s.hasItemMeta() && s.getItemMeta().hasDisplayName()
                        ? " '"
                                + net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                                        .serialize(s.getItemMeta().displayName())
                                + "'"
                        : "");
    }

    /** Axiom's placing: its own block states of the blocks it places, in the place events. */
    private void placing(World world, ServerLevel level, Player player) throws ReflectiveOperationException {
        var pos = new BlockPos(2, 200, -2);
        var state = (org.bukkit.block.BlockState) (Object)
                new PlacingState(world, pos, net.minecraft.world.level.block.Blocks.OAK_LOG.defaultBlockState());
        getLogger()
                .info("placing state: " + state.getType() + " at " + state.getX() + "," + state.getY() + ","
                        + state.getZ() + " in " + state.getWorld().getName() + ", data "
                        + state.getBlockData().getAsString() + ", placed " + state.isPlaced() + ", block now "
                        + world.getBlockAt(2, 200, -2).getType());
        var who = (net.minecraft.world.entity.player.Player) handle(player);
        twice(
                "placing multi",
                () -> CraftEventFactory.callBlockMultiPlaceEvent(
                        level, who, InteractionHand.MAIN_HAND, List.of(state), new BlockPos(2, 199, -2)));
        twice(
                "placing single",
                () -> CraftEventFactory.callBlockPlaceEvent(
                        level, who, InteractionHand.MAIN_HAND, state, new BlockPos(2, 199, -2)));
        getLogger().info("placing block after: " + world.getBlockAt(2, 200, -2).getType());
    }

    /** CoordinateOffset's refresh of a chunk for a player. */
    private void refresh(World world, Player player) throws ReflectiveOperationException {
        var chunk = (org.bukkit.craftbukkit.CraftChunk) world.getChunkAt(0, -1);
        // By name: Paper's server class, not among the classes this plugin is compiled against.
        Class.forName("io.papermc.paper.FeatureHooks")
                .getMethod("sendChunkRefreshPackets", List.class, net.minecraft.world.level.chunk.LevelChunk.class)
                .invoke(
                        null,
                        List.of(handle(player)),
                        chunk.getHandle(net.minecraft.world.level.chunk.status.ChunkStatus.FULL));
        getLogger().info("refresh: sent chunk " + chunk.getX() + "," + chunk.getZ());
    }

    /** A plugin's class, loaded by that plugin. */
    private static Class<?> pluginClass(String plugin, String name) throws ClassNotFoundException {
        return Class.forName(
                name,
                true,
                Bukkit.getPluginManager().getPlugin(plugin).getClass().getClassLoader());
    }

    /**
     * The CommandAPI's block state and loot table arguments (its NMS code makes the state with
     * CraftBlockStates.getBlockState, loads the data with CraftBlockEntityState.loadData and
     * looks the table up with CraftLootTable.minecraftToBukkit): registers /itcapi while the
     * plugin enables, as plugins register theirs, and the command reports what it got.
     */
    private void commandApi() throws ReflectiveOperationException {
        Class<?> command = pluginClass("CommandAPI", "dev.jorel.commandapi.CommandAPICommand");
        Class<?> executor = pluginClass("CommandAPI", "dev.jorel.commandapi.executors.CommandExecutor");
        Class<?> arguments = pluginClass("CommandAPI", "dev.jorel.commandapi.executors.CommandArguments");
        Class<?> types = pluginClass("CommandAPI", "dev.jorel.commandapi.executors.ExecutorType");
        Object block = pluginClass("CommandAPI", "dev.jorel.commandapi.arguments.BlockStateArgument")
                .getConstructor(String.class)
                .newInstance("block");
        Object loot = pluginClass("CommandAPI", "dev.jorel.commandapi.arguments.LootTableArgument")
                .getConstructor(String.class)
                .newInstance("loot");
        java.lang.reflect.Method get = arguments.getMethod("get", String.class);
        Object run = java.lang.reflect.Proxy.newProxyInstance(
                executor.getClassLoader(), new Class<?>[] {executor}, (proxy, method, args) -> {
                    if (method.isDefault()) {
                        return java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, args);
                    }
                    if (method.getName().equals("run") && args.length == 2) {
                        report((BlockState) get.invoke(args[1], "block"), (LootTable) get.invoke(args[1], "loot"));
                        return null;
                    }
                    return switch (method.getName()) {
                        case "hashCode" -> System.identityHashCode(proxy);
                        case "equals" -> proxy == args[0];
                        default -> "itcapi executor";
                    };
                });
        Object cmd = command.getConstructor(String.class).newInstance("itcapi");
        cmd = command.getMethod("withArguments", List.class).invoke(cmd, List.of(block, loot));
        cmd = command.getMethod("executes", executor, types.arrayType())
                .invoke(cmd, run, java.lang.reflect.Array.newInstance(types, 0));
        // In the CommandAPI's own namespace: commands of another one make its 26.3 internals look up
        // Mojang's Commands.getDispatcher() on the next command rebuild, which 26.4 has not.
        command.getMethod("register", String.class).invoke(cmd, "commandapi");
        getLogger().info("capi registered");
    }

    private void report(BlockState state, LootTable table) {
        getLogger()
                .info("capi block " + state.getBlockData().getAsString() + " at " + state.getX() + ","
                        + state.getY() + "," + state.getZ() + ", placed " + state.isPlaced() + ", tile "
                        + (state instanceof TileState) + ", name "
                        + (state instanceof Nameable n && n.customName() != null
                                ? PlainTextComponentSerializer.plainText().serialize(n.customName())
                                : "none")
                        + "; loot " + (table == null ? "none" : table.getKey()));
    }
}
