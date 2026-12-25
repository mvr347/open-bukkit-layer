// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.containers;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.OfflinePlayer;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.Container;
import org.bukkit.block.TileState;
import org.bukkit.block.structure.Mirror;
import org.bukkit.block.structure.StructureRotation;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.Villager;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ItemSpawnEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Merchant;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.structure.Structure;

/**
 * Block containers, merchant offers, block entity data and world reads as plugins use them, for
 * the scenario "Containers" of scripts/scenarios.py: the console command {@code ct <action> ...}
 * prints one line {@code ct <action>: <what it saw>} that the scenario compares between Paper and
 * Soulshale. Actions:
 * <ul>
 *   <li>{@code put x y z slot material count} (count 0 clears), {@code get x y z}, {@code fill x y
 *       z material count}: a container's live inventory ({@code Container.getInventory}).
 *   <li>{@code total material x y z ...}: the items of a kind in the containers, item entities
 *       near the first one and the online players' inventories (what must stay the same).
 *   <li>{@code guard x y z} / {@code guard off}: while a player clicks into that container's menu,
 *       the clicked slot's stack moves into the player's inventory in the click event (a plugin
 *       writing the container in the same tick as the click).
 *   <li>{@code menu player}, {@code menuitems player}: a plugin's own chest (STONE x3 in slot 0,
 *       a DIAMOND_SWORD in slot 4) opened for a player; its click and close listeners write every
 *       slot with what it already holds (an empty slot emptied, setContents with the contents) in
 *       it and in the player's inventory, which must neither undo the click nor change an item.
 *   <li>{@code churn x y z ticks}: every tick one item moves from the first filled slot to the
 *       last slot (read and write in one tick, against a hopper that pulls at the same time).
 *   <li>{@code breakwrite x y z}: writes a slot, breaks the block, writes and reads again in one tick.
 *   <li>{@code far}, {@code unloadwrite}, {@code reload x y z}: a chest in a chunk only this
 *       plugin keeps loaded, written and unloaded in one tick; unload and load again.
 *   <li>{@code pdc x y z key value}, {@code pdcget x y z}: a block's persistent data.
 *   <li>{@code top x z}: {@code getHighestBlockYAt} with every height map.
 *   <li>{@code merchant player}, {@code uses}: a plugin's merchant opened for a player.
 *   <li>{@code merchantstep}: a spawn listener uses that merchant while a thread of the plugin
 *       already waits for it (the thread needs the world the listener runs in); {@code
 *       merchantthread}: what the thread got.
 *   <li>{@code villager x y z}, {@code vrecipes}: a villager's offers.
 *   <li>{@code effects}: particles and a sound for the world's players.
 *   <li>{@code offline}: the players the server knows.
 *   <li>{@code struct x1 y1 z1 x2 y2 z2 dx dy dz [integrity]}: a structure of a box, placed
 *       shifted (integrity 0 places nothing and is no error).
 * </ul>
 */
public final class ContainersPlugin extends JavaPlugin implements Listener {
    /** A chunk no player is near (the scenario's bots stay around 0 0). */
    private static final int FAR = 4000;

    private Block guarded;
    private Inventory menu;
    private List<String> viewing;
    private Merchant merchant;
    private Villager villager;
    private boolean inStep;
    private String stepAnswer;
    private volatile String threadAnswer;

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    /** The world cannot answer the thread before this listener returned, and the listener must not wait for the thread. */
    @EventHandler
    public void onItemSpawn(ItemSpawnEvent event) throws InterruptedException {
        if (!inStep) {
            return;
        }
        inStep = false;
        Thread thread = new Thread(() -> threadAnswer = describe(merchant.getRecipes()));
        thread.setDaemon(true);
        thread.start();
        thread.join(300);
        merchant.setRecipes(merchant.getRecipes());
        stepAnswer = describe(merchant.getRecipes());
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            return false;
        }
        String out;
        try {
            out = run(args[0], Arrays.copyOfRange(args, 1, args.length));
        } catch (RuntimeException e) {
            out = "error " + e.getClass().getSimpleName();
        }
        sender.sendMessage("ct " + args[0] + ": " + out);
        return true;
    }

    private static World world() {
        return Bukkit.getWorlds().get(0);
    }

    private static Block block(String[] a, int at) {
        return world().getBlockAt(Integer.parseInt(a[at]), Integer.parseInt(a[at + 1]), Integer.parseInt(a[at + 2]));
    }

    private static Inventory inventory(Block b) {
        return b.getState() instanceof Container c ? c.getInventory() : null;
    }

    private String run(String action, String[] a) {
        return switch (action) {
            case "put" -> {
                Inventory inv = inventory(block(a, 0));
                int count = Integer.parseInt(a[5]);
                inv.setItem(Integer.parseInt(a[3]), count == 0 ? null : new ItemStack(Material.valueOf(a[4]), count));
                yield describe(inv);
            }
            case "kinds" -> kinds(inventory(block(a, 0)));
            case "reread" -> reread(block(a, 0));
            case "get" -> {
                Inventory inv = inventory(block(a, 0));
                yield inv == null ? "no container" : describe(inv);
            }
            case "fill" -> {
                Inventory inv = inventory(block(a, 0));
                ItemStack[] items = new ItemStack[inv.getSize()];
                for (int i = 0; i < items.length; i += 2) {
                    items[i] = new ItemStack(Material.valueOf(a[3]), Integer.parseInt(a[4]));
                }
                inv.setContents(items);
                yield describe(inv);
            }
            case "viewers" -> {
                DoubleChestInventory chest = (DoubleChestInventory) inventory(block(a, 0));
                Player first = Bukkit.getPlayerExact(a[3]);
                Player second = Bukkit.getPlayerExact(a[4]);
                viewing = new ArrayList<>();
                try {
                    first.openInventory(chest);
                    second.openInventory(chest);
                    viewing.add("both " + viewers(chest));
                    first.closeInventory();
                    viewing.add("one " + viewers(chest));
                    second.closeInventory();
                    yield String.join(", ", viewing) + ", closed " + viewers(chest);
                } finally {
                    viewing = null;
                }
            }
            case "total" -> total(Material.valueOf(a[0]), Arrays.copyOfRange(a, 1, a.length));
            case "guard" -> {
                guarded = a[0].equals("off") ? null : block(a, 0);
                yield guarded == null ? "off" : "on";
            }
            case "menu", "menuitems" -> menu(action, Bukkit.getPlayerExact(a[0]));
            case "churn" -> churn(block(a, 0), Integer.parseInt(a[3]));
            case "breakwrite" -> breakWrite(block(a, 0));
            case "far" -> {
                world().getChunkAt(FAR >> 4, FAR >> 4).addPluginChunkTicket(this);
                Block b = world().getBlockAt(FAR, 200, FAR);
                b.setType(Material.CHEST);
                yield b.getType() + " " + describe(inventory(b));
            }
            case "unloadwrite" -> {
                Inventory inv = inventory(world().getBlockAt(FAR, 200, FAR));
                ItemStack[] before = inv.getContents();
                int slot = before[0] == null ? 0 : 1;
                inv.setItem(slot, new ItemStack(Material.GOLD_INGOT, 7));
                world().getChunkAt(FAR >> 4, FAR >> 4).removePluginChunkTicket(this);
                // Whether the server unloads the chunk at once differs (Paper keeps it a while).
                boolean unloaded = world().unloadChunk(FAR >> 4, FAR >> 4, true);
                getLogger().info("ct unloadwrite: unloaded " + unloaded);
                yield "written slot " + slot;
            }
            case "reload" -> {
                Block b = block(a, 0);
                world().getChunkAt(b).removePluginChunkTicket(this);
                // Whether the server unloads the chunk at once differs (Paper keeps it a while).
                boolean unloaded = world().unloadChunk(b.getX() >> 4, b.getZ() >> 4, true);
                getLogger().info("ct reload: unloaded " + unloaded);
                world().getChunkAt(b).addPluginChunkTicket(this);
                yield "done";
            }
            case "pdc" -> {
                TileState state = (TileState) block(a, 0).getState();
                state.getPersistentDataContainer().set(new NamespacedKey(this, a[3]), PersistentDataType.STRING, a[4]);
                state.getPersistentDataContainer()
                        .set(new NamespacedKey(this, a[3] + "_n"), PersistentDataType.INTEGER, a[4].length());
                yield "update " + state.update();
            }
            case "pdcget" -> {
                if (!(block(a, 0).getState() instanceof TileState state)) {
                    yield "no block entity";
                }
                Map<String, Object> values = new TreeMap<>();
                var pdc = state.getPersistentDataContainer();
                for (NamespacedKey k : pdc.getKeys()) {
                    Object v = pdc.has(k, PersistentDataType.STRING)
                            ? pdc.get(k, PersistentDataType.STRING)
                            : pdc.get(k, PersistentDataType.INTEGER);
                    values.put(k.toString(), v);
                }
                yield values.toString();
            }
            case "top" -> {
                int x = Integer.parseInt(a[0]);
                int z = Integer.parseInt(a[1]);
                StringBuilder b = new StringBuilder("default " + world().getHighestBlockYAt(x, z));
                for (HeightMap map : HeightMap.values()) {
                    b.append(", ").append(map).append(' ').append(world().getHighestBlockYAt(x, z, map));
                }
                yield b.toString();
            }
            case "merchant" -> {
                Player p = Bukkit.getPlayerExact(a[0]);
                merchant = Bukkit.createMerchant();
                merchant.setRecipes(recipes());
                p.openMerchant(merchant, true);
                yield p.getOpenInventory().getTopInventory().getType() + " " + merchant.getRecipeCount();
            }
            case "uses" -> describe(merchant.getRecipes());
            case "merchantstep" -> {
                stepAnswer = null;
                inStep = true;
                world().dropItem(new Location(world(), 0.5, 201, 0.5), new ItemStack(Material.STICK))
                        .remove();
                yield stepAnswer;
            }
            case "merchantthread" -> String.valueOf(threadAnswer);
            case "villager" -> {
                Location at = block(a, 0).getLocation().add(0.5, 0, 0.5);
                villager = (Villager) world().spawnEntity(at, EntityType.VILLAGER);
                villager.setAI(false);
                villager.setProfession(Villager.Profession.FARMER);
                villager.setRecipes(recipes());
                yield describe(villager.getRecipes());
            }
            case "vrecipes" -> describe(villager.getRecipes());
            case "effects" -> {
                world().spawnParticle(Particle.FLAME, 0.5, 201, 0.5, 5, 0.2, 0.2, 0.2, 0);
                world().playSound(
                                new Location(world(), 0.5, 201, 0.5),
                                Sound.BLOCK_NOTE_BLOCK_PLING,
                                SoundCategory.BLOCKS,
                                1,
                                1);
                yield "ok";
            }
            case "offline" -> {
                List<String> names = new ArrayList<>();
                for (OfflinePlayer p : Bukkit.getOfflinePlayers()) {
                    names.add(String.valueOf(p.getName()));
                }
                names.sort(null);
                yield names.toString();
            }
            case "struct" -> struct(a);
            default -> "unknown";
        };
    }

    /** A structure of a box, placed shifted with the integrity given (1 without). */
    private static String struct(String[] a) {
        Location from = block(a, 0).getLocation();
        Location to = block(a, 3).getLocation().add(1, 1, 1);
        Structure s = Bukkit.getStructureManager().createStructure();
        s.fill(from, to, false);
        Location place = from.clone().add(Integer.parseInt(a[6]), Integer.parseInt(a[7]), Integer.parseInt(a[8]));
        float integrity = a.length > 9 ? Float.parseFloat(a[9]) : 1;
        s.place(place, true, StructureRotation.NONE, Mirror.NONE, 0, integrity, new java.util.Random(1));
        return "size " + s.getSize() + ", blocks " + s.getPaletteCount();
    }

    private static List<MerchantRecipe> recipes() {
        MerchantRecipe one = new MerchantRecipe(new ItemStack(Material.DIAMOND, 2), 0, 3, true, 1, 0.05f, 0, 0);
        one.addIngredient(new ItemStack(Material.EMERALD, 1));
        MerchantRecipe two = new MerchantRecipe(new ItemStack(Material.GOLD_INGOT, 1), 1, 5, false, 2, 0, 0, 0);
        two.addIngredient(new ItemStack(Material.EMERALD, 2));
        two.addIngredient(new ItemStack(Material.STICK, 1));
        return List.of(one, two);
    }

    private static String describe(List<MerchantRecipe> recipes) {
        List<String> out = new ArrayList<>();
        for (MerchantRecipe r : recipes) {
            List<String> in = new ArrayList<>();
            for (ItemStack i : r.getIngredients()) {
                in.add(i.getType() + " x" + i.getAmount());
            }
            out.add(in + " -> " + r.getResult().getType() + " x" + r.getResult().getAmount()
                    + " uses " + r.getUses() + "/" + r.getMaxUses() + " xp " + r.getVillagerExperience()
                    + " reward " + r.hasExperienceReward());
        }
        return out.toString();
    }

    /**
     * Stacks with and without components, beyond the stack size and changed through the mirror
     * {@code getContents} hands out, as the chest holds them afterwards.
     */
    private static String kinds(Inventory inv) {
        inv.clear();
        ItemStack named = new ItemStack(Material.DIAMOND, 2);
        var meta = named.getItemMeta();
        meta.setDisplayName("Gem");
        named.setItemMeta(meta);
        inv.setItem(0, new ItemStack(Material.DIAMOND, 5));
        inv.setItem(1, named);
        inv.setItem(2, new ItemStack(Material.STONE, 150));
        inv.setItem(3, new ItemStack(Material.EMERALD, 1));
        inv.getContents()[3].setAmount(9);
        ItemStack[] c = inv.getContents();
        return describe(inv) + " name " + c[1].getItemMeta().getDisplayName() + " similar " + c[1].isSimilar(named)
                + " plain " + c[0].isSimilar(new ItemStack(Material.DIAMOND)) + " meta " + c[0].hasItemMeta();
    }

    /**
     * Reads within one command: two reads hand out equal but distinct stacks, and a write through
     * another inventory of the same chest and a mirror's change are seen by the next read at once.
     */
    private static String reread(Block b) {
        Inventory inv = inventory(b);
        inv.clear();
        inv.setItem(0, new ItemStack(Material.DIAMOND, 4));
        ItemStack[] first = inv.getContents();
        ItemStack[] again = inv.getContents();
        String out = "distinct " + (first[0] != again[0]) + " equal " + first[0].equals(again[0]) + " item "
                + inv.getItem(0).getAmount();
        inventory(b).setItem(0, new ItemStack(Material.EMERALD, 2));
        out += " other " + describe(inv);
        inv.getContents()[0].setAmount(7);
        return out + " mirror " + describe(inv) + " item " + inv.getItem(0).getAmount();
    }

    private static String describe(Inventory inv) {
        List<String> out = new ArrayList<>();
        ItemStack[] contents = inv.getContents();
        for (int i = 0; i < contents.length; i++) {
            if (contents[i] != null && !contents[i].isEmpty()) {
                out.add(i + ":" + contents[i].getType() + " x" + contents[i].getAmount());
            }
        }
        return inv.getType() + " " + inv.getSize() + " " + out;
    }

    private static int count(ItemStack[] items, Material m) {
        int n = 0;
        for (ItemStack i : items) {
            if (i != null && i.getType() == m) {
                n += i.getAmount();
            }
        }
        return n;
    }

    private static String total(Material m, String[] blocks) {
        int containers = 0;
        for (int i = 0; i + 2 < blocks.length; i += 3) {
            Block b = block(blocks, i);
            // One half of a double chest counts its own slots only.
            if (b.getState() instanceof org.bukkit.block.Chest c) {
                containers += count(c.getBlockInventory().getContents(), m);
            } else if (b.getState() instanceof Container c) {
                containers += count(c.getInventory().getContents(), m);
            }
        }
        int entities = 0;
        if (blocks.length >= 3) {
            Location at = block(blocks, 0).getLocation().add(0.5, 0.5, 0.5);
            for (Entity e : at.getWorld().getNearbyEntities(at, 4, 4, 4)) {
                if (e instanceof Item item && item.getItemStack().getType() == m) {
                    entities += item.getItemStack().getAmount();
                }
            }
        }
        int players = 0;
        for (Player p : Bukkit.getOnlinePlayers()) {
            players += count(p.getInventory().getContents(), m);
            players += p.getItemOnCursor().getType() == m ? p.getItemOnCursor().getAmount() : 0;
        }
        return "containers " + containers + ", items " + entities + ", players " + players + ", sum "
                + (containers + entities + players);
    }

    private String churn(Block b, int ticks) {
        Inventory inv = inventory(b);
        int[] left = {ticks};
        BukkitTask[] task = new BukkitTask[1];
        task[0] = Bukkit.getScheduler()
                .runTaskTimer(
                        this,
                        () -> {
                            if (left[0]-- <= 0) {
                                task[0].cancel();
                                return;
                            }
                            ItemStack[] contents = inv.getContents();
                            int last = contents.length - 1;
                            for (int i = 0; i < last; i++) {
                                if (contents[i] != null && !contents[i].isEmpty()) {
                                    ItemStack from = contents[i];
                                    ItemStack to = contents[last];
                                    if (to != null && !to.isEmpty() && !to.isSimilar(from)) {
                                        return;
                                    }
                                    inv.setItem(
                                            last, from.asQuantity(to == null || to.isEmpty() ? 1 : to.getAmount() + 1));
                                    inv.setItem(
                                            i, from.getAmount() == 1 ? null : from.asQuantity(from.getAmount() - 1));
                                    return;
                                }
                            }
                        },
                        1,
                        1);
        return "started";
    }

    private static String breakWrite(Block b) {
        Inventory inv = inventory(b);
        inv.setItem(0, new ItemStack(Material.DIAMOND, 10));
        boolean broken = b.breakNaturally();
        String second;
        try {
            inv.setItem(1, new ItemStack(Material.EMERALD, 10));
            second = "written, reads " + describe(inv);
            inv.setContents(new ItemStack[] {new ItemStack(Material.EMERALD, 3)});
            second += ", contents written, reads " + describe(inv) + " slot 0 " + inv.getItem(0);
        } catch (RuntimeException e) {
            second = "refused";
        }
        BlockState now = b.getState();
        return "broken " + broken + ", second write " + second + ", block " + now.getType();
    }

    private static String viewers(DoubleChestInventory chest) {
        return chest.getViewers().stream().map(Entity::getName).sorted().toList() + "/"
                + chest.getLeftSide().getViewers().size() + "/"
                + chest.getRightSide().getViewers().size();
    }

    @EventHandler
    public void onOpen(InventoryOpenEvent event) {
        if (viewing != null && event.getInventory() instanceof DoubleChestInventory chest)
            viewing.add("open " + viewers(chest));
    }

    @EventHandler
    public void onClose(InventoryCloseEvent event) {
        if (viewing != null && event.getInventory() instanceof DoubleChestInventory chest)
            viewing.add("close " + viewers(chest));
    }

    /** A plugin's own chest opened for a player ({@code menu}), or what it and the player hold. */
    private String menu(String action, Player p) {
        if (action.equals("menu")) {
            menu = Bukkit.createInventory(null, 27);
            menu.setItem(0, new ItemStack(Material.STONE, 3));
            menu.setItem(4, new ItemStack(Material.DIAMOND_SWORD));
            return "open " + (p.openInventory(menu) != null);
        }
        ItemStack cursor = p.getItemOnCursor();
        return "menu " + describe(menu) + " player " + describe(p.getInventory()) + " cursor " + cursor.getType() + " x"
                + cursor.getAmount();
    }

    /** Writes that change nothing: an empty slot emptied, the contents set to themselves. */
    private static void rewrite(Inventory inv) {
        int empty = inv.firstEmpty();
        if (empty >= 0) {
            inv.setItem(empty, null);
        }
        inv.setContents(inv.getContents());
    }

    @EventHandler
    public void onMenuClick(InventoryClickEvent event) {
        if (menu != null && event.getView().getTopInventory() == menu) {
            rewrite(menu);
            rewrite(event.getWhoClicked().getInventory());
        }
    }

    @EventHandler
    public void onMenuClose(InventoryCloseEvent event) {
        if (menu != null && event.getInventory() == menu) {
            rewrite(menu);
            rewrite(event.getPlayer().getInventory());
        }
    }

    /** A plugin moving the clicked stack out of the guarded container in the click event. */
    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (guarded == null
                || event.getClickedInventory() != event.getView().getTopInventory()
                || event.getSlot() < 0
                || !(event.getWhoClicked() instanceof Player p)) {
            return;
        }
        Location l = event.getView().getTopInventory().getLocation();
        if (l == null || l.getWorld() != guarded.getWorld() || l.distanceSquared(guarded.getLocation()) > 2) {
            return;
        }
        Inventory live = inventory(guarded);
        ItemStack stack = live.getItem(event.getSlot());
        if (stack == null || stack.isEmpty()) {
            return;
        }
        live.setItem(event.getSlot(), null);
        p.getInventory().addItem(stack);
        getLogger()
                .info("ct guard: moved " + stack.getType() + " x" + stack.getAmount() + " from slot "
                        + event.getSlot());
    }
}
