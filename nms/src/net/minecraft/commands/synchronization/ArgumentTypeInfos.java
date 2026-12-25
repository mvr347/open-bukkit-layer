// SPDX-License-Identifier: Apache-2.0
package net.minecraft.commands.synchronization;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import io.papermc.paper.command.brigadier.argument.ArgumentTypes;
import io.papermc.paper.command.brigadier.argument.CustomArgumentType;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.minecraft.commands.arguments.EntityArgument;
import org.openbukkit.nms.Nms;

/**
 * Stand-in for Minecraft's table of command argument types by class, gone since 26.4 (argument
 * types are registry entries of their own there, no Brigadier types). Command libraries built
 * for older versions read it to map their parsers to Minecraft's argument types (cloud looks up
 * the class whose value is the registry entry and calls its constructor): the entity selector
 * maps to {@link Selector}, which is a Brigadier type; every other type is not in it, so the
 * libraries fall back to plain arguments instead of failing to start.
 */
public final class ArgumentTypeInfos {
    private ArgumentTypeInfos() {}

    /** Argument type class to its registry entry; the first field (cloud reads it by position). */
    @SuppressWarnings("unused") // read by reflection
    private static final Map<Class<?>, Object> BY_CLASS = Map.of(Selector.class, EntityArgument.TYPE);

    /**
     * {@code minecraft:entity} as Minecraft's {@code EntityArgument(single, playersOnly)} was
     * built: Paper's selector argument of that kind, sent to clients as the native selector. It
     * parses to what cloud reads as Minecraft's {@code EntitySelector} ({@link Nms#selection}).
     */
    public static final class Selector implements CustomArgumentType<Object, Object> {
        private final ArgumentType<Object> type;

        @SuppressWarnings("unchecked")
        Selector(boolean single, boolean playersOnly) {
            ArgumentType<?> t = playersOnly
                    ? (single ? ArgumentTypes.player() : ArgumentTypes.players())
                    : (single ? ArgumentTypes.entity() : ArgumentTypes.entities());
            type = (ArgumentType<Object>) t;
        }

        @Override
        public Object parse(StringReader reader) throws CommandSyntaxException {
            return Nms.selection(type.parse(reader));
        }

        @Override
        public <S> Object parse(StringReader reader, S source) throws CommandSyntaxException {
            return Nms.selection(type.parse(reader, source));
        }

        @Override
        public ArgumentType<Object> getNativeType() {
            return type;
        }

        @Override
        public <S> CompletableFuture<Suggestions> listSuggestions(
                CommandContext<S> context, SuggestionsBuilder builder) {
            return type.listSuggestions(context, builder);
        }

        @Override
        public Collection<String> getExamples() {
            return type.getExamples();
        }
    }
}
