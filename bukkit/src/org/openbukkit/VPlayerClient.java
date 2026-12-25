// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import net.kyori.adventure.title.TitlePart;
import net.md_5.bungee.api.chat.BaseComponent;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.openbukkit.abi.SoulPlayers;
import org.openbukkit.jvm.Native;

/**
 * What a player's client shows without the server's world changing: titles, the tab list's
 * header and footer, fake blocks and block damage, experience and health bars, screens, looking
 * at, chat completions, server links. Each goes to this player only: through {@code
 * soulshale.client} where the server has it, else as Vanilla's clientbound packet.
 */
public interface VPlayerClient extends Player, VPlayerProgress {
    /** The tab list header and footer of each player as Adventure last set them. */
    Map<UUID, Component[]> TAB_LISTS = new ConcurrentHashMap<>();

    private void packet(String name, ClientPackets.Buf fields) {
        ClientPackets.send(getUniqueId(), ClientPackets.of(name, fields));
    }

    private static ClientPackets.Buf buf() {
        return new ClientPackets.Buf();
    }

    private static long position(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    // ----- Titles

    private void titleTimes(int fadeIn, int stay, int fadeOut) {
        packet("minecraft:set_titles_animation", buf().i32(fadeIn).i32(stay).i32(fadeOut));
    }

    private void titleText(Component title) {
        packet("minecraft:set_title_text", buf().component(Texts.translated(title, locale())));
    }

    private void subtitleText(Component subtitle) {
        packet("minecraft:set_subtitle_text", buf().component(Texts.translated(subtitle, locale())));
    }

    @Override
    default void showTitle(Title title) {
        Title.Times times = title.times();
        if (times != null) {
            titleTimes(
                    (int) (times.fadeIn().toMillis() / 50), (int) (times.stay().toMillis() / 50), (int)
                            (times.fadeOut().toMillis() / 50));
        }
        subtitleText(title.subtitle());
        titleText(title.title());
    }

    @Override
    default <T> void sendTitlePart(TitlePart<T> part, T value) {
        if (part == TitlePart.TITLE) {
            titleText((Component) value);
        } else if (part == TitlePart.SUBTITLE) {
            subtitleText((Component) value);
        } else if (part == TitlePart.TIMES) {
            Title.Times t = (Title.Times) value;
            titleTimes((int) (t.fadeIn().toMillis() / 50), (int) (t.stay().toMillis() / 50), (int)
                    (t.fadeOut().toMillis() / 50));
        } else {
            throw new IllegalArgumentException("Unknown title part " + part);
        }
    }

    @Override
    default void clearTitle() {
        if (ClientApi.on()) {
            ClientApi.clearTitle(getUniqueId(), false);
            return;
        }
        packet("minecraft:clear_titles", buf().bool(false));
    }

    @Override
    default void hideTitle() {
        clearTitle();
    }

    @Override
    default void resetTitle() {
        if (ClientApi.on()) {
            ClientApi.clearTitle(getUniqueId(), true);
            return;
        }
        packet("minecraft:clear_titles", buf().bool(true));
    }

    @Override
    default void setTitleTimes(int fadeIn, int stay, int fadeOut) {
        titleTimes(fadeIn, stay, fadeOut);
    }

    @Override
    @SuppressWarnings("deprecation")
    default void sendTitle(com.destroystokyo.paper.Title title) {
        titleTimes(title.getFadeIn(), title.getStay(), title.getFadeOut());
        if (title.getSubtitle() != null) {
            subtitleText(Texts.bungee(title.getSubtitle()));
        }
        titleText(Texts.bungee(title.getTitle()));
    }

    @Override
    @SuppressWarnings("deprecation")
    default void updateTitle(com.destroystokyo.paper.Title title) {
        titleTimes(title.getFadeIn(), title.getStay(), title.getFadeOut());
        if (title.getSubtitle() != null) {
            subtitleText(Texts.bungee(title.getSubtitle()));
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    default void setSubtitle(BaseComponent[] subtitle) {
        subtitleText(Texts.bungee(subtitle));
    }

    @Override
    @SuppressWarnings("deprecation")
    default void setSubtitle(BaseComponent subtitle) {
        subtitleText(Texts.bungee(subtitle));
    }

    @Override
    @SuppressWarnings("deprecation")
    default void showTitle(BaseComponent[] title) {
        titleText(Texts.bungee(title));
    }

    @Override
    @SuppressWarnings("deprecation")
    default void showTitle(BaseComponent title) {
        titleText(Texts.bungee(title));
    }

    @Override
    @SuppressWarnings("deprecation")
    default void showTitle(BaseComponent[] title, BaseComponent[] subtitle, int fadeIn, int stay, int fadeOut) {
        titleTimes(fadeIn, stay, fadeOut);
        subtitleText(Texts.bungee(subtitle));
        titleText(Texts.bungee(title));
    }

    @Override
    @SuppressWarnings("deprecation")
    default void showTitle(BaseComponent title, BaseComponent subtitle, int fadeIn, int stay, int fadeOut) {
        titleTimes(fadeIn, stay, fadeOut);
        subtitleText(Texts.bungee(subtitle));
        titleText(Texts.bungee(title));
    }

    @Override
    @SuppressWarnings("deprecation")
    default void sendActionBar(BaseComponent... message) {
        sendActionBar(Texts.bungee(message));
    }

    // ----- Tab list

    @Override
    default void sendPlayerListHeaderAndFooter(Component header, Component footer) {
        TAB_LISTS.put(getUniqueId(), new Component[] {header, footer});
        packet("minecraft:tab_list", buf().component(header).component(footer));
    }

    @Override
    default void sendPlayerListHeader(Component header) {
        sendPlayerListHeaderAndFooter(header, playerListFooter() == null ? Component.empty() : playerListFooter());
    }

    @Override
    default void sendPlayerListFooter(Component footer) {
        sendPlayerListHeaderAndFooter(playerListHeader() == null ? Component.empty() : playerListHeader(), footer);
    }

    @Override
    @SuppressWarnings("deprecation")
    default Component playerListHeader() {
        Component[] tab = TAB_LISTS.get(getUniqueId());
        return tab != null ? tab[0] : getPlayerListHeader() == null ? null : Texts.legacy(getPlayerListHeader());
    }

    @Override
    @SuppressWarnings("deprecation")
    default Component playerListFooter() {
        Component[] tab = TAB_LISTS.get(getUniqueId());
        return tab != null ? tab[1] : getPlayerListFooter() == null ? null : Texts.legacy(getPlayerListFooter());
    }

    @Override
    @SuppressWarnings("deprecation")
    default void setPlayerListHeaderFooter(BaseComponent[] header, BaseComponent[] footer) {
        sendPlayerListHeaderAndFooter(Texts.bungee(header), Texts.bungee(footer));
    }

    @Override
    @SuppressWarnings("deprecation")
    default void setPlayerListHeaderFooter(BaseComponent header, BaseComponent footer) {
        sendPlayerListHeaderAndFooter(Texts.bungee(header), Texts.bungee(footer));
    }

    // ----- Block damage

    /** Block breaking progress (0 to 1; 0 removes it) as seen from a source entity id. */
    @Override
    default void sendBlockDamage(Location at, float progress, int sourceId) {
        if (progress < 0 || progress > 1) {
            throw new IllegalArgumentException("progress must be between 0 and 1, was " + progress);
        }
        int stage = progress == 0 ? -1 : Math.min(9, (int) (progress * 9));
        if (ClientApi.on() && at.getWorld() instanceof VWorld) {
            ClientApi.blockDamage(getUniqueId(), at, sourceId, stage);
            return;
        }
        packet(
                "minecraft:block_destruction",
                buf().varInt(sourceId)
                        .i64(position(at.getBlockX(), at.getBlockY(), at.getBlockZ()))
                        .u8(stage & 0xFF));
    }

    @Override
    default void sendBlockDamage(Location at, float progress, Entity source) {
        sendBlockDamage(at, progress, source.getEntityId());
    }

    // ----- Bars and screens

    @Override
    default void sendExperienceChange(float progress, int level) {
        if (progress < 0 || progress > 1 || level < 0) {
            throw new IllegalArgumentException("progress must be between 0 and 1 and level non-negative");
        }
        if (ClientApi.on()) {
            ClientApi.showExperience(getUniqueId(), progress, level, getTotalExperience());
            return;
        }
        packet("minecraft:set_experience", buf().f32(progress).varInt(level).varInt(getTotalExperience()));
    }

    @Override
    default void sendExperienceChange(float progress) {
        sendExperienceChange(progress, getLevel());
    }

    @Override
    default void sendHealthUpdate(double health, int food, float saturation) {
        if (ClientApi.on()) {
            ClientApi.showHealth(getUniqueId(), (float) health, food, saturation);
            return;
        }
        packet("minecraft:set_health", buf().f32((float) health).varInt(food).f32(saturation));
    }

    @Override
    default void sendHealthUpdate() {
        sendHealthUpdate(getHealth(), getFoodLevel(), getSaturation());
    }

    /** A screen of {@code soulshale.client}, else Vanilla's game event of it. */
    private void screen(int screen, int event, float value) {
        if (ClientApi.on()) {
            ClientApi.showScreen(getUniqueId(), screen);
            return;
        }
        packet("minecraft:game_event", buf().u8(event).f32(value));
    }

    @Override
    default void showWinScreen() {
        screen(org.openbukkit.abi.SoulClient.SCREEN_CREDITS, 4, 1);
    }

    @Override
    default void showDemoScreen() {
        screen(org.openbukkit.abi.SoulClient.SCREEN_DEMO, 5, 0);
    }

    @Override
    default void showElderGuardian(boolean silent) {
        screen(
                silent
                        ? org.openbukkit.abi.SoulClient.SCREEN_ELDER_GUARDIAN_SILENT
                        : org.openbukkit.abi.SoulClient.SCREEN_ELDER_GUARDIAN,
                10,
                silent ? 0 : 1);
    }

    @Override
    default void sendHurtAnimation(float yaw) {
        ClientApi.animate(getEntityId(), ClientApi.Animation.hurt(yaw + 90), java.util.List.of(getUniqueId()));
    }

    @Override
    default void sendEntityEffect(org.bukkit.EntityEffect effect, Entity target) {
        if (!effect.isApplicableTo(target)) {
            throw new IllegalArgumentException(effect + " does not apply to " + target.getType());
        }
        ClientApi.animate(
                target.getEntityId(), ClientApi.Animation.event(effect.getData()), java.util.List.of(getUniqueId()));
    }

    /** The permission level the client knows (0 to 4): what its command screen offers. */
    @Override
    default void sendOpLevel(byte level) {
        if (level < 0 || level > 4) {
            throw new IllegalArgumentException("level must be between 0 and 4, was " + level);
        }
        if (ClientApi.on()) {
            ClientApi.showOpLevel(getUniqueId(), level);
            return;
        }
        packet("minecraft:entity_event", buf().i32(getEntityId()).u8(24 + level));
    }

    @Override
    default void lookAt(
            Entity entity, io.papermc.paper.entity.LookAnchor anchor, io.papermc.paper.entity.LookAnchor entityAnchor) {
        Location at = entityAnchor == io.papermc.paper.entity.LookAnchor.EYES
                        && entity instanceof org.bukkit.entity.LivingEntity l
                ? l.getEyeLocation()
                : entity.getLocation();
        if (ClientApi.on()) {
            ClientApi.lookAt(
                    getUniqueId(),
                    anchor.ordinal(),
                    at.getX(),
                    at.getY(),
                    at.getZ(),
                    entity.getEntityId(),
                    entityAnchor.ordinal());
        } else {
            packet(
                    "minecraft:player_look_at",
                    buf().varInt(anchor.ordinal())
                            .f64(at.getX())
                            .f64(at.getY())
                            .f64(at.getZ())
                            .bool(true)
                            .varInt(entity.getEntityId())
                            .varInt(entityAnchor.ordinal()));
        }
        if (this instanceof VPlayer p) {
            VEntityMore.turn(p, at.getX(), at.getY(), at.getZ(), anchor);
        }
    }

    // ----- Chat completions and links

    private void completions(int action, Collection<String> entries) {
        if (ClientApi.on()) {
            ClientApi.chatCompletions(getUniqueId(), action, entries);
            return;
        }
        packet("minecraft:custom_chat_completions", buf().varInt(action).strings(entries));
    }

    @Override
    default void addCustomChatCompletions(Collection<String> completions) {
        completions(0, completions);
    }

    @Override
    default void removeCustomChatCompletions(Collection<String> completions) {
        completions(1, completions);
    }

    @Override
    default void setCustomChatCompletions(Collection<String> completions) {
        completions(2, completions);
    }

    @Override
    @SuppressWarnings("deprecation")
    default void addAdditionalChatCompletions(Collection<String> completions) {
        completions(0, completions);
    }

    @Override
    @SuppressWarnings("deprecation")
    default void removeAdditionalChatCompletions(Collection<String> completions) {
        completions(1, completions);
    }

    @Override
    default void sendLinks(org.bukkit.ServerLinks links) {
        if (ClientApi.on()) {
            java.util.List<ClientApi.Link> all = new java.util.ArrayList<>();
            for (org.bukkit.ServerLinks.ServerLink link : links.getLinks()) {
                all.add(new ClientApi.Link(
                        link.getType() != null
                                ? link.getType().ordinal()
                                : org.openbukkit.abi.SoulClient.SERVER_LINK_CUSTOM,
                        link.displayName(),
                        link.getUrl().toString()));
            }
            ClientApi.serverLinks(getUniqueId(), all);
            return;
        }
        ClientPackets.Buf b = buf().varInt(links.getLinks().size());
        for (org.bukkit.ServerLinks.ServerLink link : links.getLinks()) {
            if (link.getType() != null) {
                b.bool(true).varInt(link.getType().ordinal());
            } else {
                b.bool(false).component(link.displayName());
            }
            b.string(link.getUrl().toString());
        }
        packet("minecraft:server_links", b);
    }

    // ----- Sounds, connection and experience

    /** A note block's sound: the instrument's sound at the note's pitch. */
    @Override
    default void playNote(Location at, org.bukkit.Instrument instrument, org.bukkit.Note note) {
        org.bukkit.Sound sound = instrument.getSound();
        if (sound != null) {
            playSound(at, sound, org.bukkit.SoundCategory.RECORDS, 3, (float) Math.pow(2, (note.getId() - 12) / 12.0));
        }
    }

    @Override
    default void transfer(String host, int port) {
        var s = Native.scratch();
        SoulPlayers.transfer(Native.plugin, s.uuid(getUniqueId()), s.str(host), port);
    }

    @Override
    default void kick(Component reason, org.bukkit.event.player.PlayerKickEvent.Cause cause) {
        kick(reason);
    }

    /** Points a level takes to fill, as Vanilla counts them. */
    static int pointsForLevel(int level) {
        return level >= 30 ? 112 + (level - 30) * 9 : level >= 15 ? 37 + (level - 15) * 5 : 7 + level * 2;
    }

    /** Points of all levels below {@code level}. */
    static int pointsBelow(int level) {
        long l = level;
        if (level <= 16) {
            return (int) (l * l + 6 * l);
        }
        if (level <= 31) {
            return (int) (2.5 * l * l - 40.5 * l + 360);
        }
        return (int) (4.5 * l * l - 162.5 * l + 2220);
    }

    @Override
    default int getExperiencePointsNeededForNextLevel() {
        return pointsForLevel(getLevel());
    }

    @Override
    default int calculateTotalExperiencePoints() {
        return ((VPlayer) this).live(() -> {
            int level = getLevel();
            return pointsBelow(level) + Math.round(getExp() * pointsForLevel(level));
        });
    }

    /** Sets level and progress from a number of points (the total experience stays). */
    @Override
    default void setExperienceLevelAndProgress(int points) {
        if (points < 0) {
            throw new IllegalArgumentException("points must be non-negative, was " + points);
        }
        ((VPlayer) this).change(() -> {
            int level = 0;
            while (pointsBelow(level + 1) <= points && pointsBelow(level + 1) < Integer.MAX_VALUE) {
                level++;
            }
            setLevel(level);
            setExp((float) (points - pointsBelow(level)) / pointsForLevel(level));
        });
    }

    @Override
    default void setTotalExperience(int total) {
        if (total < 0) {
            throw new IllegalArgumentException("total must be non-negative, was " + total);
        }
        ((VPlayer) this).set(org.openbukkit.abi.SoulEntities.PROP_PLAYER_XP_TOTAL, total);
    }
}
