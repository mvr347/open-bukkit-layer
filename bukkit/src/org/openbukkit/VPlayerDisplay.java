// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** What a player is told, shown and hears: messages, conversations, what it looks at, titles, the tab list, boss bars and sounds. */
public abstract class VPlayerDisplay extends VPlayerMenus {
    protected VPlayerDisplay(VWorld world, UUID uuid) {
        super(world, uuid);
    }

    // ----- Messages

    private void send(String text, int format) {
        var s = Native.scratch();
        SoulPlayers.send_message(Native.plugin, s.uuid(uuid), s.text(text, format));
    }

    @Override
    public void sendMessage(String message) {
        if (message == null) {
            return;
        }
        if (message.indexOf('§') < 0 && message.indexOf('.') < 0) {
            send(message, SoulCore.TEXT_FORMAT_PLAIN);
        } else {
            send(Texts.json(Texts.fromText(message)), SoulCore.TEXT_FORMAT_JSON);
        }
    }

    @Override
    public void sendMessage(String... messages) {
        for (String m : messages) {
            sendMessage(m);
        }
    }

    @Override
    public void sendMessage(UUID sender, String message) {
        sendMessage(message);
    }

    @Override
    public void sendMessage(UUID sender, String... messages) {
        sendMessage(messages);
    }

    @Override
    public void sendMessage(Component message) {
        send(Texts.json(Texts.translated(message, locale())), SoulCore.TEXT_FORMAT_JSON);
    }

    /** Whether the server sends chat of a chat type and deletes signed messages (players 1.16). */
    private static final boolean CHAT_TYPES = Native.minor(SoulPlayers.NAME, SoulPlayers.MAJOR) >= 16;

    @Override
    public void sendMessage(Component message, net.kyori.adventure.chat.ChatType.Bound boundChatType) {
        if (!CHAT_TYPES) {
            sendMessage(message);
            return;
        }
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulPlayers.ChatSpec.SIZE);
        spec.set(JAVA_INT, SoulPlayers.ChatSpec.size, (int) SoulPlayers.ChatSpec.SIZE);
        MemorySegment.copy(
                s.str(boundChatType.type().key().asString()),
                0,
                spec,
                SoulPlayers.ChatSpec.chat_type,
                SoulCore.Str.SIZE);
        Component target = boundChatType.target();
        MemorySegment.copy(
                s.text(Texts.json(Texts.translated(message, locale())), SoulCore.TEXT_FORMAT_JSON),
                0,
                spec,
                SoulPlayers.ChatSpec.message,
                SoulCore.Text.SIZE);
        MemorySegment.copy(
                s.text(Texts.json(Texts.translated(boundChatType.name(), locale())), SoulCore.TEXT_FORMAT_JSON),
                0,
                spec,
                SoulPlayers.ChatSpec.sender,
                SoulCore.Text.SIZE);
        MemorySegment.copy(
                target == null
                        ? s.text("", SoulCore.TEXT_FORMAT_PLAIN)
                        : s.text(Texts.json(Texts.translated(target, locale())), SoulCore.TEXT_FORMAT_JSON),
                0,
                spec,
                SoulPlayers.ChatSpec.target,
                SoulCore.Text.SIZE);
        int status = SoulPlayers.send_chat(Native.plugin, s.uuid(uuid), spec);
        if (status == SoulCore.STATUS_NOT_FOUND) {
            throw new IllegalArgumentException(
                    "Unknown chat type " + boundChatType.type().key());
        }
    }

    @Override
    public void deleteMessage(net.kyori.adventure.chat.SignedMessage.Signature signature) {
        if (CHAT_TYPES) {
            var s = Native.scratch();
            SoulPlayers.delete_chat(Native.plugin, s.uuid(uuid), ClientApi.bytes(s, signature.bytes()));
        }
    }

    @Override
    public void sendRawMessage(String message) {
        sendMessage(message);
    }

    final VConversations conversations = new VConversations();

    // ----- Conversations (VConversations)

    @Override
    public boolean isConversing() {
        return conversations.isConversing();
    }

    @Override
    public void acceptConversationInput(String input) {
        conversations.accept(input);
    }

    @Override
    public boolean beginConversation(org.bukkit.conversations.Conversation conversation) {
        return conversations.begin(conversation);
    }

    @Override
    public void abandonConversation(org.bukkit.conversations.Conversation conversation) {
        conversations.remove(conversation);
    }

    @Override
    public void abandonConversation(
            org.bukkit.conversations.Conversation conversation,
            org.bukkit.conversations.ConversationAbandonedEvent details) {
        conversations.abandon(conversation, details);
    }

    // ----- Eyes and what the player looks at

    @Override
    public double getEyeHeight() {
        return getEyeHeight(false);
    }

    @Override
    public double getEyeHeight(boolean ignorePose) {
        // Vanilla's player dimensions: standing 1.62, crouching 1.27.
        return !ignorePose && isSneaking() ? 1.27 : 1.62;
    }

    @Override
    public Location getEyeLocation() {
        Location eye = new Location(null, 0, 0, 0);
        if (!answersKept() && publishedLocation(eye, true)) return eye;
        Location at = getLocation();
        at.setY(at.getY() + getEyeHeight());
        return at;
    }

    private List<org.bukkit.block.Block> lineOfSight(
            java.util.Set<org.bukkit.Material> transparent, int maxDistance, int maxLength) {
        if (maxDistance > 120) {
            maxDistance = 120;
        }
        List<org.bukkit.block.Block> blocks = new ArrayList<>();
        java.util.Iterator<org.bukkit.block.Block> it = new org.bukkit.util.BlockIterator(this, maxDistance);
        while (it.hasNext()) {
            org.bukkit.block.Block block = it.next();
            blocks.add(block);
            if (maxLength != 0 && blocks.size() > maxLength) {
                blocks.remove(0);
            }
            org.bukkit.Material type = block.getType();
            if (transparent == null ? !type.isAir() : !transparent.contains(type)) {
                break;
            }
        }
        return blocks;
    }

    @Override
    public List<org.bukkit.block.Block> getLineOfSight(
            java.util.Set<org.bukkit.Material> transparent, int maxDistance) {
        return lineOfSight(transparent, maxDistance, 0);
    }

    @Override
    public org.bukkit.block.Block getTargetBlock(java.util.Set<org.bukkit.Material> transparent, int maxDistance) {
        List<org.bukkit.block.Block> blocks = lineOfSight(transparent, maxDistance, 1);
        return blocks.get(0);
    }

    @Override
    public List<org.bukkit.block.Block> getLastTwoTargetBlocks(
            java.util.Set<org.bukkit.Material> transparent, int maxDistance) {
        return lineOfSight(transparent, maxDistance, 2);
    }

    @Override
    public org.bukkit.block.Block getTargetBlockExact(int maxDistance, org.bukkit.FluidCollisionMode mode) {
        org.bukkit.util.RayTraceResult hit = rayTraceBlocks(maxDistance, mode);
        return hit == null ? null : hit.getHitBlock();
    }

    @Override
    public org.bukkit.util.RayTraceResult rayTraceBlocks(double maxDistance, org.bukkit.FluidCollisionMode mode) {
        if (mode == null) {
            throw new IllegalArgumentException("Fluid collision mode cannot be null");
        }
        Location eye = getEyeLocation();
        return getWorld().rayTraceBlocks(eye, eye.getDirection(), maxDistance, mode, false);
    }

    // ----- Titles, action bar, tab list

    @Override
    @SuppressWarnings("deprecation")
    public void sendTitle(String title, String subtitle) {
        sendTitle(title, subtitle, 10, 70, 20);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void sendTitle(String title, String subtitle, int fadeIn, int stay, int fadeOut) {
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulPlayers.TitleSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulPlayers.TitleSpec.size, (int) SoulPlayers.TitleSpec.SIZE);
        spec.asSlice(SoulPlayers.TitleSpec.title, SoulCore.Text.SIZE)
                .copyFrom(
                        EntityApi.json(s, title == null || title.isEmpty() ? "" : Texts.json(Texts.fromString(title))));
        spec.asSlice(SoulPlayers.TitleSpec.subtitle, SoulCore.Text.SIZE)
                .copyFrom(EntityApi.json(
                        s, subtitle == null || subtitle.isEmpty() ? "" : Texts.json(Texts.fromString(subtitle))));
        spec.set(JAVA_INT, SoulPlayers.TitleSpec.fade_in_ticks, fadeIn < 0 ? 10 : fadeIn);
        spec.set(JAVA_INT, SoulPlayers.TitleSpec.stay_ticks, stay < 0 ? 70 : stay);
        spec.set(JAVA_INT, SoulPlayers.TitleSpec.fade_out_ticks, fadeOut < 0 ? 20 : fadeOut);
        SoulPlayers.send_title(Native.plugin, s.uuid(uuid), spec);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void sendActionBar(String message) {
        if (message == null || message.isEmpty()) {
            return;
        }
        var s = Native.scratch();
        SoulPlayers.send_action_bar(
                Native.plugin, s.uuid(uuid), EntityApi.json(s, Texts.json(Texts.fromString(message))));
    }

    // ----- Adventure's boss bars (VBossBars sends them)

    @Override
    public void showBossBar(net.kyori.adventure.bossbar.BossBar bar) {
        VBossBars.show(uuid, VEntityKinds.notNull(bar, "Boss bar"));
    }

    @Override
    public void hideBossBar(net.kyori.adventure.bossbar.BossBar bar) {
        VBossBars.hide(uuid, VEntityKinds.notNull(bar, "Boss bar"));
    }

    @Override
    public Iterable<? extends net.kyori.adventure.bossbar.BossBar> activeBossBars() {
        return VBossBars.shownTo(uuid);
    }

    @Override
    public void sendActionBar(Component message) {
        var s = Native.scratch();
        SoulPlayers.send_action_bar(
                Native.plugin,
                s.uuid(uuid),
                EntityApi.json(
                        s, Texts.json(message == null ? Component.empty() : Texts.translated(message, locale()))));
    }

    @Override
    @SuppressWarnings("deprecation")
    public void sendActionBar(char alternateChar, String message) {
        sendActionBar(org.bukkit.ChatColor.translateAlternateColorCodes(alternateChar, message));
    }

    private String tabHeader = "";
    private String tabFooter = "";

    @Override
    @SuppressWarnings("deprecation")
    public void setPlayerListHeaderFooter(String header, String footer) {
        tabHeader = header == null ? "" : header;
        tabFooter = footer == null ? "" : footer;
        VPlayerClient.TAB_LISTS.remove(uuid);
        var s = Native.scratch();
        SoulPlayers.set_tab_list(
                Native.plugin,
                s.uuid(uuid),
                EntityApi.json(s, Texts.legacyJson(tabHeader)),
                EntityApi.json(s, Texts.legacyJson(tabFooter)));
    }

    @Override
    @SuppressWarnings("deprecation")
    public void setPlayerListHeader(String header) {
        setPlayerListHeaderFooter(header, tabFooter);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void setPlayerListFooter(String footer) {
        setPlayerListHeaderFooter(tabHeader, footer);
    }

    @Override
    @SuppressWarnings("deprecation")
    public String getPlayerListHeader() {
        return tabText(0, tabHeader);
    }

    /** A part of the tab list as a legacy string: the one last sent as a component, else the one set; null when empty. */
    private String tabText(int part, String set) {
        net.kyori.adventure.text.Component[] tab = VPlayerClient.TAB_LISTS.get(uuid);
        if (tab != null) {
            String text = tab[part] == null
                    ? ""
                    : net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                            .serialize(tab[part]);
            return text.isEmpty() ? null : text;
        }
        return set.isEmpty() ? null : set;
    }

    @Override
    @SuppressWarnings("deprecation")
    public String getPlayerListFooter() {
        return tabText(1, tabFooter);
    }

    // ----- Sounds

    /** The host's sound source of a category. */
    static int source(org.bukkit.SoundCategory category) {
        return switch (category == null ? org.bukkit.SoundCategory.MASTER : category) {
            case MASTER -> SoulPlayers.SOUND_SOURCE_MASTER;
            case MUSIC -> SoulPlayers.SOUND_SOURCE_MUSIC;
            case RECORDS -> SoulPlayers.SOUND_SOURCE_RECORD;
            case WEATHER -> SoulPlayers.SOUND_SOURCE_WEATHER;
            case BLOCKS -> SoulPlayers.SOUND_SOURCE_BLOCK;
            case HOSTILE -> SoulPlayers.SOUND_SOURCE_HOSTILE;
            case NEUTRAL -> SoulPlayers.SOUND_SOURCE_NEUTRAL;
            case PLAYERS -> SoulPlayers.SOUND_SOURCE_PLAYER;
            case AMBIENT -> SoulPlayers.SOUND_SOURCE_AMBIENT;
            case VOICE -> SoulPlayers.SOUND_SOURCE_VOICE;
            case UI -> SoulPlayers.SOUND_SOURCE_UI;
        };
    }

    /** Plays a sound (key such as {@code minecraft:entity.experience_orb.pickup}) to this player. */
    void sound(String key, int source, double x, double y, double z, float volume, float pitch, long seed) {
        var s = Native.scratch();
        SoulPlayers.play_sound(Native.plugin, s.uuid(uuid), soundSpec(s, key, source, x, y, z, volume, pitch, seed));
    }

    /**
     * Plays a sound that moves along with {@code entity} to this player, as Paper's packet does: a client that
     * does not know the entity plays nothing. A server without the call plays it where the entity is.
     */
    void soundOf(org.bukkit.entity.Entity entity, String key, int source, float volume, float pitch, long seed) {
        if (SoulPlayers.hostMinor() < 40) {
            Location at = entity.getLocation();
            sound(key, source, at.getX(), at.getY(), at.getZ(), volume, pitch, seed);
            return;
        }
        int id = entity.getEntityId();
        var s = Native.scratch();
        SoulPlayers.play_entity_sound(
                Native.plugin, s.uuid(uuid), id, soundSpec(s, key, source, 0, 0, 0, volume, pitch, seed));
    }

    /** Paper's refusal of an emitter that is no entity of the server. */
    static IllegalArgumentException noEmitter(net.kyori.adventure.sound.Sound.Emitter emitter) {
        return new IllegalArgumentException("Sound emitter must be an Entity or self(), but was: " + emitter);
    }

    /** The seed of a sound, a random one if it has none. */
    static long seed(net.kyori.adventure.sound.Sound sound) {
        return sound.seed()
                .orElseGet(
                        () -> java.util.concurrent.ThreadLocalRandom.current().nextLong());
    }

    /** A {@code SoundSpec} record. */
    static MemorySegment soundSpec(
            Native.Scratch s,
            String key,
            int source,
            double x,
            double y,
            double z,
            float volume,
            float pitch,
            long seed) {
        MemorySegment spec = s.alloc(SoulPlayers.SoundSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulPlayers.SoundSpec.size, (int) SoulPlayers.SoundSpec.SIZE);
        spec.asSlice(SoulPlayers.SoundSpec.sound, SoulCore.Str.SIZE).copyFrom(s.str(key));
        spec.set(JAVA_INT, SoulPlayers.SoundSpec.source, source);
        spec.set(JAVA_DOUBLE, SoulPlayers.SoundSpec.pos + SoulCore.Vec3.x, x);
        spec.set(JAVA_DOUBLE, SoulPlayers.SoundSpec.pos + SoulCore.Vec3.y, y);
        spec.set(JAVA_DOUBLE, SoulPlayers.SoundSpec.pos + SoulCore.Vec3.z, z);
        spec.set(java.lang.foreign.ValueLayout.JAVA_FLOAT, SoulPlayers.SoundSpec.volume, volume);
        spec.set(java.lang.foreign.ValueLayout.JAVA_FLOAT, SoulPlayers.SoundSpec.pitch, pitch);
        spec.set(java.lang.foreign.ValueLayout.JAVA_LONG, SoulPlayers.SoundSpec.seed, seed);
        return spec;
    }

    @Override
    public void playSound(net.kyori.adventure.sound.Sound sound) {
        Location at = getLocation();
        playSound(sound, at.getX(), at.getY(), at.getZ());
    }

    @Override
    public void playSound(net.kyori.adventure.sound.Sound sound, net.kyori.adventure.sound.Sound.Emitter emitter) {
        org.bukkit.entity.Entity entity;
        if (emitter == net.kyori.adventure.sound.Sound.Emitter.self()) entity = this;
        else if (emitter instanceof org.bukkit.entity.Entity e) entity = e;
        else throw noEmitter(emitter);
        soundOf(entity, sound.name().asString(), sound.source().ordinal(), sound.volume(), sound.pitch(), seed(sound));
    }

    @Override
    public void playSound(net.kyori.adventure.sound.Sound sound, double x, double y, double z) {
        sound(
                sound.name().asString(),
                sound.source().ordinal(),
                x,
                y,
                z,
                sound.volume(),
                sound.pitch(),
                sound.seed()
                        .orElseGet(() ->
                                java.util.concurrent.ThreadLocalRandom.current().nextLong()));
    }

    @Override
    public void stopSound(net.kyori.adventure.sound.SoundStop stop) {
        var s = Native.scratch();
        SoulPlayers.stop_sound(
                Native.plugin,
                s.uuid(uuid),
                s.str(stop.sound() == null ? "" : stop.sound().asString()),
                stop.source() == null
                        ? SoulPlayers.SOUND_SOURCE_ANY
                        : stop.source().ordinal());
    }

    static String soundKey(org.bukkit.Sound sound) {
        return sound.key().asString();
    }

    @Override
    public void playSound(
            Location location,
            org.bukkit.Sound sound,
            org.bukkit.SoundCategory category,
            float volume,
            float pitch,
            long seed) {
        if (location != null && sound != null) {
            sound(
                    soundKey(sound),
                    source(category),
                    location.getX(),
                    location.getY(),
                    location.getZ(),
                    volume,
                    pitch,
                    seed);
        }
    }

    @Override
    public void playSound(
            Location location, org.bukkit.Sound sound, org.bukkit.SoundCategory category, float volume, float pitch) {
        playSound(
                location,
                sound,
                category,
                volume,
                pitch,
                java.util.concurrent.ThreadLocalRandom.current().nextLong());
    }

    @Override
    public void playSound(
            Location location, String sound, org.bukkit.SoundCategory category, float volume, float pitch, long seed) {
        if (location != null && sound != null) {
            sound(sound, source(category), location.getX(), location.getY(), location.getZ(), volume, pitch, seed);
        }
    }

    @Override
    public void playSound(
            Location location, String sound, org.bukkit.SoundCategory category, float volume, float pitch) {
        playSound(
                location,
                sound,
                category,
                volume,
                pitch,
                java.util.concurrent.ThreadLocalRandom.current().nextLong());
    }

    @Override
    public void playSound(
            org.bukkit.entity.Entity entity,
            org.bukkit.Sound sound,
            org.bukkit.SoundCategory category,
            float volume,
            float pitch,
            long seed) {
        if (entity != null && sound != null && category != null) {
            soundOf(entity, soundKey(sound), source(category), volume, pitch, seed);
        }
    }

    @Override
    public void playSound(
            org.bukkit.entity.Entity entity,
            org.bukkit.Sound sound,
            org.bukkit.SoundCategory category,
            float volume,
            float pitch) {
        playSound(
                entity,
                sound,
                category,
                volume,
                pitch,
                java.util.concurrent.ThreadLocalRandom.current().nextLong());
    }

    @Override
    public void playSound(
            org.bukkit.entity.Entity entity,
            String sound,
            org.bukkit.SoundCategory category,
            float volume,
            float pitch,
            long seed) {
        if (entity != null && sound != null && category != null) {
            soundOf(entity, sound, source(category), volume, pitch, seed);
        }
    }

    @Override
    public void playSound(
            org.bukkit.entity.Entity entity,
            String sound,
            org.bukkit.SoundCategory category,
            float volume,
            float pitch) {
        playSound(
                entity,
                sound,
                category,
                volume,
                pitch,
                java.util.concurrent.ThreadLocalRandom.current().nextLong());
    }

    @Override
    public void stopSound(org.bukkit.SoundCategory category) {
        var s = Native.scratch();
        SoulPlayers.stop_sound(Native.plugin, s.uuid(uuid), s.str(""), source(category));
    }

    @Override
    public void stopSound(String sound, org.bukkit.SoundCategory category) {
        var s = Native.scratch();
        SoulPlayers.stop_sound(
                Native.plugin,
                s.uuid(uuid),
                s.str(sound == null ? "" : sound),
                category == null ? SoulPlayers.SOUND_SOURCE_ANY : source(category));
    }

    @Override
    public void stopAllSounds() {
        var s = Native.scratch();
        SoulPlayers.stop_sound(Native.plugin, s.uuid(uuid), s.str(""), SoulPlayers.SOUND_SOURCE_ANY);
    }

    // ----- Compass

    /** Whether the server points the compass (players 1.31). */
    private static final boolean COMPASS = SoulPlayers.hostMinor() >= 31;

    /** The last known target: a player that left still answers it, as on Paper. */
    private volatile Location compassTarget;

    /** A plugin set a target since the join began. */
    private volatile boolean compassSet;

    @Override
    public void setCompassTarget(Location target) {
        if (target == null) {
            throw new IllegalArgumentException("Location cannot be null");
        }
        if (!isOnline()) {
            return;
        }
        VWorld world = (VWorld) java.util.Objects.requireNonNull(target.getWorld(), "world");
        int x = target.getBlockX(), y = target.getBlockY(), z = target.getBlockZ();
        if (COMPASS) {
            float yaw = Float.isFinite(target.getYaw()) ? target.getYaw() : 0;
            float pitch = Float.isFinite(target.getPitch()) ? target.getPitch() : 0;
            var s = Native.scratch();
            int status = SoulPlayers.set_compass_target(
                    Native.plugin, s.uuid(uuid), s.location(Api.handle(world.id), x, y, z, yaw, pitch));
            if (status != SoulCore.STATUS_NOT_FOUND) {
                Ctx.check(status, "Compass target");
            }
        } else {
            VPlayer.olderServer("compass targets");
        }
        compassSet = true;
        // As Paper: a block of the player's world, whatever the target's is.
        compassTarget = new Location(getWorld(), x, y, z);
    }

    /** Before the join event: the server told the client its spawn. */
    void joinCompass() {
        compassSet = false;
        resetCompassTarget();
    }

    /** After the join event: Paper tells the client the spawn once more, over a target set in it. */
    void compassJoined() {
        if (COMPASS && compassSet) {
            SoulPlayers.reset_compass_target(Native.plugin, Native.scratch().uuid(uuid));
        }
    }

    /** A server that does not point the compass: the world spawn of the join or last respawn. */
    void resetCompassTarget() {
        if (COMPASS) {
            return;
        }
        try {
            compassTarget = getWorld().getSpawnLocation();
        } catch (RuntimeException e) {
            compassTarget = null;
        }
    }

    @Override
    public Location getCompassTarget() {
        if (COMPASS) {
            var s = Native.scratch();
            MemorySegment at = s.alloc(SoulCore.Location.SIZE);
            if (SoulPlayers.compass_target(Native.plugin, s.uuid(uuid), at) == SoulCore.STATUS_OK) {
                Location told = Events.location(at, 0);
                compassTarget = new Location(getWorld(), told.getX(), told.getY(), told.getZ());
            }
        }
        Location target = compassTarget;
        return target == null ? null : target.clone();
    }
}
