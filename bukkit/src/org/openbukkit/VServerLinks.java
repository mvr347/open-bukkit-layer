// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.net.URI;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import net.kyori.adventure.text.Component;
import org.bukkit.ServerLinks;

/** Bukkit's {@link ServerLinks}: the links of the server's pause menu, in the order they were added. */
final class VServerLinks implements ServerLinks {
    private final List<ServerLink> links = new CopyOnWriteArrayList<>();

    /** One link: a known type (its name is the client's) or a name of its own. */
    private record Link(Type type, Component name, URI url) implements ServerLink {
        @Override
        public Type getType() {
            return type;
        }

        @Override
        public Component displayName() {
            return name;
        }

        @Override
        @SuppressWarnings("deprecation")
        public String getDisplayName() {
            return Texts.toLegacy(name);
        }

        @Override
        public URI getUrl() {
            return url;
        }
    }

    @Override
    public ServerLink getLink(Type type) {
        Objects.requireNonNull(type, "type");
        for (ServerLink l : links) {
            if (l.getType() == type) {
                return l;
            }
        }
        return null;
    }

    @Override
    public List<ServerLink> getLinks() {
        return List.copyOf(links);
    }

    @Override
    public ServerLink setLink(Type type, URI url) {
        ServerLink old = getLink(type);
        if (old != null) {
            links.remove(old);
        }
        return addLink(type, url);
    }

    @Override
    public ServerLink addLink(Type type, URI url) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(url, "url");
        Link l = new Link(
                type,
                Component.translatable("known_server_link." + type.name().toLowerCase(java.util.Locale.ROOT)),
                url);
        links.add(l);
        return l;
    }

    @Override
    public ServerLink addLink(Component displayName, URI url) {
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(url, "url");
        Link l = new Link(null, displayName, url);
        links.add(l);
        return l;
    }

    @Override
    @SuppressWarnings("deprecation")
    public ServerLink addLink(String displayName, URI url) {
        Objects.requireNonNull(displayName, "displayName");
        return addLink(Texts.fromString(displayName), url);
    }

    @Override
    public boolean removeLink(ServerLink link) {
        return links.remove(link);
    }

    @Override
    public ServerLinks copy() {
        VServerLinks out = new VServerLinks();
        out.links.addAll(links);
        return out;
    }
}
