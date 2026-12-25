// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.context.ContextChain;
import com.mojang.brigadier.exceptions.BuiltInExceptionProvider;
import com.mojang.brigadier.exceptions.BuiltInExceptions;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.Dynamic2CommandExceptionType;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.OpenBukkitMessages;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.event.command.UnknownCommandEvent;

/**
 * Brigadier's errors as the server shows them: its built-in exceptions carry the server's
 * translatable texts (Mojang's keys, installed once for every plugin's Brigadier), and a command
 * line that does not parse gets the red error with the line's context below it, after
 * {@link UnknownCommandEvent}, while an error of the running command is the red error alone.
 */
final class CommandErrors {
    private CommandErrors() {}

    /** Puts the server's texts in place of Brigadier's English ones, unless something else did. */
    static void install() {
        if (CommandSyntaxException.BUILT_IN_EXCEPTIONS instanceof BuiltInExceptions) {
            CommandSyntaxException.BUILT_IN_EXCEPTIONS = new Texts();
        }
    }

    /**
     * Runs a parsed line: a line that does not parse fails with its context, as on the server
     * ({@code Commands.performCommand}).
     */
    static void execute(
            com.mojang.brigadier.CommandDispatcher<CommandSourceStack> dispatcher,
            ParseResults<CommandSourceStack> parse,
            String line) {
        CommandSourceStack source = parse.getContext().getSource();
        try {
            unparsed(parse);
            if (ContextChain.tryFlatten(parse.getContext().build(line)).isEmpty()) {
                throw CommandSyntaxException.BUILT_IN_EXCEPTIONS
                        .dispatcherUnknownCommand()
                        .createWithContext(parse.getReader());
            }
        } catch (CommandSyntaxException e) {
            var event = new UnknownCommandEvent(source, line, failure(e, line));
            Layer.server.pluginManager.fire(event);
            if (event.message() != null) {
                source.getSender().sendMessage(event.message());
            }
            return;
        }
        try {
            dispatcher.execute(parse);
        } catch (CommandSyntaxException e) {
            source.getSender()
                    .sendMessage(Component.text()
                            .color(NamedTextColor.RED)
                            .append(OpenBukkitMessages.of(e))
                            .build());
        }
    }

    /** Throws the error of a line the dispatcher did not read to its end. */
    private static void unparsed(ParseResults<CommandSourceStack> parse) throws CommandSyntaxException {
        if (!parse.getReader().canRead()) {
            return;
        }
        if (parse.getExceptions().size() == 1) {
            throw parse.getExceptions().values().iterator().next();
        }
        var builtIn = CommandSyntaxException.BUILT_IN_EXCEPTIONS;
        throw (parse.getContext().getRange().isEmpty()
                        ? builtIn.dispatcherUnknownCommand()
                        : builtIn.dispatcherUnknownArgument())
                .createWithContext(parse.getReader());
    }

    /** The red error and, below it, the ten characters before the error, the rest underlined and "<--[HERE]". */
    private static Component failure(CommandSyntaxException e, String line) {
        var out = Component.text().color(NamedTextColor.RED).append(OpenBukkitMessages.of(e));
        String input = e.getInput();
        if (input != null && e.getCursor() >= 0) {
            int cursor = Math.min(input.length(), e.getCursor());
            var context = Component.text().color(NamedTextColor.GRAY).clickEvent(ClickEvent.suggestCommand("/" + line));
            if (cursor > 10) {
                context.append(Component.text("..."));
            }
            context.append(Component.text(input.substring(Math.max(0, cursor - 10), cursor)));
            if (cursor < input.length()) {
                context.append(Component.text(input.substring(cursor), NamedTextColor.RED, TextDecoration.UNDERLINED));
            }
            context.append(Component.translatable("command.context.here", NamedTextColor.RED, TextDecoration.ITALIC));
            out.append(Component.newline()).append(context.build());
        }
        return out.build();
    }

    private static OpenBukkitMessages.ComponentMessage text(String key, Object... args) {
        Component[] parts = new Component[args.length];
        for (int i = 0; i < args.length; i++) {
            parts[i] = args[i] instanceof Component c ? c : Component.text(String.valueOf(args[i]));
        }
        return new OpenBukkitMessages.ComponentMessage(Component.translatable(key, parts));
    }

    private static SimpleCommandExceptionType simple(String key) {
        return new SimpleCommandExceptionType(text(key));
    }

    private static DynamicCommandExceptionType dynamic(String key) {
        return new DynamicCommandExceptionType(a -> text(key, a));
    }

    /** The bound comes first in the server's texts, the value found second. */
    private static Dynamic2CommandExceptionType bound(String key) {
        return new Dynamic2CommandExceptionType((found, bound) -> text(key, bound, found));
    }

    /** The server's texts of Brigadier's built-in exceptions. */
    private static final class Texts implements BuiltInExceptionProvider {
        private final Dynamic2CommandExceptionType doubleLow = bound("argument.double.low");
        private final Dynamic2CommandExceptionType doubleBig = bound("argument.double.big");
        private final Dynamic2CommandExceptionType floatLow = bound("argument.float.low");
        private final Dynamic2CommandExceptionType floatBig = bound("argument.float.big");
        private final Dynamic2CommandExceptionType intLow = bound("argument.integer.low");
        private final Dynamic2CommandExceptionType intBig = bound("argument.integer.big");
        private final Dynamic2CommandExceptionType longLow = bound("argument.long.low");
        private final Dynamic2CommandExceptionType longBig = bound("argument.long.big");
        private final DynamicCommandExceptionType literal = dynamic("argument.literal.incorrect");
        private final SimpleCommandExceptionType quoteStart = simple("parsing.quote.expected.start");
        private final SimpleCommandExceptionType quoteEnd = simple("parsing.quote.expected.end");
        private final DynamicCommandExceptionType escape = dynamic("parsing.quote.escape");
        private final DynamicCommandExceptionType badBool = dynamic("parsing.bool.invalid");
        private final DynamicCommandExceptionType badInt = dynamic("parsing.int.invalid");
        private final SimpleCommandExceptionType noInt = simple("parsing.int.expected");
        private final DynamicCommandExceptionType badLong = dynamic("parsing.long.invalid");
        private final SimpleCommandExceptionType noLong = simple("parsing.long.expected");
        private final DynamicCommandExceptionType badDouble = dynamic("parsing.double.invalid");
        private final SimpleCommandExceptionType noDouble = simple("parsing.double.expected");
        private final DynamicCommandExceptionType badFloat = dynamic("parsing.float.invalid");
        private final SimpleCommandExceptionType noFloat = simple("parsing.float.expected");
        private final SimpleCommandExceptionType noBool = simple("parsing.bool.expected");
        private final DynamicCommandExceptionType symbol = dynamic("parsing.expected");
        private final SimpleCommandExceptionType unknownCommand = simple("command.unknown.command");
        private final SimpleCommandExceptionType unknownArgument = simple("command.unknown.argument");
        private final SimpleCommandExceptionType separator = simple("command.expected.separator");
        private final DynamicCommandExceptionType parseException = dynamic("command.exception");

        @Override
        public Dynamic2CommandExceptionType doubleTooLow() {
            return doubleLow;
        }

        @Override
        public Dynamic2CommandExceptionType doubleTooHigh() {
            return doubleBig;
        }

        @Override
        public Dynamic2CommandExceptionType floatTooLow() {
            return floatLow;
        }

        @Override
        public Dynamic2CommandExceptionType floatTooHigh() {
            return floatBig;
        }

        @Override
        public Dynamic2CommandExceptionType integerTooLow() {
            return intLow;
        }

        @Override
        public Dynamic2CommandExceptionType integerTooHigh() {
            return intBig;
        }

        @Override
        public Dynamic2CommandExceptionType longTooLow() {
            return longLow;
        }

        @Override
        public Dynamic2CommandExceptionType longTooHigh() {
            return longBig;
        }

        @Override
        public DynamicCommandExceptionType literalIncorrect() {
            return literal;
        }

        @Override
        public SimpleCommandExceptionType readerExpectedStartOfQuote() {
            return quoteStart;
        }

        @Override
        public SimpleCommandExceptionType readerExpectedEndOfQuote() {
            return quoteEnd;
        }

        @Override
        public DynamicCommandExceptionType readerInvalidEscape() {
            return escape;
        }

        @Override
        public DynamicCommandExceptionType readerInvalidBool() {
            return badBool;
        }

        @Override
        public DynamicCommandExceptionType readerInvalidInt() {
            return badInt;
        }

        @Override
        public SimpleCommandExceptionType readerExpectedInt() {
            return noInt;
        }

        @Override
        public DynamicCommandExceptionType readerInvalidLong() {
            return badLong;
        }

        @Override
        public SimpleCommandExceptionType readerExpectedLong() {
            return noLong;
        }

        @Override
        public DynamicCommandExceptionType readerInvalidDouble() {
            return badDouble;
        }

        @Override
        public SimpleCommandExceptionType readerExpectedDouble() {
            return noDouble;
        }

        @Override
        public DynamicCommandExceptionType readerInvalidFloat() {
            return badFloat;
        }

        @Override
        public SimpleCommandExceptionType readerExpectedFloat() {
            return noFloat;
        }

        @Override
        public SimpleCommandExceptionType readerExpectedBool() {
            return noBool;
        }

        @Override
        public DynamicCommandExceptionType readerExpectedSymbol() {
            return symbol;
        }

        @Override
        public SimpleCommandExceptionType dispatcherUnknownCommand() {
            return unknownCommand;
        }

        @Override
        public SimpleCommandExceptionType dispatcherUnknownArgument() {
            return unknownArgument;
        }

        @Override
        public SimpleCommandExceptionType dispatcherExpectedArgumentSeparator() {
            return separator;
        }

        @Override
        public DynamicCommandExceptionType dispatcherParseException() {
            return parseException;
        }
    }
}
