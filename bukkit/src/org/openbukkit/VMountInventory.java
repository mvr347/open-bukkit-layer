// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.invoke.MethodHandle;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.AbstractNautilus;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Horse;
import org.bukkit.entity.Llama;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.AbstractHorseInventory;
import org.bukkit.inventory.ArmoredSaddledMountInventory;
import org.bukkit.inventory.HorseInventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.LlamaInventory;

/**
 * The inventory of a mount (horses, llamas, nautiluses) over its slots as {@code /item} names
 * them: slot 0 is the saddle, slot 1 the body armour (a llama's decor), then the chest's slots
 * ({@code horse.0}, ... as far as the server has them).
 */
public abstract class VMountInventory extends VInventory
        implements AbstractHorseInventory, ArmoredSaddledMountInventory {
    private static final String SADDLE = "saddle";
    private static final String BODY = "armor.body";
    /** The most chest slots a mount has (Vanilla's 15 of a donkey, with room). */
    private static final int MAX_CHEST = 64;

    final Entity mount;

    protected VMountInventory(Entity mount) {
        this.mount = mount;
    }

    /** The slot's {@code /item} name. */
    private static String name(int index) {
        return index == 0 ? SADDLE : index == 1 ? BODY : "horse." + (index - 2);
    }

    @Override
    VItemStack slot(int index) {
        if (VWorldGaps.Unspawned.isUnspawned(mount)) {
            VItemStack worn = VItemStack.view(worn().getItem(equipment(index)));
            return worn.isEmpty() ? null : worn.mirror(this, index);
        }
        String[] snbt = new String[1];
        Ctx.check(EntityApi.slot(mount.getUniqueId(), name(index), snbt), "Inventory.getItem");
        VItemStack s = VItemStack.fromSnbt(snbt[0]);
        return s.isEmpty() ? null : s.mirror(this, index);
    }

    @Override
    void put(int index, VItemStack stack) {
        if (VWorldGaps.Unspawned.isUnspawned(mount)) {
            worn().setItem(equipment(index), stack);
            return;
        }
        Ctx.check(EntityApi.setSlot(mount.getUniqueId(), name(index), VItemStack.snbt(stack)), "Inventory.setItem");
    }

    @Override
    void putAll(int first, VItemStack[] stacks) {
        if (VWorldGaps.Unspawned.isUnspawned(mount)) {
            for (int i = 0; i < stacks.length; i++) put(first + i, stacks[i]);
            return;
        }
        withHandles(
                stacks,
                (i, handle) -> Ctx.check(
                        EntityApi.setSlot(mount.getUniqueId(), name(first + i), handle), "Inventory.setItem"));
    }

    /** What a mount outside the world wears; its chest has slots once it is in one. */
    private org.bukkit.inventory.EntityEquipment worn() {
        return ((org.bukkit.entity.LivingEntity) mount).getEquipment();
    }

    private static org.bukkit.inventory.EquipmentSlot equipment(int index) {
        return switch (index) {
            case 0 -> org.bukkit.inventory.EquipmentSlot.SADDLE;
            case 1 -> org.bukkit.inventory.EquipmentSlot.BODY;
            default -> throw new IllegalStateException("The mount's chest needs a world");
        };
    }

    /** The saddle and body slots, then the chest slots the server has for the mount. */
    @Override
    public int getSize() {
        if (VWorldGaps.Unspawned.isUnspawned(mount)) return 2;
        int chest = 0;
        String[] snbt = new String[1];
        while (chest < MAX_CHEST
                && EntityApi.slot(mount.getUniqueId(), name(chest + 2), snbt)
                        == org.openbukkit.abi.SoulCore.STATUS_OK) {
            chest++;
        }
        return 2 + chest;
    }

    @Override
    public InventoryHolder getHolder() {
        return (InventoryHolder) mount;
    }

    @Override
    public java.util.List<org.bukkit.entity.HumanEntity> getViewers() {
        return VPlayerMenus.entityViewers(this);
    }

    @Override
    public InventoryType getType() {
        return InventoryType.CHEST;
    }

    @Override
    public ItemStack getSaddle() {
        return getItem(0);
    }

    @Override
    public void setSaddle(ItemStack stack) {
        setItem(0, stack);
    }

    @Override
    public ItemStack getArmor() {
        return getItem(1);
    }

    @Override
    public void setArmor(ItemStack stack) {
        setItem(1, stack);
    }

    /** A horse's inventory: saddle and armour. */
    public abstract static class VHorseInventory extends VMountInventory implements HorseInventory {
        protected VHorseInventory(Entity mount) {
            super(mount);
        }
    }

    /** A llama's inventory: its carpet is its decor (the body slot). */
    public abstract static class VLlamaInventory extends VMountInventory implements LlamaInventory {
        protected VLlamaInventory(Entity mount) {
            super(mount);
        }

        @Override
        public ItemStack getDecor() {
            return getItem(1);
        }

        @Override
        public void setDecor(ItemStack stack) {
            setItem(1, stack);
        }
    }

    private static final MethodHandle MOUNT = Impl.constructor(VMountInventory.class, Entity.class);
    private static final MethodHandle HORSE = Impl.constructor(VHorseInventory.class, Entity.class);
    private static final MethodHandle LLAMA = Impl.constructor(VLlamaInventory.class, Entity.class);

    private static VMountInventory create(MethodHandle kind, Entity mount) {
        try {
            return (VMountInventory) kind.invoke(mount);
        } catch (Throwable t) {
            throw org.openbukkit.jvm.Native.rethrow(t);
        }
    }

    static void register() {
        VEntityKinds.register(AbstractHorse.class, KMount.class);
        VEntityKinds.register(Horse.class, KHorseMount.class);
        VEntityKinds.register(Llama.class, KLlamaMount.class);
        VEntityKinds.register(AbstractNautilus.class, KNautilusMount.class);
    }

    /** {@code AbstractHorse.getInventory}. */
    public interface KMount extends AbstractHorse {
        @Override
        default AbstractHorseInventory getInventory() {
            return create(MOUNT, this);
        }
    }

    public interface KHorseMount extends Horse, KMount {
        @Override
        default HorseInventory getInventory() {
            return (HorseInventory) create(HORSE, this);
        }
    }

    public interface KLlamaMount extends Llama, KMount {
        @Override
        default LlamaInventory getInventory() {
            return (LlamaInventory) create(LLAMA, this);
        }
    }

    public interface KNautilusMount extends AbstractNautilus {
        @Override
        default ArmoredSaddledMountInventory getInventory() {
            return create(MOUNT, this);
        }
    }
}
