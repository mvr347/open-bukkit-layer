// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.probe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * What GrimAC knows of the entities near a player and of the teams (collision rules): the
 * entities it pushes the player with. Read by reflection from GrimAC's packet-built state.
 */
final class GrimProbe {
    private GrimProbe() {}

    static Object view(String name, double radius) throws ReflectiveOperationException {
        Player p = Bukkit.getPlayerExact(name);
        Plugin grim = Bukkit.getPluginManager().getPlugin("GrimAC");
        if (p == null || grim == null) {
            return null;
        }
        ClassLoader loader = grim.getClass().getClassLoader();
        Class<?> api = Class.forName("ac.grim.grimac.GrimAPI", true, loader);
        Object instance = api.getField("INSTANCE").get(null);
        Object manager = api.getMethod("getPlayerDataManager").invoke(instance);
        Object gp =
                manager.getClass().getMethod("getPlayer", java.util.UUID.class).invoke(manager, p.getUniqueId());
        if (gp == null) {
            return "no grim player";
        }
        Object entities = field(gp, "compensatedEntities");
        Map<?, ?> map = (Map<?, ?>) field(entities, "entityMap");
        Object checks = field(gp, "checkManager");
        Class<?> teamClass = Class.forName("ac.grim.grimac.utils.team.TeamHandler", true, loader);
        Object teams = checks.getClass().getMethod("get", Class.class).invoke(checks, teamClass);
        Map<String, Object> out = new TreeMap<>();
        out.put("own_team", team(teamClass.getMethod("getPlayerTeam").invoke(teams)));
        List<Map<String, Object>> near = new ArrayList<>();
        double px = p.getLocation().getX(),
                py = p.getLocation().getY(),
                pz = p.getLocation().getZ();
        for (Object e : map.values()) {
            Object pos = field(e, "trackedServerPosition")
                    .getClass()
                    .getMethod("getPos")
                    .invoke(field(e, "trackedServerPosition"));
            double x = (double) pos.getClass().getMethod("getX").invoke(pos);
            double y = (double) pos.getClass().getMethod("getY").invoke(pos);
            double z = (double) pos.getClass().getMethod("getZ").invoke(pos);
            // Not the mobs on the ground below the scenarios' platform.
            if (Math.abs(x - px) > radius || Math.abs(y - py) > radius || Math.abs(z - pz) > radius) {
                continue;
            }
            Map<String, Object> m = new TreeMap<>();
            Object type = e.getClass().getMethod("getType").invoke(e);
            m.put("type", type.getClass().getMethod("getName").invoke(type).toString());
            m.put("pushable", e.getClass().getMethod("isPushable").invoke(e));
            m.put("dx", Math.round((x - px) * 100) / 100.0);
            m.put("dz", Math.round((z - pz) * 100) / 100.0);
            Object team =
                    teamClass.getMethod("getEntityTeam", packetEntity(loader)).invoke(teams, e);
            m.put("team", team(team));
            near.add(m);
        }
        near.sort(Comparator.comparing(Object::toString));
        out.put("near", near);
        return out;
    }

    private static Class<?> packetEntity(ClassLoader loader) throws ClassNotFoundException {
        return Class.forName("ac.grim.grimac.utils.data.packetentity.PacketEntity", true, loader);
    }

    private static Object team(Object team) throws ReflectiveOperationException {
        if (team == null) {
            return null;
        }
        Object rule = team.getClass().getMethod("getCollisionRule").invoke(team);
        return String.valueOf(rule);
    }

    /** A public field by name, without resolving the types of the class's other fields. */
    private static Object field(Object o, String name) throws ReflectiveOperationException {
        for (Class<?> c = o.getClass(); c != null; c = c.getSuperclass()) {
            try {
                return java.lang.invoke.MethodHandles.publicLookup()
                        .findGetter(c, name, type(c, name))
                        .invoke(o);
            } catch (NoSuchFieldException e) {
                // the superclass
            } catch (Throwable t) {
                throw new ReflectiveOperationException(t);
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static Class<?> type(Class<?> owner, String name) throws ReflectiveOperationException {
        ClassLoader l = owner.getClassLoader();
        String t = switch (name) {
            case "compensatedEntities" -> "ac.grim.grimac.utils.latency.CompensatedEntities";
            case "checkManager" -> "ac.grim.grimac.manager.CheckManager";
            case "entityMap" -> "ac.grim.grimac.shaded.fastutil.ints.Int2ObjectOpenHashMap";
            case "trackedServerPosition" -> "ac.grim.grimac.utils.data.TrackedPosition";
            default -> throw new NoSuchFieldException(name);
        };
        return Class.forName(t, false, l);
    }
}
