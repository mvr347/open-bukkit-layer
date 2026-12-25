// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.clientviews;

import java.net.URI;
import java.text.MessageFormat;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;
import net.kyori.adventure.translation.TranslationStore;
import org.bukkit.Bukkit;
import org.bukkit.EntityEffect;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.ServerLinks;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.bukkit.block.Sign;
import org.bukkit.block.TileState;
import org.bukkit.block.sign.Side;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarFlag;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.map.MapCanvas;
import org.bukkit.map.MapRenderer;
import org.bukkit.map.MapView;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

/**
 * The per-player views plugins use, step by step from the console ({@code cv <step>}): bot b
 * (pt00001) sees a boss bar, a scoreboard of the plugin and a world border of its own, changes of
 * them, and one-shot effects; the scenario test compares what the bots got on both servers.
 */
public final class ClientViewsPlugin extends JavaPlugin implements Listener {
    /** A skin for the {@code textures} property (Base64 JSON). */
    private static final String SKIN =
            "eyJ0ZXh0dXJlcyI6eyJTS0lOIjp7InVybCI6Imh0dHA6Ly90ZXh0dXJlcy5taW5lY3JhZnQubmV0L3Rl"
                + "eHR1cmUvMzFmNDc3ZWIxYTdiZWVlNjMxYzJjYTY0ZDA2ZjhmNjhmYTkzYTMzODZkMDQ0NTJhYjI3ZjQzYWNkZjFiNjBjYiJ9fX0=";

    private BossBar bar;
    private Scoreboard board;
    private WorldBorder border;
    private TranslationStore.StringBased<MessageFormat> translations;
    /** What {@link #onJoin} does with the players that join. */
    private String onJoin = "";

    private static Player player(String name) {
        Player p = Bukkit.getPlayerExact(name);
        if (p == null) {
            throw new IllegalStateException(name + " is not online");
        }
        return p;
    }

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    /** What plugins do in their join listener, as {@code cv join:<what>} chose, to the scenario's guests. */
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        if (p.getName().startsWith("pt")) {
            return;
        }
        Location at = new Location(Bukkit.getWorlds().get(0), 0.5, 200, 2.5);
        switch (onJoin) {
            case "command" ->
                Bukkit.dispatchCommand(
                        Bukkit.getConsoleSender(),
                        "execute in minecraft:overworld run tp " + p.getName() + " 0.5 200 2.5");
            case "give" -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "give " + p.getName() + " stone 1");
            case "teleport" -> p.teleport(at);
            case "nether" -> p.teleport(new Location(Bukkit.getWorlds().get(1), 0.5, 200, 2.5));
            case "hide" -> {
                player("pt00000").hidePlayer(this, p);
                p.hidePlayer(this, player("pt00001"));
            }
            case "hideshow" -> {
                player("pt00000").hidePlayer(this, p);
                player("pt00000").showPlayer(this, p);
            }
            case "name" -> {
                p.playerListName(Component.text("[J] " + p.getName()));
                p.setPlayerListOrder(5);
            }
            case "skin" -> {
                com.destroystokyo.paper.profile.PlayerProfile profile = p.getPlayerProfile();
                profile.setProperty(new com.destroystokyo.paper.profile.ProfileProperty("textures", SKIN));
                p.setPlayerProfile(profile);
            }
            case "menu" -> p.openInventory(Bukkit.createInventory(null, 9, Component.text("Join menu")));
            case "kick" -> p.kick(Component.text("Not today"));
            default -> {}
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length != 1) {
            return false;
        }
        if (args[0].startsWith("join:")) {
            onJoin = args[0].substring(5);
            return true;
        }
        if (args[0].equals("players")) {
            Player b = Bukkit.getPlayerExact("pt00001");
            getLogger()
                    .info("bar players: " + names(bar.getPlayers()) + ", b online: " + (b != null)
                            + (b == null
                                    ? ""
                                    : ", board of b: " + (b.getScoreboard() == board ? "plugin" : "other")
                                            + ", border of b: "
                                            + (b.getWorldBorder() == null
                                                    ? "none"
                                                    : b.getWorldBorder().getSize())));
            return true;
        }
        Player a = player("pt00000");
        Player b = player("pt00001");
        switch (args[0]) {
            case "bar" -> {
                bar = Bukkit.createBossBar("Scenario Bar", BarColor.RED, BarStyle.SOLID);
                bar.setProgress(0.5);
                bar.addPlayer(b);
            }
            case "bar2" -> {
                bar.setProgress(0.25);
                bar.setTitle("Scenario Bar 2");
                bar.setColor(BarColor.BLUE);
                bar.setStyle(BarStyle.SEGMENTED_10);
                bar.addFlag(BarFlag.DARKEN_SKY);
            }
            case "barhide" -> bar.removePlayer(b);
            case "board" -> {
                board = Bukkit.getScoreboardManager().getNewScoreboard();
                Objective side = board.registerNewObjective("side", Criteria.DUMMY, Component.text("Side"));
                side.setDisplaySlot(DisplaySlot.SIDEBAR);
                side.getScore("line1").setScore(3);
                side.getScore("line2").setScore(7);
                Team red = board.registerNewTeam("red");
                red.prefix(Component.text("[R] "));
                red.color(NamedTextColor.RED);
                red.addEntry("pt00001");
                b.setScoreboard(board);
            }
            case "board2" -> {
                Objective side = board.getObjective("side");
                side.displayName(Component.text("Side 2"));
                side.getScore("line1").setScore(5);
                board.resetScores("line2");
                Team red = board.getTeam("red");
                red.suffix(Component.text(" !"));
                red.removeEntry("pt00001");
                board.registerNewTeam("blue").addEntry("pt00000");
                board.registerNewObjective("below", Criteria.DUMMY, Component.text("hp"))
                        .setDisplaySlot(DisplaySlot.BELOW_NAME);
            }
            case "boardmain" -> b.setScoreboard(Bukkit.getScoreboardManager().getMainScoreboard());
            case "border" -> {
                border = Bukkit.createWorldBorder();
                border.setCenter(10, 10);
                border.setSize(50);
                border.setWarningDistance(3);
                border.setWarningTimeTicks(400);
                b.setWorldBorder(border);
            }
            case "border2" -> {
                border.setSize(80);
                border.setCenter(-20, 5);
            }
            case "bordernull" -> b.setWorldBorder(null);
            // Who sees whom (Entity.getTrackedBy): the one-shot effects reach the other player
            // only through it.
            case "tracked" ->
                getLogger()
                        .info("tracked: a by " + names(List.copyOf(a.getTrackedBy())) + ", b by "
                                + names(List.copyOf(b.getTrackedBy())));
            case "shots" -> shots(a, b);
            case "swing" -> a.swingMainHand();
            case "translated" -> translated(b);
            case "translatedkick" -> b.kick(Component.translatable("cv.kick"));
            case "translatedchest" -> translatedChest(b);
            default -> {
                return false;
            }
        }
        return true;
    }

    /**
     * Texts with keys of a translation the plugin registers with Adventure's global translator, in
     * every place Paper renders them for b's locale (and the console's).
     */
    private void translated(Player b) {
        if (translations == null) {
            translations = TranslationStore.messageFormat(Key.key("openbukkitclientviews", "texts"));
            for (String key : List.of(
                    "bar",
                    "side",
                    "prefix",
                    "menu",
                    "header",
                    "broadcast",
                    "item",
                    "log",
                    "console",
                    "kick",
                    "mob",
                    "frame")) {
                translations.register("cv." + key, Locale.US, new MessageFormat("Translated " + key));
            }
            GlobalTranslator.translator().addSource(translations);
        }
        b.showBossBar(net.kyori.adventure.bossbar.BossBar.bossBar(
                Component.translatable("cv.bar"),
                0.5f,
                net.kyori.adventure.bossbar.BossBar.Color.GREEN,
                net.kyori.adventure.bossbar.BossBar.Overlay.PROGRESS));
        Scoreboard tb = Bukkit.getScoreboardManager().getNewScoreboard();
        tb.registerNewObjective("tside", Criteria.DUMMY, Component.translatable("cv.side"))
                .setDisplaySlot(DisplaySlot.SIDEBAR);
        Team team = tb.registerNewTeam("tteam");
        team.prefix(Component.translatable("cv.prefix"));
        team.addEntry("pt00001");
        b.setScoreboard(tb);
        b.sendPlayerListHeader(Component.translatable("cv.header"));
        Bukkit.broadcast(Component.translatable("cv.broadcast"));
        ItemStack stack = new ItemStack(Material.STONE);
        stack.editMeta(m -> m.displayName(Component.translatable("cv.item")));
        org.bukkit.inventory.Inventory menu = Bukkit.createInventory(null, 9, Component.translatable("cv.menu"));
        menu.setItem(0, stack);
        b.openInventory(menu);
        // A named mob and an item frame with a named item (entity data) in b's sight.
        World world = b.getWorld();
        Location at = b.getLocation().getBlock().getLocation();
        world.spawn(at.clone().add(3, 0, 0), org.bukkit.entity.Pig.class, pig -> {
            pig.setAI(false);
            pig.customName(Component.translatable("cv.mob"));
            pig.setCustomNameVisible(true);
        });
        world.getBlockAt(at.clone().add(-3, 0, 0)).setType(Material.STONE);
        ItemStack framed = new ItemStack(Material.STONE);
        framed.editMeta(m -> m.displayName(Component.translatable("cv.frame")));
        world.spawn(at.clone().add(-2, 0, 0), org.bukkit.entity.ItemFrame.class, frame -> {
            frame.setFacingDirection(org.bukkit.block.BlockFace.EAST, true);
            frame.setItem(framed);
        });
        getComponentLogger().info(Component.translatable("cv.log"));
        Bukkit.getConsoleSender().sendMessage(Component.translatable("cv.console"));
        getLogger()
                .info("plain: "
                        + PlainTextComponentSerializer.plainText().serialize(Component.translatable("cv.item")));
    }

    /** A chest with an item named by a translation key, opened for b. */
    private void translatedChest(Player b) {
        Block block = b.getLocation().getBlock().getRelative(0, 0, 3);
        block.setType(Material.CHEST);
        ItemStack named = new ItemStack(Material.STONE);
        named.editMeta(m -> m.displayName(Component.translatable("cv.chest")));
        org.bukkit.block.Chest chest = (org.bukkit.block.Chest) block.getState();
        chest.getBlockInventory().setItem(0, named);
        b.openInventory(chest.getInventory());
    }

    private static String names(List<Player> players) {
        return players.stream().map(Player::getName).sorted().collect(Collectors.joining(",", "[", "]"));
    }

    /** One-shot effects for b (and a swing of a that b sees). */
    private void shots(Player a, Player b) {
        World world = b.getWorld();
        b.sendBlockDamage(new Location(world, 1, 199, 1), 0.5f);
        b.sendExperienceChange(0.5f, 3);
        b.sendHealthUpdate(10, 15, 2.5f);
        b.sendHurtAnimation(90);
        a.playEffect(EntityEffect.TOTEM_RESURRECT);
        b.playEffect(new Location(world, 2, 200, 2), org.bukkit.Effect.CLICK1, 0);
        b.clearTitle();
        b.showElderGuardian(true);
        b.lookAt(5, 200, 5, io.papermc.paper.entity.LookAnchor.EYES);
        b.sendOpLevel((byte) 2);
        b.sendPotionEffectChange(a, new PotionEffect(PotionEffectType.SPEED, 100, 1));
        b.sendPotionEffectChangeRemove(a, PotionEffectType.SPEED);
        Block block = world.getBlockAt(6, 200, -2);
        block.setType(Material.OAK_SIGN);
        Sign sign = (Sign) block.getState();
        sign.getSide(Side.FRONT).line(0, Component.text("Scenario"));
        b.sendBlockUpdate(block.getLocation(), (TileState) sign);
        MapView map = Bukkit.createMap(world);
        map.getRenderers().forEach(map::removeRenderer);
        map.addRenderer(new MapRenderer() {
            @Override
            public void render(MapView view, MapCanvas canvas, Player player) {
                canvas.setPixelColor(1, 1, java.awt.Color.RED);
                canvas.setPixelColor(5, 3, java.awt.Color.BLUE);
            }
        });
        b.sendMap(map);
        b.storeCookie(new NamespacedKey("scenario", "cookie"), new byte[] {1, 2, 3});
        ServerLinks links = Bukkit.getServer().getServerLinks().copy();
        links.addLink(ServerLinks.Type.WEBSITE, URI.create("https://example.org/scenario"));
        b.sendLinks(links);
        b.addCustomChatCompletions(List.of("scenario"));
        a.unlistPlayer(b);
        Item item = world.dropItem(b.getLocation(), new ItemStack(Material.STICK));
        b.playPickupItemAnimation(item, 1);
        item.remove();
    }
}
