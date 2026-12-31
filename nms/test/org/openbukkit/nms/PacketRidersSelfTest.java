// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Display.TextDisplay;
import net.minecraft.world.entity.EntityTypes;

/** A chat bubble that is only sent as packets rides a player (#2882): the server shows it, every end ends it. */
final class PacketRidersSelfTest {
    private PacketRidersSelfTest() {}

    /** What the server shows on whom, as {@code set_shown_passengers} replaces it. */
    private static final Map<UUID, int[]> SHOWN = new HashMap<>();

    private static boolean refuses;
    private static long epoch = 1;

    private static EntityHost server() {
        return (EntityHost) Proxy.newProxyInstance(
                EntityHost.class.getClassLoader(), new Class<?>[] {EntityHost.class}, (p, method, args) -> {
                    epoch++;
                    return switch (method.getName()) {
                        case "owned" -> true;
                        case "epoch" -> epoch;
                        case "passengers" -> List.of();
                        case "showPassengers" -> {
                            if (!refuses) SHOWN.put((UUID) args[0], (int[]) args[1]);
                            yield !refuses;
                        }
                        case "shownPassengers" -> SHOWN.getOrDefault(args[0], new int[0]).length;
                        default -> null;
                    };
                });
    }

    private static boolean shows(net.minecraft.world.entity.Entity vehicle, TextDisplay... riders) {
        int[] ids = Arrays.stream(riders).mapToInt(TextDisplay::getId).toArray();
        return Arrays.equals(SHOWN.getOrDefault(vehicle.getUUID(), new int[0]), ids)
                && vehicle.getPassengers().equals(List.of(riders))
                && Arrays.stream(riders).allMatch(r -> r.getVehicle() == vehicle);
    }

    static void run(FakeHost host, ServerLevel level, ServerPlayer player) {
        host.entityData = server();
        try {
            var bubble = new TextDisplay(EntityTypes.TEXT_DISPLAY, level);
            var other = new TextDisplay(EntityTypes.TEXT_DISPLAY, level);
            SelfTest.check(
                    bubble.startRiding(player, true, true) && shows(player, bubble),
                    "a packet-only display rides a player and the server shows it");
            SelfTest.check(
                    !bubble.startRiding(player, true, true)
                            && other.startRiding(player, true, true)
                            && shows(player, bubble, other),
                    "a second one rides beside it, none twice");
            bubble.stopRiding();
            SelfTest.check(shows(player, other) && bubble.getVehicle() == null, "one gets off, the other stays");
            player.ejectPassengers();
            SelfTest.check(shows(player) && other.getVehicle() == null, "the player ejects it");
            bubble.startRiding(player, true, true);
            bubble.discard();
            SelfTest.check(shows(player), "a removed one no longer rides");

            other.startRiding(player, true, true);
            boolean rode = shows(player, other);
            SHOWN.clear();
            SelfTest.check(
                    rode && other.getVehicle() == null && shows(player),
                    "the server ends it with a respawn or another world");
            refuses = true;
            boolean seated = other.startRiding(player, true, true);
            refuses = false;
            SelfTest.check(!seated && other.getVehicle() == null && shows(player), "none rides what is not there");

            UUID id = UUID.randomUUID();
            var pig = Nms.entity(new NmsHost.Entity(id, "minecraft:pig", 77, "minecraft:overworld", 1, 70, 1, 0, 0));
            other.startRiding(pig, true, true);
            rode = shows(pig, other);
            Nms.removed(id);
            SelfTest.check(rode && other.getVehicle() == null, "a removed vehicle leaves it behind");
            other.startRiding(player, true, true);
            rode = shows(player, other);
            Nms.quit(player.getUUID(), null);
            SelfTest.check(rode && other.getVehicle() == null, "it does not ride a player who left");
        } finally {
            host.entityData = null;
        }
    }
}
