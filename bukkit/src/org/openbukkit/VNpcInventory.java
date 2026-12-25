// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.invoke.MethodHandle;
import java.util.Arrays;
import java.util.List;
import java.util.function.UnaryOperator;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.PlayerInventory;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * The inventory of a player NPC (a plugin's player entity on the server's mannequin, such as a
 * Citizens NPC): as on Paper, where such an NPC is a player, the selected hotbar slot, the armour
 * and the off hand are its equipment on the server ({@code /item} slot names); the other 35 slots
 * only live here, as the mannequin has no inventory. The NPC never picks up or drops them. Any
 * thread may use it: no lock is held while the server is asked ({@link ServerState}).
 */
public abstract class VNpcInventory extends VHumanInventory {
    private static final MethodHandle NEW = Impl.constructor(VNpcInventory.class, VEntity.class);

    private final VEntity npc;

    /** Slots 0–35 and the selected one of them, whose stack is the main hand on the server (here: as last read or written). */
    private record Slots(VItemStack[] items, int held) {
        Slots with(int index, VItemStack stack) {
            VItemStack[] next = items.clone();
            next[index] = stack;
            return new Slots(next, held);
        }

        /** No stack moves: only which of them the server has. The plugin's object of the new one stays behind. */
        Slots select(int slot) {
            VItemStack v = items[slot];
            return new Slots(with(slot, v == null ? null : v.clone()).items, slot);
        }
    }

    private final ServerState<Slots> slots;
    /**
     * Slots 36–42, which are the server's. The last stack read or written answers where the server
     * cannot: a plugin saves the NPC's items when it despawns or unloads.
     */
    private final List<ServerState<VItemStack>> equipment;

    protected VNpcInventory(VEntity npc) {
        this.npc = npc;
        slots = new ServerState<>(new Slots(new VItemStack[36], 0), new ServerState.Server<>() {
            @Override
            public UnaryOperator<Slots> read(Slots known) {
                VItemStack[] now = new VItemStack[1];
                return fromServer("weapon.mainhand", now) ? s -> s.with(s.held, now[0]) : null;
            }

            @Override
            public void write(Slots s) {
                toServer("weapon.mainhand", s.items[s.held]);
            }
        });
        equipment = Arrays.stream(EQUIPMENT).map(this::equipment).toList();
    }

    private ServerState<VItemStack> equipment(String name) {
        return new ServerState<>(null, new ServerState.Server<>() {
            @Override
            public UnaryOperator<VItemStack> read(VItemStack known) {
                VItemStack[] now = new VItemStack[1];
                return fromServer(name, now) ? s -> now[0] : null;
            }

            @Override
            public void write(VItemStack stack) {
                toServer(name, stack);
            }
        });
    }

    /** The stack in a slot of the NPC on the server; false when it cannot answer. */
    private boolean fromServer(String name, VItemStack[] out) {
        String[] snbt = new String[1];
        if (EntityApi.slot(npc.getUniqueId(), name, snbt) != SoulCore.STATUS_OK) return false;
        VItemStack v = VItemStack.fromSnbt(snbt[0]);
        out[0] = v.isEmpty() ? null : v;
        return true;
    }

    private void toServer(String name, VItemStack stack) {
        String snbt = stack == null ? "{}" : stack.toSnbt();
        Ctx.check(EntityApi.setSlot(npc.getUniqueId(), name, snbt), "PlayerInventory.setItem");
    }

    /** The inventory of a player NPC; keep it with the NPC's entity object (its own slots live here). */
    public static PlayerInventory create(VEntity npc) {
        try {
            return (VNpcInventory) NEW.invokeExact(npc);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    @Override
    VItemStack slot(int index) {
        if (index >= getSize() || index < MAIN_HAND) {
            // as Vanilla's inventory: a slot past its end is empty
            return null;
        }
        VItemStack v;
        if (index >= 36) {
            v = equipment.get(index - 36).read();
        } else {
            Slots s = slots.known();
            if (index == MAIN_HAND || index == s.held) s = slots.read();
            v = s.items[index == MAIN_HAND ? s.held : index];
            if (index != MAIN_HAND && index != s.held) return v;
        }
        return v == null ? null : v.copyRead().mirror(this, index);
    }

    @Override
    void put(int index, VItemStack stack) {
        if (index >= getSize() || index < MAIN_HAND) {
            // as Paper: reading past the end is empty, writing fails
            throw new ArrayIndexOutOfBoundsException(index);
        }
        VItemStack put = stack == null || stack.isEmpty() ? null : stack;
        if (index >= 0 && index < 36 && slots.changeHere(s -> s.held != index, s -> s.with(index, put))) {
            return;
        }
        // The server's: the caller's object is not the slot.
        VItemStack own = put == null ? null : put.clone();
        if (index >= 36) {
            equipment.get(index - 36).change(s -> own, false);
        } else {
            slots.change(s -> s.with(index == MAIN_HAND ? s.held : index, own), false);
        }
    }

    @Override
    void putAll(int first, VItemStack[] stacks) {
        NativeBatch.checkStacks(stacks);
        super.putAll(first, stacks);
    }

    @Override
    public HumanEntity getHolder() {
        return npc instanceof HumanEntity h ? h : null;
    }

    @Override
    public org.bukkit.inventory.InventoryHolder getHolder(boolean useSnapshot) {
        return getHolder();
    }

    @Override
    public List<HumanEntity> getViewers() {
        return List.of();
    }

    @Override
    public int getHeldItemSlot() {
        return slots.known().held;
    }

    /** Selects another hotbar slot: its stack becomes the NPC's main hand on the server; refused there, nothing changes. */
    @Override
    public void setHeldItemSlot(int slot) {
        if (slot < 0 || slot > 8) {
            throw new IllegalArgumentException("Slot is not between 0 and 8 inclusive");
        }
        if (slot != getHeldItemSlot()) {
            slots.change(s -> s.select(slot), true);
        }
    }
}
