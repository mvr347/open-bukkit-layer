// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.inventory;

import io.papermc.paper.adventure.AdventureComponent;
import io.papermc.paper.adventure.PaperAdventure;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Compatibility name of item meta, the base of the layer's {@link ItemMeta}: libraries such as
 * NBT-API look this class and its {@code unhandledTags}, {@code displayName} and {@code lore} up
 * by name, and set both texts with a value of the field's type (triumph-gui, TPort). As on Paper that
 * is Mojang's {@code Component} in NMS mode, else Adventure's. Serialized under the alias {@code ItemMeta} ({@link SerializableMeta}).
 */
@org.bukkit.configuration.serialization.DelegateDeserialization(SerializableMeta.class)
public abstract class CraftMetaItem implements ItemMeta {
    /**
     * Paper's registry of persistent data conversions, which plugins read by reflection (eco
     * finds it as the field of {@code CraftMetaArmor}'s superclass).
     */
    static final org.bukkit.craftbukkit.persistence.CraftPersistentDataTypeRegistry DATA_TYPE_REGISTRY =
            org.bukkit.craftbukkit.persistence.CraftPersistentDataTypeRegistry.SHARED;

    /** The components the layer does not model, by id, as parsed SNBT (they survive a round trip). */
    protected Map<String, Object> unhandledTags = new LinkedHashMap<>();
    /** The custom name; {@code LayerLoader.metaTexts} gives the field its declared type. */
    private Object displayName;
    /** The lore lines, of the same type as the name. */
    private List<Object> lore;

    /** Whether the two fields hold Mojang's texts. */
    private static final boolean MOJANG;

    static {
        try {
            MOJANG = CraftMetaItem.class
                    .getDeclaredField("displayName")
                    .getType()
                    .getName()
                    .startsWith("net.minecraft.");
        } catch (NoSuchFieldException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    protected CraftMetaItem() {}

    private static Object stored(Component text) {
        if (MOJANG && text != null) {
            return new AdventureComponent(text);
        }
        return text;
    }

    private static Component read(Object stored) {
        if (MOJANG && stored != null) {
            return PaperAdventure.asAdventure((net.minecraft.network.chat.Component) stored);
        }
        return (Component) stored;
    }

    /** The custom name; null for none. */
    protected final Component nameText() {
        return read(displayName);
    }

    protected final void nameText(Component name) {
        displayName = stored(name);
    }

    protected final boolean hasNameText() {
        return displayName != null;
    }

    /** The lore lines (a copy); null for none. */
    protected final List<Component> loreText() {
        if (lore == null) {
            return null;
        }
        List<Component> out = new ArrayList<>(lore.size());
        for (Object line : lore) {
            out.add(read(line));
        }
        return out;
    }

    protected final void loreText(List<? extends Component> lines) {
        if (lines == null) {
            lore = null;
            return;
        }
        List<Object> stored = new ArrayList<>(lines.size());
        for (Component line : lines) {
            stored.add(stored(line));
        }
        lore = stored;
    }

    protected final boolean hasLoreText() {
        return lore != null && !lore.isEmpty();
    }

    /** Takes the name and lore of another meta. */
    protected final void copyTexts(CraftMetaItem from) {
        displayName = from.displayName;
        lore = from.lore == null ? null : new ArrayList<>(from.lore);
    }

    @Override
    public abstract CraftMetaItem clone();
}
