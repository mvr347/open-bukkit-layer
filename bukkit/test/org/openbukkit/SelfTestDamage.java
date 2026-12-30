// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

/** Self test part: the modifiers and causes of the damage events. */
final class SelfTestDamage {
    private SelfTestDamage() {}

    static void run() {
        damageModifiersFromTheEvent();
        damageOfNobody();
        damageCausesOfHits();
        knownDamageCauses();
    }

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    /**
     * The modifiers built from the damage event's reductions (events 1.41) take what the server
     * takes: 20 damage against 9 armour with 3 toughness, Resistance II and 4 absorption leave
     * 7.136 to the health ({@code CombatRules}, Resistance's fifths, then absorption).
     */
    private static void damageModifiersFromTheEvent() {
        var m = DamageModifiers.of(null, 20.0, 0f, true, 9f, 3f, 1, 4.0);
        double left =
                m.values().values().stream().mapToDouble(Double::doubleValue).sum();
        float armored = 20f * (1f - 1.8f / 25f);
        double expected = armored * 15 / 25.0f - 4.0;
        check(Math.abs(left - expected) < 1e-4, "damage modifiers from the event's reductions: " + left);
        check(
                m.values().get(org.bukkit.event.entity.EntityDamageEvent.DamageModifier.HARD_HAT) == -0.0,
                "no helmet modifier without a type that damages helmets");
        var none = DamageModifiers.of(null, 20.0, 0f, false, 0f, 0f, -1, 0.0);
        check(
                none.values().get(org.bukkit.event.entity.EntityDamageEvent.DamageModifier.RESISTANCE) == -0.0,
                "no Resistance modifier for an amplifier of -1");
        check(
                m.values().keySet() == m.functions().keySet()
                        && none.values().keySet() == none.functions().keySet()
                        && none.values().keySet().equals(none.values().keySet()),
                "the values and functions share one key set (the event's constructor compares them)");
        var values = m.values().values();
        check(
                values.stream().allMatch(java.util.Objects::nonNull)
                        && !values.stream().allMatch(v -> v == 20.0)
                        && values.stream().toList().equals(java.util.List.copyOf(values)),
                "the modifiers' values answer allMatch and the other stream operations from the map");
    }

    /** Damage without an attacker or a block keeps only the causes Paper gives it then. */
    private static void damageOfNobody() {
        for (String type : new String[] {"thrown", "arrow", "mob_attack", "indirect_magic", "in_fire", "explosion"}) {
            check(
                    WorldEvents.causeOfNobody("minecraft:" + type)
                            == org.bukkit.event.entity.EntityDamageEvent.DamageCause.CUSTOM,
                    type + " damage of nobody has the cause CUSTOM");
        }
        check(
                WorldEvents.causeOfNobody("minecraft:fall")
                                == org.bukkit.event.entity.EntityDamageEvent.DamageCause.FALL
                        && WorldEvents.causeOfNobody("minecraft:magic")
                                == org.bukkit.event.entity.EntityDamageEvent.DamageCause.MAGIC,
                "fall and magic damage of nobody keep their causes");
    }

    /** The cause of each damage type by who hit, as Paper's {@code CraftEventFactory} decides it. */
    private static void damageCausesOfHits() {
        var own = java.util.Map.of(
                "thorns", "THORNS",
                "sonic_boom", "SONIC_BOOM",
                "falling_stalactite", "FALLING_BLOCK",
                "falling_block", "FALLING_BLOCK",
                "falling_anvil", "FALLING_BLOCK",
                "lightning_bolt", "LIGHTNING",
                "dragon_breath", "DRAGON_BREATH",
                "magic", "MAGIC",
                "sulfur_cube_hot", "CONTACT",
                "explosion", "ENTITY_EXPLOSION");
        own.forEach((type, name) -> hit(type, org.bukkit.entity.Evoker.class, name));
        for (String type : new String[] {
            "indirect_magic", "mob_attack", "player_attack", "mace_smash", "spear", "sting", "generic", "arrow",
            "thrown", "fall", "wither", "in_fire", "cactus", "out_of_world", "generic_kill", "bad_respawn_point"
        }) {
            hit(type, org.bukkit.entity.Guardian.class, "ENTITY_ATTACK");
        }
        hit("indirect_magic", org.bukkit.entity.EvokerFangs.class, "ENTITY_ATTACK");
        hit("magic", org.bukkit.entity.EvokerFangs.class, "MAGIC");
        hit("indirect_magic", org.bukkit.entity.AreaEffectCloud.class, "ENTITY_ATTACK");
        hit("indirect_magic", org.bukkit.entity.ThrownPotion.class, "MAGIC");
        hit("magic", org.bukkit.entity.WitherSkull.class, "PROJECTILE");
        hit("ender_pearl", org.bukkit.entity.EnderPearl.class, "PROJECTILE");
        hit("fireworks", org.bukkit.entity.Firework.class, "ENTITY_EXPLOSION");
        hit("explosion", org.bukkit.entity.TNTPrimed.class, "BLOCK_EXPLOSION");

        // a death nobody listened to the damage of: only the causer is known
        caused("indirect_magic", org.bukkit.entity.Guardian.class, "ENTITY_ATTACK");
        caused("indirect_magic", org.bukkit.entity.Evoker.class, "ENTITY_ATTACK");
        caused("indirect_magic", org.bukkit.entity.Witch.class, "MAGIC");
        caused("arrow", org.bukkit.entity.Skeleton.class, "PROJECTILE");
        caused("mace_smash", org.bukkit.entity.Player.class, "ENTITY_ATTACK");
        caused("fireworks", org.bukkit.entity.Player.class, "ENTITY_EXPLOSION");
        for (String type : new String[] {"hot_floor", "campfire", "cactus", "sweet_berry_bush", "stalagmite"}) {
            check(
                    WorldEvents.cause("minecraft:" + type).name().equals("CONTACT"),
                    "damage by a block of type " + type + " is CONTACT");
        }
    }

    private static void hit(String type, Class<? extends org.bukkit.entity.Entity> damager, String cause) {
        var is = WorldEvents.causeOfHit("minecraft:" + type, some(damager));
        check(is.name().equals(cause), type + " by " + damager.getSimpleName() + " is " + cause + ": " + is);
    }

    private static void caused(String type, Class<? extends org.bukkit.entity.Entity> causer, String cause) {
        var is = WorldEvents.causeOfCauser("minecraft:" + type, some(causer));
        check(is.name().equals(cause), type + " caused by " + causer.getSimpleName() + " is " + cause + ": " + is);
    }

    private static org.bukkit.entity.Entity some(Class<? extends org.bukkit.entity.Entity> kind) {
        return (org.bukkit.entity.Entity) java.lang.reflect.Proxy.newProxyInstance(
                kind.getClassLoader(), new Class<?>[] {kind}, (proxy, method, args) -> null);
    }

    /** The causes Paper names at the damage itself, by the origin the server tells. */
    private static void knownDamageCauses() {
        var causes = java.util.Map.of(
                org.openbukkit.abi.SoulEvents.DAMAGE_ORIGIN_POISON, "POISON",
                org.openbukkit.abi.SoulEvents.DAMAGE_ORIGIN_MELTING, "MELTING",
                org.openbukkit.abi.SoulEvents.DAMAGE_ORIGIN_SWEEP_ATTACK, "ENTITY_SWEEP_ATTACK",
                org.openbukkit.abi.SoulEvents.DAMAGE_ORIGIN_DRY_OUT, "DRYOUT",
                org.openbukkit.abi.SoulEvents.DAMAGE_ORIGIN_TOUCH, "CONTACT");
        causes.forEach((origin, name) -> check(
                WorldEvents.knownCause(origin).name().equals(name), "damage of origin " + origin + " is " + name));
        check(
                WorldEvents.knownCause(org.openbukkit.abi.SoulEvents.DAMAGE_ORIGIN_TYPE) == null
                        && WorldEvents.knownCause(99) == null,
                "damage without an origin, or one of a newer server, has the cause of its type");
    }
}
