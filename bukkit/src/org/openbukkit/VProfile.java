// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import java.lang.invoke.MethodHandle;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.openbukkit.jvm.Native;

/** A player's profile (UUID, name, properties). */
public abstract class VProfile implements PlayerProfile {
    private static final MethodHandle NEW = Impl.constructor(VProfile.class, UUID.class, String.class);

    private UUID id;
    private String name;
    private final Set<ProfileProperty> properties = new HashSet<>();

    protected VProfile(UUID id, String name) {
        this.id = id;
        this.name = name;
    }

    static PlayerProfile create(UUID id, String name) {
        try {
            return (VProfile) NEW.invokeExact(id, name);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    @Override
    public UUID getId() {
        return id;
    }

    @Override
    public UUID setId(UUID uuid) {
        UUID old = id;
        id = uuid;
        return old;
    }

    @Override
    public UUID getUniqueId() {
        return id;
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public String setName(String name) {
        String old = this.name;
        this.name = name;
        return old;
    }

    @Override
    public Set<ProfileProperty> getProperties() {
        return properties;
    }

    @Override
    public boolean hasProperty(String property) {
        return properties.stream().anyMatch(p -> p.getName().equals(property));
    }

    @Override
    public void setProperty(ProfileProperty property) {
        removeProperty(property.getName());
        properties.add(property);
    }

    /** Paper's: each property replaces the one of its name; the others stay. */
    @Override
    public void setProperties(java.util.Collection<ProfileProperty> properties) {
        for (ProfileProperty p : java.util.List.copyOf(properties)) {
            setProperty(p);
        }
    }

    @Override
    public boolean removeProperty(String property) {
        return properties.removeIf(p -> p.getName().equals(property));
    }

    @Override
    public void clearProperties() {
        properties.clear();
    }

    /** Properties as the session server's JSON array, the format of the server's profile calls. */
    static String propertiesJson(java.util.Collection<ProfileProperty> properties) {
        com.google.gson.JsonArray list = new com.google.gson.JsonArray();
        for (ProfileProperty p : properties) {
            com.google.gson.JsonObject o = new com.google.gson.JsonObject();
            o.addProperty("name", p.getName());
            o.addProperty("value", p.getValue());
            if (p.getSignature() != null) {
                o.addProperty("signature", p.getSignature());
            }
            list.add(o);
        }
        return list.toString();
    }

    /** The profile as the session server's JSON object; no id or name where it has none. */
    static String json(PlayerProfile profile) {
        com.google.gson.JsonObject o = new com.google.gson.JsonObject();
        if (profile.getId() != null) {
            o.addProperty("id", profile.getId().toString());
        }
        if (profile.getName() != null) {
            o.addProperty("name", profile.getName());
        }
        o.add("properties", com.google.gson.JsonParser.parseString(propertiesJson(profile.getProperties())));
        return o.toString();
    }

    /** Adds the properties of a session server JSON array (empty or malformed: none). */
    static void readProperties(PlayerProfile profile, String json) {
        if (json == null || json.isEmpty()) {
            return;
        }
        try {
            for (var e : com.google.gson.JsonParser.parseString(json).getAsJsonArray()) {
                com.google.gson.JsonObject o = e.getAsJsonObject();
                var signature = o.get("signature");
                profile.setProperty(new ProfileProperty(
                        o.get("name").getAsString(),
                        o.get("value").getAsString(),
                        signature == null || signature.isJsonNull() ? null : signature.getAsString()));
            }
        } catch (RuntimeException e) {
            Native.log(org.openbukkit.abi.SoulCore.LOG_LEVEL_WARN, "Unreadable profile properties: " + e);
        }
    }

    @Override
    public boolean isComplete() {
        return id != null && name != null;
    }

    @Override
    public boolean completeFromCache() {
        return completeFromCache(false, Layer.server.getOnlineMode());
    }

    @Override
    public boolean completeFromCache(boolean onlineMode) {
        return completeFromCache(false, onlineMode);
    }

    /**
     * Fills in the missing UUID or name from the players the server knows (online, or seen while
     * it runs); offline mode derives a missing UUID from the name like the login does.
     */
    @Override
    public boolean completeFromCache(boolean lookupUUID, boolean onlineMode) {
        if (id == null && name != null) {
            org.bukkit.OfflinePlayer known = Layer.server.getOfflinePlayerIfCached(name);
            if (known != null) {
                id = known.getUniqueId();
                name = known.getName() != null ? known.getName() : name;
            } else if (!onlineMode) {
                id = UUID.nameUUIDFromBytes(
                        ("OfflinePlayer:" + name).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        }
        if (name == null && id != null) {
            String known = Layer.server.getOfflinePlayer(id).getName();
            if (known != null) {
                name = known;
            }
        }
        return isComplete();
    }

    @Override
    public boolean complete(boolean textures) {
        return complete(textures, Layer.server.getOnlineMode());
    }

    /** Like {@link #completeFromCache(boolean, boolean)}: the layer asks no profile service. */
    @Override
    public boolean complete(boolean textures, boolean onlineMode) {
        return completeFromCache(true, onlineMode);
    }

    @Override
    public java.util.concurrent.CompletableFuture<PlayerProfile> update() {
        PlayerProfile copy = clone();
        copy.complete(true);
        var online = copy.getId() == null ? null : Layer.server.getPlayer(copy.getId());
        if (online != null) {
            copy.setProperties(online.getPlayerProfile().getProperties());
        }
        return java.util.concurrent.CompletableFuture.completedFuture(copy);
    }

    @Override
    public PlayerProfile clone() {
        PlayerProfile copy = create(id, name);
        copy.setProperties(properties);
        return copy;
    }

    @Override
    public java.util.Map<String, Object> serialize() {
        return java.util.Map.of("uniqueId", String.valueOf(id), "name", String.valueOf(name));
    }

    // ----- Textures: the profile's "textures" property (Base64 JSON of skin and cape URLs)

    @Override
    public org.bukkit.profile.PlayerTextures getTextures() {
        return new Textures();
    }

    @Override
    public void setTextures(org.bukkit.profile.PlayerTextures textures) {
        Textures t = new Textures();
        if (textures == null || textures.isEmpty()) {
            t.clear();
            return;
        }
        t.write(textures.getSkin(), textures.getSkinModel(), textures.getCape());
    }

    /** A view of the "textures" property; changes write the property (unsigned). */
    private final class Textures implements org.bukkit.profile.PlayerTextures {
        private com.google.gson.JsonObject json() {
            for (ProfileProperty p : properties) {
                if (p.getName().equals("textures")) {
                    try {
                        String text = new String(
                                java.util.Base64.getDecoder().decode(p.getValue()),
                                java.nio.charset.StandardCharsets.UTF_8);
                        return com.google.gson.JsonParser.parseString(text).getAsJsonObject();
                    } catch (RuntimeException e) {
                        return new com.google.gson.JsonObject();
                    }
                }
            }
            return new com.google.gson.JsonObject();
        }

        private com.google.gson.JsonObject texture(String kind) {
            com.google.gson.JsonObject j = json();
            return j.has("textures") && j.getAsJsonObject("textures").has(kind)
                    ? j.getAsJsonObject("textures").getAsJsonObject(kind)
                    : null;
        }

        private static java.net.URL url(com.google.gson.JsonObject texture) {
            if (texture == null || !texture.has("url")) {
                return null;
            }
            try {
                return java.net.URI.create(texture.get("url").getAsString()).toURL();
            } catch (IllegalArgumentException | java.net.MalformedURLException e) {
                return null;
            }
        }

        void write(java.net.URL skin, SkinModel model, java.net.URL cape) {
            com.google.gson.JsonObject textures = new com.google.gson.JsonObject();
            if (skin != null) {
                com.google.gson.JsonObject o = new com.google.gson.JsonObject();
                o.addProperty("url", skin.toString());
                if (model == SkinModel.SLIM) {
                    com.google.gson.JsonObject meta = new com.google.gson.JsonObject();
                    meta.addProperty("model", "slim");
                    o.add("metadata", meta);
                }
                textures.add("SKIN", o);
            }
            if (cape != null) {
                com.google.gson.JsonObject o = new com.google.gson.JsonObject();
                o.addProperty("url", cape.toString());
                textures.add("CAPE", o);
            }
            removeProperty("textures");
            if (textures.size() == 0) {
                return;
            }
            com.google.gson.JsonObject j = new com.google.gson.JsonObject();
            j.addProperty("timestamp", System.currentTimeMillis());
            if (id != null) {
                j.addProperty("profileId", id.toString().replace("-", ""));
            }
            if (name != null) {
                j.addProperty("profileName", name);
            }
            j.addProperty("signatureRequired", false);
            j.add("textures", textures);
            properties.add(new ProfileProperty(
                    "textures",
                    java.util.Base64.getEncoder()
                            .encodeToString(j.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        }

        @Override
        public boolean isEmpty() {
            return getSkin() == null && getCape() == null;
        }

        @Override
        public void clear() {
            removeProperty("textures");
        }

        @Override
        public java.net.URL getSkin() {
            return url(texture("SKIN"));
        }

        @Override
        public void setSkin(java.net.URL skin) {
            write(skin, getSkinModel(), getCape());
        }

        @Override
        public void setSkin(java.net.URL skin, SkinModel model) {
            write(skin, model == null ? SkinModel.CLASSIC : model, getCape());
        }

        @Override
        public SkinModel getSkinModel() {
            com.google.gson.JsonObject skin = texture("SKIN");
            return skin != null
                            && skin.has("metadata")
                            && skin.getAsJsonObject("metadata").has("model")
                            && skin.getAsJsonObject("metadata")
                                    .get("model")
                                    .getAsString()
                                    .equals("slim")
                    ? SkinModel.SLIM
                    : SkinModel.CLASSIC;
        }

        @Override
        public java.net.URL getCape() {
            return url(texture("CAPE"));
        }

        @Override
        public void setCape(java.net.URL cape) {
            write(getSkin(), getSkinModel(), cape);
        }

        @Override
        public long getTimestamp() {
            com.google.gson.JsonObject j = json();
            return j.has("timestamp") ? j.get("timestamp").getAsLong() : 0;
        }

        @Override
        public boolean isSigned() {
            return properties.stream().anyMatch(p -> p.getName().equals("textures") && p.isSigned());
        }
    }
}
