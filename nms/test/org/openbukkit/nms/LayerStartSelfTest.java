// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import com.mojang.brigadier.CommandDispatcher;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;

/** The layer's classes before and once NMS mode runs, as plugins meet them while the server starts (#2356). */
final class LayerStartSelfTest {
    private LayerStartSelfTest() {}

    /** The commands plugins added to Mojang's tree. */
    private static final List<Object> COMMANDS = new CopyOnWriteArrayList<>();

    /** The part of the test's host that takes them. */
    interface CommandHost extends NmsHost {
        @Override
        default void registerCommand(Object node) {
            COMMANDS.add(node);
        }
    }

    static void run() throws Exception {
        upstreamCommands();
        Class<?> mode = Class.forName("org.openbukkit.NmsMode");
        var attached = mode.getDeclaredField("attached");
        var running = mode.getDeclaredField("running");
        attached.setAccessible(true);
        running.setAccessible(true);
        attached.set(null, true);
        try {
            Object values = Class.forName("org.openbukkit.VPersistentData")
                    .getConstructor()
                    .newInstance();
            SelfTest.check(
                    values != null,
                    "persistent data (an item's meta) in onLoad, before NMS mode runs (EasyArmorStands)");
            running.set(null, true);
            Class<?> type = Class.forName("io.papermc.paper.command.brigadier.PaperCommands");
            Object commands = type.getField("INSTANCE").get(null);
            type.getMethod("setValid").invoke(commands);
            var context = type.getDeclaredField("buildContext");
            context.setAccessible(true);
            SelfTest.check(
                    context.get(commands) instanceof net.minecraft.commands.CommandBuildContext,
                    "PaperCommands.buildContext in the COMMANDS event (MonkeyLib538)");
        } finally {
            running.set(null, false);
            attached.set(null, false);
        }
    }

    /** A command in {@code Commands.upstreamDispatcher}, as CustomCrafting registers its own. */
    @SuppressWarnings("unchecked")
    private static void upstreamCommands() throws Exception {
        var dispatcher = (CommandDispatcher<CommandSourceStack>)
                Commands.class.getField("upstreamDispatcher").get(Nms.server().getCommands());
        boolean none = COMMANDS.isEmpty();
        var node = dispatcher.register(Commands.literal("customcrafting").executes(c -> 7));
        SelfTest.check(
                none
                        && COMMANDS.equals(List.of(node))
                        && dispatcher.getRoot().getChild("give") != null
                        && dispatcher.execute("customcrafting", Nms.server().createCommandSourceStack()) == 7,
                "Commands.upstreamDispatcher has Vanilla's commands and hands a plugin's on (CustomCrafting)");
    }
}
