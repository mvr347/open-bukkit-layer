// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.List;
import java.util.Map;
import net.minecraft.world.item.ItemStack;

/** What of the self test is about Mojang's item stacks. */
final class ItemSelfTest {
    private ItemSelfTest() {}

    /** An item made from the layer's parsed form equals the one Mojang's codec reads from the text. */
    static void itemsAsMojangReadsThem() {
        Map<String, Object> gold = Map.of("text", "Sword", "color", "gold", "italic", false);
        Map<String, Object> nested =
                Map.of("text", "", "bold", (byte) 1, "extra", List.of("a", Map.of("text", "b", "color", "#12ab3f")));
        Map<String, Object> translated = Map.of("translate", "item.minecraft.stick");
        Map<String, Object> empty = Map.of();
        for (Object[] c : new Object[][] {
            {"custom_name", gold},
            {"custom_name", nested},
            {"custom_name", ""},
            {"item_name", translated},
            {"lore", List.of("plain", gold, nested, "")},
            {"lore", List.of(gold, translated)},
            {"lore", List.of()},
            {"enchantments", Map.of("minecraft:sharpness", 5, "minecraft:mending", 1)},
            {"enchantments", empty},
            {"stored_enchantments", Map.of("minecraft:unbreaking", 255)},
            {"custom_data", Map.of("PublicBukkitValues", Map.of("p:id", "x", "p:n", 3L), "e", empty)},
            {"custom_data", empty},
            {"custom_model_data", Map.of("floats", List.of(1000f, 2.5f))},
            {"custom_model_data", Map.of("strings", List.of("a"))},
            {"tooltip_display", Map.of("hidden_components", List.of("minecraft:enchantments"))},
            {"tooltip_display", Map.of("hide_tooltip", true)},
            {"tooltip_display", empty},
            {"unbreakable", empty},
            {"!damage", empty},
            {"damage", 7},
            {"max_stack_size", 16},
            {"attribute_modifiers", List.of()},
            {"dyed_color", 0x112233},
            {"enchantment_glint_override", true},
        }) {
            String key = (String) c[0];
            String id = key.startsWith("!") ? "!minecraft:" + key.substring(1) : "minecraft:" + key;
            Map<String, Object> nbt =
                    Map.of("id", "minecraft:diamond_sword", "count", 1, "components", Map.of(id, c[1]));
            ItemStack made = Values.item(nbt);
            ItemStack read = Values.item(Values.tagOf(nbt).toString());
            SelfTest.check(
                    ItemStack.isSameItemSameComponents(made, read)
                            && ItemStack.isSameItemSameComponents(read, made)
                            && made.getComponentsPatch().equals(read.getComponentsPatch())
                            && Values.snbt(made).equals(Values.snbt(read)),
                    "as Mojang's codec: " + nbt + " " + Values.snbt(made) + " " + Values.snbt(read));
        }
        for (Object bad : new Object[] {
            Map.of("minecraft:enchantments", Map.of("minecraft:sharpness", 256)),
            Map.of("minecraft:enchantments", Map.of("minecraft:none", 1)),
            Map.of("minecraft:none", 1),
            Map.of("minecraft:custom_name", Map.of("text", "a", "color", "no")),
        }) {
            boolean refused = false;
            try {
                Values.item(Map.of("id", "minecraft:stone", "count", 1, "components", bad));
            } catch (IllegalStateException e) {
                refused = true;
            }
            SelfTest.check(refused, "refused as by Mojang's codec: " + bad);
        }
    }
}
