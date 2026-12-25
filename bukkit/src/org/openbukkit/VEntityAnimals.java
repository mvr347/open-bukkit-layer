// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static org.openbukkit.VEntityKinds.b;
import static org.openbukkit.VEntityKinds.bool;
import static org.openbukkit.VEntityKinds.integer;
import static org.openbukkit.VEntityKinds.merge;
import static org.openbukkit.VEntityKinds.nbt;
import static org.openbukkit.VEntityMobs.byId;
import static org.openbukkit.VEntityMobs.dye;
import static org.openbukkit.VEntityMobs.setPos;

import io.papermc.paper.potion.SuspiciousEffectEntry;
import io.papermc.paper.registry.RegistryKey;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.entity.*;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/** The entity kinds of foxes, bees, pandas, other animals and mooshrooms ({@link VEntityMobs} registers them). */
final class VEntityAnimals {
    private VEntityAnimals() {}

    // ----- Foxes, bees, pandas and other animals

    static List<UUID> trusted(Entity e) {
        List<UUID> out = new ArrayList<>();
        if (nbt(e).get("Trusted") instanceof List<?> l) {
            for (Object o : l) {
                UUID id = VEntityKinds.uuid(o);
                if (id != null) {
                    out.add(id);
                }
            }
        }
        return out;
    }

    static void setTrusted(Entity e, List<UUID> ids) {
        List<Object> l = new ArrayList<>();
        for (UUID id : ids) {
            l.add(VEntityKinds.uuidNbt(id));
        }
        merge(e, "Trusted", l);
    }

    public interface KFox extends Fox {
        @Override
        default Fox.Type getFoxType() {
            Fox.Type t = VEntityKinds.named(Fox.Type.class, nbt(this).get("Type"));
            return t == null ? Fox.Type.RED : t;
        }

        @Override
        default void setFoxType(Fox.Type type) {
            merge(this, "Type", VEntityKinds.name(VEntityKinds.notNull(type, "Type")));
        }

        @Override
        default boolean isCrouching() {
            return bool(this, "Crouching");
        }

        @Override
        default void setCrouching(boolean crouching) {
            merge(this, "Crouching", b(crouching));
        }

        @Override
        default void setSleeping(boolean sleeping) {
            merge(this, "Sleeping", b(sleeping));
        }

        @Override
        default AnimalTamer getFirstTrustedPlayer() {
            List<UUID> t = trusted(this);
            return t.isEmpty() ? null : Bukkit.getOfflinePlayer(t.get(0));
        }

        @Override
        default void setFirstTrustedPlayer(AnimalTamer player) {
            List<UUID> t = trusted(this);
            if (player == null) {
                if (t.size() > 1) {
                    throw new IllegalStateException("Must remove the second trusted player first");
                }
                t.clear();
            } else if (t.isEmpty()) {
                t.add(player.getUniqueId());
            } else {
                t.set(0, player.getUniqueId());
            }
            setTrusted(this, t);
        }

        @Override
        default AnimalTamer getSecondTrustedPlayer() {
            List<UUID> t = trusted(this);
            return t.size() < 2 ? null : Bukkit.getOfflinePlayer(t.get(1));
        }

        @Override
        default void setSecondTrustedPlayer(AnimalTamer player) {
            List<UUID> t = trusted(this);
            if (player != null && t.isEmpty()) {
                throw new IllegalStateException("Must set the first trusted player first");
            }
            List<UUID> out = new ArrayList<>(t.subList(0, Math.min(1, t.size())));
            if (player != null) {
                out.add(player.getUniqueId());
            }
            setTrusted(this, out);
        }
    }

    public interface KBee extends Bee {
        @Override
        default Location getHive() {
            return VEntityKinds.pos(this, nbt(this).get("hive_pos"));
        }

        @Override
        default void setHive(Location at) {
            setPos(this, "hive_pos", at);
        }

        @Override
        default Location getFlower() {
            return VEntityKinds.pos(this, nbt(this).get("flower_pos"));
        }

        @Override
        default void setFlower(Location at) {
            setPos(this, "flower_pos", at);
        }

        @Override
        default boolean hasNectar() {
            return bool(this, "HasNectar");
        }

        @Override
        default void setHasNectar(boolean nectar) {
            merge(this, "HasNectar", b(nectar));
        }

        @Override
        default boolean hasStung() {
            return bool(this, "HasStung");
        }

        @Override
        default void setHasStung(boolean stung) {
            merge(this, "HasStung", b(stung));
        }

        @Override
        default int getCannotEnterHiveTicks() {
            return integer(this, "CannotEnterHiveTicks", 0);
        }

        @Override
        default void setCannotEnterHiveTicks(int ticks) {
            merge(this, "CannotEnterHiveTicks", ticks);
        }

        @Override
        default int getCropsGrownSincePollination() {
            return integer(this, "CropsGrownSincePollination", 0);
        }

        @Override
        default void setCropsGrownSincePollination(int crops) {
            merge(this, "CropsGrownSincePollination", crops);
        }

        @Override
        default int getTicksSincePollination() {
            return integer(this, "TicksSincePollination", 0);
        }

        @Override
        default void setTicksSincePollination(int ticks) {
            merge(this, "TicksSincePollination", ticks);
        }
    }

    public interface KPanda extends Panda {
        @Override
        default Panda.Gene getMainGene() {
            Panda.Gene g = VEntityKinds.named(Panda.Gene.class, nbt(this).get("MainGene"));
            return g == null ? Panda.Gene.NORMAL : g;
        }

        @Override
        default void setMainGene(Panda.Gene gene) {
            merge(this, "MainGene", VEntityKinds.name(VEntityKinds.notNull(gene, "Gene")));
        }

        @Override
        default Panda.Gene getHiddenGene() {
            Panda.Gene g = VEntityKinds.named(Panda.Gene.class, nbt(this).get("HiddenGene"));
            return g == null ? Panda.Gene.NORMAL : g;
        }

        @Override
        default void setHiddenGene(Panda.Gene gene) {
            merge(this, "HiddenGene", VEntityKinds.name(VEntityKinds.notNull(gene, "Gene")));
        }

        /** The gene that shows: a recessive main gene only when both genes are it. */
        @Override
        default Panda.Gene getCombinedGene() {
            Panda.Gene main = getMainGene();
            return main.isRecessive() && main != getHiddenGene() ? Panda.Gene.NORMAL : main;
        }
    }

    public interface KRabbit extends Rabbit {
        @Override
        default Rabbit.Type getRabbitType() {
            int id = integer(this, "RabbitType", 0);
            return id == 99 ? Rabbit.Type.THE_KILLER_BUNNY : byId(Rabbit.Type.values(), id, Rabbit.Type.BROWN);
        }

        @Override
        default void setRabbitType(Rabbit.Type type) {
            VEntityKinds.notNull(type, "Type");
            merge(this, "RabbitType", type == Rabbit.Type.THE_KILLER_BUNNY ? 99 : type.ordinal());
        }

        @Override
        default int getMoreCarrotTicks() {
            return integer(this, "MoreCarrotTicks", 0);
        }

        @Override
        default void setMoreCarrotTicks(int ticks) {
            merge(this, "MoreCarrotTicks", ticks);
        }
    }

    public interface KParrot extends Parrot {
        @Override
        default Parrot.Variant getVariant() {
            return byId(Parrot.Variant.values(), nbt(this).get("Variant"), Parrot.Variant.RED);
        }

        @Override
        default void setVariant(Parrot.Variant v) {
            merge(this, "Variant", VEntityKinds.notNull(v, "Variant").ordinal());
        }
    }

    public interface KAxolotl extends Axolotl {
        @Override
        default Axolotl.Variant getVariant() {
            return byId(Axolotl.Variant.values(), nbt(this).get("Variant"), Axolotl.Variant.LUCY);
        }

        @Override
        default void setVariant(Axolotl.Variant v) {
            merge(this, "Variant", VEntityKinds.notNull(v, "Variant").ordinal());
        }
    }

    public interface KGoat extends Goat {
        @Override
        default boolean hasLeftHorn() {
            return VEntityKinds.bool(this, "HasLeftHorn", true);
        }

        @Override
        default void setLeftHorn(boolean horn) {
            merge(this, "HasLeftHorn", b(horn));
        }

        @Override
        default boolean hasRightHorn() {
            return VEntityKinds.bool(this, "HasRightHorn", true);
        }

        @Override
        default void setRightHorn(boolean horn) {
            merge(this, "HasRightHorn", b(horn));
        }

        @Override
        default boolean isScreaming() {
            return bool(this, "IsScreamingGoat");
        }

        @Override
        default void setScreaming(boolean screaming) {
            merge(this, "IsScreamingGoat", b(screaming));
        }
    }

    public interface KTurtle extends Turtle {
        @Override
        default Location getHome() {
            // Without a home in its data, where it is: Vanilla sets the home where a turtle spawns.
            Location home = VEntityKinds.pos(this, nbt(this).get("home_pos"));
            if (home == null) {
                Location at = getLocation();
                home = new Location(at.getWorld(), at.getBlockX(), at.getBlockY(), at.getBlockZ());
            }
            return home;
        }

        @Override
        default void setHome(Location at) {
            setPos(this, "home_pos", VEntityKinds.notNull(at, "Home"));
        }

        @Override
        default boolean hasEgg() {
            return bool(this, "has_egg");
        }

        @Override
        default void setHasEgg(boolean egg) {
            merge(this, "has_egg", b(egg));
        }
    }

    public interface KDolphin extends Dolphin {
        @Override
        default int getMoistness() {
            return integer(this, "Moistness", 2400);
        }

        @Override
        default void setMoistness(int moistness) {
            merge(this, "Moistness", moistness);
        }

        @Override
        default boolean hasFish() {
            return bool(this, "GotFish");
        }

        @Override
        default void setHasFish(boolean fish) {
            merge(this, "GotFish", b(fish));
        }
    }

    public interface KPufferFish extends PufferFish {
        @Override
        default int getPuffState() {
            return integer(this, "PuffState", 0);
        }

        @Override
        default void setPuffState(int state) {
            if (state < 0 || state > 2) {
                throw new IllegalArgumentException("Puff state must be between 0 and 2");
            }
            merge(this, "PuffState", state);
        }
    }

    /** A tropical fish's packed variant: size, pattern, body color, pattern color (a byte each). */
    static int fishVariant(Entity e) {
        return integer(e, "Variant", 0);
    }

    public interface KTropicalFish extends TropicalFish {
        @Override
        default DyeColor getPatternColor() {
            return dye(fishVariant(this) >>> 24 & 0xff, DyeColor.WHITE);
        }

        @Override
        default void setPatternColor(DyeColor color) {
            merge(
                    this,
                    "Variant",
                    fishVariant(this) & 0x00ffffff
                            | VEntityKinds.notNull(color, "Color").ordinal() << 24);
        }

        @Override
        default DyeColor getBodyColor() {
            return dye(fishVariant(this) >> 16 & 0xff, DyeColor.WHITE);
        }

        @Override
        default void setBodyColor(DyeColor color) {
            merge(
                    this,
                    "Variant",
                    fishVariant(this) & 0xff00ffff
                            | VEntityKinds.notNull(color, "Color").ordinal() << 16);
        }

        @Override
        default TropicalFish.Pattern getPattern() {
            int v = fishVariant(this);
            return byId(TropicalFish.Pattern.values(), (v & 0xff) * 6 + (v >> 8 & 0xff), TropicalFish.Pattern.KOB);
        }

        @Override
        default void setPattern(TropicalFish.Pattern pattern) {
            int p = VEntityKinds.notNull(pattern, "Pattern").ordinal();
            merge(this, "Variant", fishVariant(this) & 0xffff0000 | (p % 6) << 8 | p / 6);
        }
    }

    // ----- Mooshrooms

    static List<SuspiciousEffectEntry> stew(Entity e) {
        List<SuspiciousEffectEntry> out = new ArrayList<>();
        if (nbt(e).get("stew_effects") instanceof List<?> l) {
            for (Object o : l) {
                if (!(o instanceof Map<?, ?> m)) throw new IllegalStateException("Invalid stew effect");
                PotionEffectType t = VEntityKinds.registry(RegistryKey.MOB_EFFECT, m.get("id"));
                if (t == null) throw new IllegalStateException("Unknown stew effect");
                out.add(SuspiciousEffectEntry.create(t, m.get("duration") instanceof Number d ? d.intValue() : 160));
            }
        }
        return out;
    }

    static void setStew(Entity e, List<SuspiciousEffectEntry> entries) {
        List<Object> l = new ArrayList<>();
        for (SuspiciousEffectEntry s : entries) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", VEntityKinds.key(s.effect()));
            m.put("duration", s.duration());
            l.add(m);
        }
        merge(e, "stew_effects", l);
    }

    public interface KMushroomCow extends MushroomCow {
        @Override
        default MushroomCow.Variant getVariant() {
            MushroomCow.Variant v =
                    VEntityKinds.named(MushroomCow.Variant.class, nbt(this).get("Type"));
            return v == null ? MushroomCow.Variant.RED : v;
        }

        @Override
        default void setVariant(MushroomCow.Variant v) {
            merge(this, "Type", VEntityKinds.name(VEntityKinds.notNull(v, "Variant")));
        }

        @Override
        default List<SuspiciousEffectEntry> getStewEffects() {
            return stew(this);
        }

        @Override
        default void setStewEffects(List<SuspiciousEffectEntry> effects) {
            setStew(this, effects == null ? List.of() : effects);
        }

        @Override
        default boolean hasEffectsForNextStew() {
            return !stew(this).isEmpty();
        }

        @Override
        default List<PotionEffect> getEffectsForNextStew() {
            List<PotionEffect> out = new ArrayList<>();
            for (SuspiciousEffectEntry s : stew(this)) {
                out.add(new PotionEffect(s.effect(), s.duration(), 0));
            }
            return out;
        }

        @Override
        default boolean addEffectToNextStew(PotionEffect effect, boolean overwrite) {
            VEntityKinds.notNull(effect, "Effect");
            return addEffectToNextStew(SuspiciousEffectEntry.create(effect.getType(), effect.getDuration()), overwrite);
        }

        @Override
        default boolean addEffectToNextStew(SuspiciousEffectEntry entry, boolean overwrite) {
            VEntityKinds.notNull(entry, "Effect");
            List<SuspiciousEffectEntry> all = stew(this);
            for (int i = 0; i < all.size(); i++) {
                if (all.get(i).effect().equals(entry.effect())) {
                    if (!overwrite || all.get(i).equals(entry)) {
                        return false;
                    }
                    all.set(i, entry);
                    setStew(this, all);
                    return stew(this).equals(all);
                }
            }
            all.add(entry);
            setStew(this, all);
            return stew(this).equals(all);
        }

        @Override
        default boolean removeEffectFromNextStew(PotionEffectType type) {
            List<SuspiciousEffectEntry> all = stew(this);
            if (!all.removeIf(s -> s.effect().equals(type))) {
                return false;
            }
            setStew(this, all);
            return stew(this).equals(all);
        }

        @Override
        default boolean hasEffectForNextStew(PotionEffectType type) {
            return stew(this).stream().anyMatch(s -> s.effect().equals(type));
        }

        @Override
        default void clearEffectsForNextStew() {
            setStew(this, List.of());
        }
    }
}
