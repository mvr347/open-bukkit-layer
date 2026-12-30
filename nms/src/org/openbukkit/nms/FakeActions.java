// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.Entity;

/**
 * What a placed player ({@link FakePlayers}) does and what happens to it. Bot plugins write their
 * player's behaviour into its own {@code tick()}, which Paper's level calls: so does the layer, for
 * players whose class has one. The mirror moves, turns and swings there as a client does, and like
 * a client it decides nothing: Soulshale's player deals and takes the damage, eats, dies and drops
 * its items, once, and the mirror shows the result. What Mojang's code would do to the mirror
 * alone meanwhile (its fall damage, its hunger, the item it eats) is left out.
 */
final class FakeActions {
    /** The player whose {@code tick()} runs; null between ticks. */
    private static ServerPlayer ticking;

    /** The layer itself changes a mirror. */
    private static boolean quiet;

    private final ServerPlayer player;
    /**
     * Its class has a {@code tick()} of its own. Any other player its plugin moves with {@code
     * doTick()} from a task, where nothing tells a plugin's hit from the mirror's own fall: what
     * happens to its mirror stays there.
     */
    private final boolean own;
    /** {@link #own}, until it throws. */
    private boolean ticks;

    /** What the mirror and Soulshale's player both had last; a mirror that differs was changed by its plugin. */
    private NmsHost.Vitals vitals;

    /** The effects went both ways once: from then on the server's are the ones it has. */
    private boolean effects;

    /** The layer asks its class's own {@code hurtServer} about a hit of the server's. */
    private boolean asking;
    /** The damage that {@code hurtServer} passed on; NaN when it refused the hit. */
    private float passed;
    /** Its own {@code hurtServer} ran already for the hit that goes to Soulshale now. */
    private boolean asked;

    private int slot = -1;
    private boolean sprinting;
    private boolean sneaking;
    private boolean dead;

    FakeActions(ServerPlayer player) {
        this.player = player;
        this.own = OWN_TICK.get(player.getClass());
        this.ticks = own;
    }

    private static final ClassValue<Boolean> OWN_TICK = overrides("tick");
    private static final ClassValue<Boolean> OWN_HURT =
            overrides("hurtServer", ServerLevel.class, DamageSource.class, float.class);

    /** Whether a class has a method of {@code ServerPlayer} of its own. */
    private static ClassValue<Boolean> overrides(String method, Class<?>... parameters) {
        return new ClassValue<>() {
            @Override
            protected Boolean computeValue(Class<?> type) {
                try {
                    return type.getMethod(method, parameters).getDeclaringClass() != ServerPlayer.class;
                } catch (NoSuchMethodException e) {
                    return false;
                }
            }
        };
    }

    /**
     * Its own {@code tick()}, as Paper's level calls it. One that throws is reported as Paper
     * reports it ({@code guardEntityTick}) and is not called again: Paper takes the player out of its level.
     */
    void tick() {
        if (!ticks) {
            return;
        }
        push();
        pull();
        ServerPlayer outer = ticking;
        ticking = player;
        try {
            player.tick();
        } catch (Throwable t) {
            ticks = false;
            Nms.host().tickFailed(player.getUUID(), t);
        } finally {
            ticking = outer;
        }
        if (FakePlayers.placed(player)) {
            stance();
            pull();
        }
    }

    /** Between ticks: what plugins changed on the mirror goes to Soulshale, what happened there comes back. */
    void betweenTicks() {
        if (ticks) {
            push();
        }
        effects();
        if (ticks) {
            pull();
        }
    }

    /**
     * The mirror's effects as Soulshale's player has them, with the attributes they change: its
     * plugin moves it by them. They pass and end there; those the plugin gave the mirror before it
     * was placed go there first.
     */
    private void effects() {
        UUID id = player.getUUID();
        if (!effects) {
            effects = true;
            for (MobEffectInstance e : List.copyOf(player.getActiveEffects())) {
                Nms.host().addEffect(id, e);
            }
        }
        List<MobEffectInstance> now = Nms.host().effects(id);
        if (now == null || now.isEmpty() && player.getActiveEffectsMap().isEmpty()) {
            return;
        }
        boolean outer = quiet;
        quiet = true;
        try {
            for (MobEffectInstance old : List.copyOf(player.getActiveEffects())) {
                if (now.stream().noneMatch(e -> e.is(old.getEffect()))) {
                    player.removeEffect(old.getEffect());
                }
            }
            for (MobEffectInstance e : now) {
                MobEffectInstance old = player.getActiveEffectsMap().get(e.getEffect());
                if (old == null) {
                    player.addEffect(e);
                } else if (old.getAmplifier() != e.getAmplifier()
                        || old.isAmbient() != e.isAmbient()
                        || old.isVisible() != e.isVisible()
                        || old.showIcon() != e.showIcon()) {
                    player.forceAddEffect(e, null);
                } else if (old.getDuration() != e.getDuration()) {
                    Fields.setInt(old, MobEffectInstance.class, "duration", e.getDuration());
                }
            }
        } finally {
            quiet = outer;
        }
    }

    /** The item in its hand, sprinting and sneaking, as the mirror has them. */
    private void stance() {
        int s = player.getInventory().getSelectedSlot();
        if (s != slot || player.isSprinting() != sprinting || player.isShiftKeyDown() != sneaking) {
            slot = s;
            sprinting = player.isSprinting();
            sneaking = player.isShiftKeyDown();
            Nms.host().stance(player.getUUID(), slot, sprinting, sneaking);
        }
    }

    /** Health and food a plugin set on the mirror, and how it holds itself. */
    private void push() {
        stance();
        if (vitals == null) {
            return;
        }
        NmsHost.Vitals now = vitals(vitals.hurtTicks(), vitals.dead());
        if (!now.equals(vitals)) {
            Nms.host().vitals(player.getUUID(), vitals, now);
        }
    }

    private NmsHost.Vitals vitals(int hurtTicks, boolean isDead) {
        return new NmsHost.Vitals(
                player.getHealth(),
                player.getAbsorptionAmount(),
                player.getFoodData().getFoodLevel(),
                player.getFoodData().getSaturationLevel(),
                hurtTicks,
                isDead);
    }

    private void pull() {
        UUID id = player.getUUID();
        NmsHost.Vitals v = Nms.host().vitals(id);
        if (v == null) {
            return;
        }
        if (vitals == null || v.hurtTicks() > vitals.hurtTicks()) {
            player.hurtDuration = 10;
            player.hurtTime = Math.max(0, v.hurtTicks() - 10);
        }
        player.damageCooldownTime = v.hurtTicks();
        player.setHealth(v.health());
        player.setAbsorptionAmount(v.absorption());
        player.getFoodData().setFoodLevel(v.food());
        player.getFoodData().setSaturation(v.saturation());
        // As the mirror keeps them: it bounds what it is given.
        vitals = vitals(v.hurtTicks(), v.dead());
        if (v.dead() && !dead) {
            dead = true;
            quiet = true;
            try {
                player.die(Nms.host().lastDamage(id));
            } finally {
                quiet = false;
            }
        }
        dead = v.dead();
    }

    // ----- Called by Mojang's code (EntityHooks, through EntityEdits)

    private static FakeActions of(Object entity) {
        FakeActions a = FakePlayers.any() && entity instanceof ServerPlayer p ? FakePlayers.actions(p) : null;
        return a != null && a.own ? a : null;
    }

    /** {@code Player.attack(target)}: Soulshale's player attacks. */
    static boolean attack(Object self, Object target) {
        FakeActions a = of(self);
        if (a == null) {
            return false;
        }
        ServerPlayer p = a.player;
        a.push();
        boolean sprinted = p.isSprinting();
        if (Nms.host().attack(p.getUUID(), (Entity) target)
                && sprinted
                && !Nms.host().sprinting(p.getUUID())) {
            // The hit of a sprinting player slows it down, which Mojang's server leaves to the client too.
            p.setDeltaMovement(p.getDeltaMovement().multiply(0.6, 1, 0.6));
            p.setSprinting(false);
            a.sprinting = false;
        }
        p.resetAttackStrengthTicker();
        a.pull();
        return true;
    }

    /** {@code ServerPlayer.hurtServer}: a plugin's hit goes to Soulshale's player; the mirror's own fall or fire does nothing. */
    static Boolean hurt(Object self, Object source, float amount) {
        FakeActions a = of(self);
        if (a == null) {
            return null;
        }
        if (a.asking) {
            a.passed = amount;
            return true;
        }
        if (ticking == a.player) {
            return false;
        }
        a.push();
        boolean hurt = a.hurt((DamageSource) source, amount);
        a.pull();
        return hurt;
    }

    private boolean hurt(DamageSource source, float amount) {
        asked = true;
        try {
            return Nms.host().hurt(player.getUUID(), source, amount);
        } finally {
            asked = false;
        }
    }

    static boolean hurtsItself(ServerPlayer player) {
        FakeActions a = of(player);
        return a != null && OWN_HURT.get(player.getClass());
    }

    /** {@link Nms#ownHurt}: a hit that came through the mirror's {@code hurtServer} is not asked about twice. */
    static float ownHurt(ServerPlayer player, DamageSource source, float amount) {
        FakeActions a = of(player);
        if (a == null || a.asking || !(player.level() instanceof ServerLevel level)) {
            return amount;
        }
        if (a.asked) {
            a.asked = false;
            return amount;
        }
        a.passed = Float.NaN;
        a.asking = true;
        try {
            player.hurtServer(level, source, amount);
        } finally {
            a.asking = false;
        }
        return a.passed;
    }

    /** {@code ServerPlayer.die}: Soulshale's player died, dropped its items and told the others already. */
    static boolean die(Object self, Object source) {
        FakeActions a = of(self);
        if (a == null) {
            return false;
        }
        if (!quiet && ticking != a.player) {
            a.hurt((DamageSource) source, Float.MAX_VALUE);
        }
        return true;
    }

    /** The actions of any placed player whose effects its plugin changes or its {@code tick()} would pass; else null. */
    private static FakeActions effectsOf(Object entity) {
        return !quiet && FakePlayers.any() && entity instanceof ServerPlayer p ? FakePlayers.actions(p) : null;
    }

    /** {@code addEffect}: Soulshale's player gets the effect, the mirror what came of it. */
    static Boolean addEffect(Object self, Object effect) {
        FakeActions a = effectsOf(self);
        if (a == null) {
            return null;
        }
        boolean added = Nms.host().addEffect(a.player.getUUID(), (MobEffectInstance) effect);
        a.effects();
        return added;
    }

    /** {@code removeEffect}, and {@code removeAllEffects} with null. */
    @SuppressWarnings("unchecked")
    static Boolean removeEffect(Object self, Object type) {
        FakeActions a = effectsOf(self);
        if (a == null) {
            return null;
        }
        boolean removed = Nms.host().removeEffect(a.player.getUUID(), (Holder<MobEffect>) type);
        a.effects();
        return removed;
    }

    /** {@code tickEffects}: they pass and work on Soulshale's player. */
    static boolean tickingEffects(Object self) {
        return effectsOf(self) != null;
    }

    static void swung(Object self, Object hand) {
        if (of(self) instanceof FakeActions a) {
            Nms.host().swing(a.player.getUUID(), hand == InteractionHand.OFF_HAND);
        }
    }

    /** {@code startUsingItem}: Soulshale's player uses the item too, and has what comes of it. */
    static void usingItem(Object self, Object hand) {
        FakeActions a = of(self);
        if (a == null || !a.player.isUsingItem()) {
            return;
        }
        a.push();
        FakePlayers.input(
                a.player,
                new ServerboundUseItemPacket((InteractionHand) hand, 0, a.player.getYRot(), a.player.getXRot()));
    }

    /** {@code releaseUsingItem}: Soulshale's player shoots its bow; the mirror only lowers it. */
    static boolean releasingItem(Object self) {
        FakeActions a = of(self);
        if (a == null) {
            return false;
        }
        if (a.player.isUsingItem()) {
            FakePlayers.input(
                    a.player,
                    new ServerboundPlayerActionPacket(
                            ServerboundPlayerActionPacket.Action.RELEASE_USE_ITEM, BlockPos.ZERO, Direction.DOWN));
            a.player.stopUsingItem();
        }
        return true;
    }

    /** {@code completeUsingItem}: Soulshale's player eats the item. */
    static boolean usedItem(Object self) {
        FakeActions a = of(self);
        if (a == null) {
            return false;
        }
        a.player.stopUsingItem();
        return true;
    }
}
