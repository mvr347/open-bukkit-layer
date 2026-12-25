// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.attribute;

import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.attribute.Attribute;
import org.openbukkit.NmsMode;
import org.openbukkit.registry.VDataEntry;

/**
 * {@link CraftAttribute}'s converters to Mojang's attributes by registry key (NMS mode), declared
 * here and not in CraftAttribute: plugins reflect over CraftAttribute's own methods
 * ({@code getMethod("getKey")}, CMILib), which resolves every signature it declares and would need
 * Mojang's classes without NMS mode. Calls linked to CraftAttribute resolve here.
 */
public abstract class CraftAttributeHandle extends VDataEntry implements Attribute {
    CraftAttributeHandle(NamespacedKey key, String registry) {
        super(key, registry);
    }

    public static net.minecraft.world.entity.ai.attributes.Attribute bukkitToMinecraft(Attribute attribute) {
        NmsMode.require("CraftAttribute.bukkitToMinecraft");
        return (net.minecraft.world.entity.ai.attributes.Attribute)
                NmsMode.registryValue("attribute", attribute.getKey());
    }

    @SuppressWarnings("unchecked")
    public static net.minecraft.core.Holder<net.minecraft.world.entity.ai.attributes.Attribute> bukkitToMinecraftHolder(
            Attribute attribute) {
        NmsMode.require("CraftAttribute.bukkitToMinecraftHolder");
        return (net.minecraft.core.Holder<net.minecraft.world.entity.ai.attributes.Attribute>)
                NmsMode.registryHolder("attribute", attribute.getKey());
    }

    public static Attribute minecraftToBukkit(net.minecraft.world.entity.ai.attributes.Attribute attribute) {
        NmsMode.require("CraftAttribute.minecraftToBukkit");
        return Registry.ATTRIBUTE.get(NmsMode.registryKey("attribute", attribute));
    }

    public static Attribute minecraftHolderToBukkit(
            net.minecraft.core.Holder<net.minecraft.world.entity.ai.attributes.Attribute> attribute) {
        return minecraftToBukkit(attribute.value());
    }
}
