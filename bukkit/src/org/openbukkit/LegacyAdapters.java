// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.destroystokyo.paper.event.entity.SlimePathfindEvent;
import io.papermc.paper.datacomponent.item.BlocksAttacks;
import io.papermc.paper.datacomponent.item.Consumable;
import io.papermc.paper.datacomponent.item.DamageResistant;
import io.papermc.paper.datacomponent.item.Equippable;
import io.papermc.paper.datacomponent.item.KineticWeapon;
import io.papermc.paper.datacomponent.item.PiercingWeapon;
import io.papermc.paper.datacomponent.item.consumable.ConsumeEffect;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.set.RegistryKeySet;
import io.papermc.paper.registry.tag.Tag;
import io.papermc.paper.registry.tag.TagKey;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.identity.Identified;
import net.kyori.adventure.identity.Identity;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.AbstractCubeMob;
import org.bukkit.entity.Slime;
import org.bukkit.event.entity.SlimeSplitEvent;
import org.openbukkit.registry.SoundHolders;

/**
 * Members of the older API (Paper 1.21 with Adventure 4) whose descriptor changed in the current
 * API, for plugins built against it: {@link LegacyApi} replaces each use (a call, or a read of a
 * static field) with a call of the static method here that {@link Replaces} names it. An instance
 * method's adapter takes the receiver first. Members that are gone without a counterpart are left
 * as they are, as on Paper; {@code scripts/ApiSignatures.java} lists them and checks this table.
 */
public final class LegacyAdapters {
    private LegacyAdapters() {}

    /** The replaced member: {@code owner.name(descriptor)} or {@code owner.name:type} (internal names). */
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    public @interface Replaces {
        String value();
    }

    // ----- Slimes and magma cubes have a common supertype (AbstractCubeMob); a magma cube was a Slime.

    @Replaces("com/destroystokyo/paper/event/entity/SlimePathfindEvent.getEntity()Lorg/bukkit/entity/Slime;")
    public static Slime slimePathfindEntity(SlimePathfindEvent event) {
        return slime(event.getEntity());
    }

    @Replaces("org/bukkit/event/entity/SlimeSplitEvent.getEntity()Lorg/bukkit/entity/Slime;")
    public static Slime slimeSplitEntity(SlimeSplitEvent event) {
        return slime(event.getEntity());
    }

    /** A cube mob as the older API saw it: a magma cube is given as an entity that is a Slime too. */
    static Slime slime(AbstractCubeMob mob) {
        if (mob == null || mob instanceof Slime) {
            return (Slime) mob;
        }
        if (mob instanceof VEntity e) {
            return (Slime) VEntity.alsoAs(e, Slime.class);
        }
        throw new ClassCastException(mob.getClass().getName() + " is no " + Slime.class.getName());
    }

    // ----- Damage type tags became registry key sets (a tag is one).

    @Replaces("io/papermc/paper/datacomponent/item/BlocksAttacks.bypassedBy()Lio/papermc/paper/registry/tag/TagKey;")
    public static TagKey<DamageType> bypassedBy(BlocksAttacks blocks) {
        return tagKey(blocks.bypassedBy());
    }

    @Replaces(
            "io/papermc/paper/datacomponent/item/BlocksAttacks$Builder.bypassedBy(Lio/papermc/paper/registry/tag/TagKey;)"
                + "Lio/papermc/paper/datacomponent/item/BlocksAttacks$Builder;")
    public static BlocksAttacks.Builder bypassedBy(BlocksAttacks.Builder builder, TagKey<DamageType> tag) {
        return builder.bypassedBy(keySet(tag));
    }

    @Replaces("io/papermc/paper/datacomponent/item/DamageResistant.types()Lio/papermc/paper/registry/tag/TagKey;")
    public static TagKey<DamageType> types(DamageResistant resistant) {
        return tagKey(resistant.types());
    }

    @Replaces(
            "io/papermc/paper/datacomponent/item/DamageResistant.damageResistant(Lio/papermc/paper/registry/tag/TagKey;)"
                + "Lio/papermc/paper/datacomponent/item/DamageResistant;")
    public static DamageResistant damageResistant(TagKey<DamageType> tag) {
        return DamageResistant.damageResistant(keySet(tag));
    }

    private static <T extends org.bukkit.Keyed> TagKey<T> tagKey(RegistryKeySet<T> set) {
        return set instanceof Tag<T> tag ? tag.tagKey() : null;
    }

    private static <T extends org.bukkit.Keyed> RegistryKeySet<T> keySet(TagKey<T> tag) {
        return tag == null
                ? null
                : RegistryAccess.registryAccess().getRegistry(tag.registryKey()).getTag(tag);
    }

    // ----- Adventure 5 sends messages without a sender identity (the client no longer uses it).

    @Replaces("net/kyori/adventure/audience/Audience.sendMessage(Lnet/kyori/adventure/identity/Identity;"
            + "Lnet/kyori/adventure/text/Component;)V")
    public static void sendMessage(Audience audience, Identity source, Component message) {
        audience.sendMessage(message);
    }

    @Replaces("net/kyori/adventure/audience/Audience.sendMessage(Lnet/kyori/adventure/identity/Identity;"
            + "Lnet/kyori/adventure/text/ComponentLike;)V")
    public static void sendMessage(Audience audience, Identity source, ComponentLike message) {
        audience.sendMessage(message);
    }

    @Replaces("net/kyori/adventure/audience/Audience.sendMessage(Lnet/kyori/adventure/identity/Identified;"
            + "Lnet/kyori/adventure/text/Component;)V")
    public static void sendMessage(Audience audience, Identified source, Component message) {
        audience.sendMessage(message);
    }

    @Replaces("net/kyori/adventure/audience/Audience.sendMessage(Lnet/kyori/adventure/identity/Identified;"
            + "Lnet/kyori/adventure/text/ComponentLike;)V")
    public static void sendMessage(Audience audience, Identified source, ComponentLike message) {
        audience.sendMessage(message);
    }

    // ----- Click event actions have a type of their own each (the constants were of the enum type).

    @Replaces(
            "net/kyori/adventure/text/event/ClickEvent$Action.OPEN_URL:Lnet/kyori/adventure/text/event/ClickEvent$Action;")
    public static ClickEvent.Action<?> openUrl() {
        return ClickEvent.Action.OPEN_URL;
    }

    @Replaces(
            "net/kyori/adventure/text/event/ClickEvent$Action.OPEN_FILE:Lnet/kyori/adventure/text/event/ClickEvent$Action;")
    public static ClickEvent.Action<?> openFile() {
        return ClickEvent.Action.OPEN_FILE;
    }

    @Replaces(
            "net/kyori/adventure/text/event/ClickEvent$Action.RUN_COMMAND:Lnet/kyori/adventure/text/event/ClickEvent$Action;")
    public static ClickEvent.Action<?> runCommand() {
        return ClickEvent.Action.RUN_COMMAND;
    }

    @Replaces(
            "net/kyori/adventure/text/event/ClickEvent$Action.SUGGEST_COMMAND:Lnet/kyori/adventure/text/event/ClickEvent$Action;")
    public static ClickEvent.Action<?> suggestCommand() {
        return ClickEvent.Action.SUGGEST_COMMAND;
    }

    @Replaces(
            "net/kyori/adventure/text/event/ClickEvent$Action.CHANGE_PAGE:Lnet/kyori/adventure/text/event/ClickEvent$Action;")
    public static ClickEvent.Action<?> changePage() {
        return ClickEvent.Action.CHANGE_PAGE;
    }

    @Replaces(
            "net/kyori/adventure/text/event/ClickEvent$Action.COPY_TO_CLIPBOARD:Lnet/kyori/adventure/text/event/ClickEvent$Action;")
    public static ClickEvent.Action<?> copyToClipboard() {
        return ClickEvent.Action.COPY_TO_CLIPBOARD;
    }

    @Replaces(
            "net/kyori/adventure/text/event/ClickEvent$Action.SHOW_DIALOG:Lnet/kyori/adventure/text/event/ClickEvent$Action;")
    public static ClickEvent.Action<?> showDialog() {
        return ClickEvent.Action.SHOW_DIALOG;
    }

    @Replaces(
            "net/kyori/adventure/text/event/ClickEvent$Action.CUSTOM:Lnet/kyori/adventure/text/event/ClickEvent$Action;")
    public static ClickEvent.Action<?> custom() {
        return ClickEvent.Action.CUSTOM;
    }
    // ----- Sound events of item components became sounds (registered or inlined) instead of keys.

    /** A sound's key as the older API gave it: its location. */
    static Key soundKey(org.bukkit.Sound sound) {
        return sound == null ? null : sound.location();
    }

    /** The sound of an older API key: the registered one, else an inlined sound of that location. */
    static org.bukkit.Sound sound(Key key) {
        return key == null ? null : SoundHolders.named(key.asString());
    }

    @Replaces("io/papermc/paper/datacomponent/item/BlocksAttacks.blockSound()Lnet/kyori/adventure/key/Key;")
    public static Key blocksAttacksBlockSound(BlocksAttacks component) {
        return soundKey(component.blockSound());
    }

    @Replaces(
            "io/papermc/paper/datacomponent/item/BlocksAttacks$Builder.blockSound(Lnet/kyori/adventure/key/Key;)Lio/papermc/paper/datacomponent/item/BlocksAttacks$Builder;")
    public static BlocksAttacks.Builder blocksAttacksBlockSound(BlocksAttacks.Builder builder, Key key) {
        return builder.blockSound(sound(key));
    }

    @Replaces("io/papermc/paper/datacomponent/item/BlocksAttacks.disableSound()Lnet/kyori/adventure/key/Key;")
    public static Key blocksAttacksDisableSound(BlocksAttacks component) {
        return soundKey(component.disableSound());
    }

    @Replaces(
            "io/papermc/paper/datacomponent/item/BlocksAttacks$Builder.disableSound(Lnet/kyori/adventure/key/Key;)Lio/papermc/paper/datacomponent/item/BlocksAttacks$Builder;")
    public static BlocksAttacks.Builder blocksAttacksDisableSound(BlocksAttacks.Builder builder, Key key) {
        return builder.disableSound(sound(key));
    }

    @Replaces("io/papermc/paper/datacomponent/item/Consumable.sound()Lnet/kyori/adventure/key/Key;")
    public static Key consumableSound(Consumable component) {
        return soundKey(component.sound());
    }

    @Replaces(
            "io/papermc/paper/datacomponent/item/Consumable$Builder.sound(Lnet/kyori/adventure/key/Key;)Lio/papermc/paper/datacomponent/item/Consumable$Builder;")
    public static Consumable.Builder consumableSound(Consumable.Builder builder, Key key) {
        return builder.sound(sound(key));
    }

    @Replaces("io/papermc/paper/datacomponent/item/Equippable.equipSound()Lnet/kyori/adventure/key/Key;")
    public static Key equippableEquipSound(Equippable component) {
        return soundKey(component.equipSound());
    }

    @Replaces(
            "io/papermc/paper/datacomponent/item/Equippable$Builder.equipSound(Lnet/kyori/adventure/key/Key;)Lio/papermc/paper/datacomponent/item/Equippable$Builder;")
    public static Equippable.Builder equippableEquipSound(Equippable.Builder builder, Key key) {
        return builder.equipSound(sound(key));
    }

    @Replaces("io/papermc/paper/datacomponent/item/Equippable.shearSound()Lnet/kyori/adventure/key/Key;")
    public static Key equippableShearSound(Equippable component) {
        return soundKey(component.shearSound());
    }

    @Replaces(
            "io/papermc/paper/datacomponent/item/Equippable$Builder.shearSound(Lnet/kyori/adventure/key/Key;)Lio/papermc/paper/datacomponent/item/Equippable$Builder;")
    public static Equippable.Builder equippableShearSound(Equippable.Builder builder, Key key) {
        return builder.shearSound(sound(key));
    }

    @Replaces("io/papermc/paper/datacomponent/item/KineticWeapon.hitSound()Lnet/kyori/adventure/key/Key;")
    public static Key kineticWeaponHitSound(KineticWeapon component) {
        return soundKey(component.hitSound());
    }

    @Replaces(
            "io/papermc/paper/datacomponent/item/KineticWeapon$Builder.hitSound(Lnet/kyori/adventure/key/Key;)Lio/papermc/paper/datacomponent/item/KineticWeapon$Builder;")
    public static KineticWeapon.Builder kineticWeaponHitSound(KineticWeapon.Builder builder, Key key) {
        return builder.hitSound(sound(key));
    }

    @Replaces("io/papermc/paper/datacomponent/item/KineticWeapon.sound()Lnet/kyori/adventure/key/Key;")
    public static Key kineticWeaponSound(KineticWeapon component) {
        return soundKey(component.sound());
    }

    @Replaces(
            "io/papermc/paper/datacomponent/item/KineticWeapon$Builder.sound(Lnet/kyori/adventure/key/Key;)Lio/papermc/paper/datacomponent/item/KineticWeapon$Builder;")
    public static KineticWeapon.Builder kineticWeaponSound(KineticWeapon.Builder builder, Key key) {
        return builder.sound(sound(key));
    }

    @Replaces("io/papermc/paper/datacomponent/item/PiercingWeapon.hitSound()Lnet/kyori/adventure/key/Key;")
    public static Key piercingWeaponHitSound(PiercingWeapon component) {
        return soundKey(component.hitSound());
    }

    @Replaces(
            "io/papermc/paper/datacomponent/item/PiercingWeapon$Builder.hitSound(Lnet/kyori/adventure/key/Key;)Lio/papermc/paper/datacomponent/item/PiercingWeapon$Builder;")
    public static PiercingWeapon.Builder piercingWeaponHitSound(PiercingWeapon.Builder builder, Key key) {
        return builder.hitSound(sound(key));
    }

    @Replaces("io/papermc/paper/datacomponent/item/PiercingWeapon.sound()Lnet/kyori/adventure/key/Key;")
    public static Key piercingWeaponSound(PiercingWeapon component) {
        return soundKey(component.sound());
    }

    @Replaces(
            "io/papermc/paper/datacomponent/item/PiercingWeapon$Builder.sound(Lnet/kyori/adventure/key/Key;)Lio/papermc/paper/datacomponent/item/PiercingWeapon$Builder;")
    public static PiercingWeapon.Builder piercingWeaponSound(PiercingWeapon.Builder builder, Key key) {
        return builder.sound(sound(key));
    }

    @Replaces(
            "io/papermc/paper/datacomponent/item/consumable/ConsumeEffect$PlaySound.sound()Lnet/kyori/adventure/key/Key;")
    public static Key playSoundSound(ConsumeEffect.PlaySound effect) {
        return soundKey(effect.sound());
    }

    @Replaces(
            "io/papermc/paper/datacomponent/item/consumable/ConsumeEffect.playSoundConsumeEffect(Lnet/kyori/adventure/key/Key;)"
                + "Lio/papermc/paper/datacomponent/item/consumable/ConsumeEffect$PlaySound;")
    public static ConsumeEffect.PlaySound playSoundConsumeEffect(Key key) {
        return ConsumeEffect.playSoundConsumeEffect(sound(key));
    }
}
