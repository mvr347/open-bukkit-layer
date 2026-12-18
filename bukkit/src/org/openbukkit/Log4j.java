// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.AbstractConfiguration;
import org.apache.logging.log4j.core.config.ConfigurationSource;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * The console as on Paper: Log4j Core is the logging back end, with one logger context for the
 * layer and all plugins, and everything the layer and the plugins log (also through
 * {@code java.util.logging} and SLF4J) passes its root logger. Plugins that add filters or
 * appenders to it ({@code (org.apache.logging.log4j.core.Logger) LogManager.getRootLogger()}:
 * AuthMe hides passwords, DiscordSRV mirrors the console) work; the one appender writes to the
 * server log.
 */
final class Log4j {
    private Log4j() {}

    /** Configures Log4j before its first use. */
    static void install() {
        System.setProperty("log4j2.contextSelector", "org.apache.logging.log4j.core.selector.BasicContextSelector");
        System.setProperty("log4j2.shutdownHookEnabled", "false");
        System.setProperty("log4j2.disable.jmx", "true");
        System.setProperty("log4j2.statusLoggerLevel", "ERROR");
        LoggerContext context = (LoggerContext) LogManager.getContext(false);
        context.setConfiguration(new Config());
    }

    /** One appender on the root logger, level INFO. */
    private static final class Config extends AbstractConfiguration {
        Config() {
            super(null, ConfigurationSource.NULL_SOURCE);
            setName("Open Bukkit Layer");
        }

        @Override
        protected void doConfigure() {
            ServerLog appender = new ServerLog();
            appender.start();
            addAppender(appender);
            LoggerConfig root = getRootLogger();
            root.getAppenders().keySet().forEach(root::removeAppender);
            root.addAppender(appender, null, null);
            root.setLevel(Level.INFO);
        }
    }

    /** Writes log events to the server log. */
    private static final class ServerLog extends AbstractAppender {
        private static final java.util.regex.Pattern ANSI = java.util.regex.Pattern.compile("\u001B\\[[0-9;]*[A-Za-z]");

        ServerLog() {
            super("Open Bukkit Layer", null, null, true, Property.EMPTY_ARRAY);
        }

        private static String clean(String text) {
            if (text == null || text.isEmpty()) {
                return "";
            }
            if (text.indexOf('\u001B') >= 0) {
                text = ANSI.matcher(text).replaceAll("");
            }
            if (text.indexOf('\r') >= 0) {
                text = text.replace("\r", "");
            }
            return text;
        }

        @Override
        public void append(LogEvent event) {
            Level level = event.getLevel();
            int out = level.isMoreSpecificThan(Level.ERROR)
                    ? SoulCore.log_level.ERROR
                    : level.isMoreSpecificThan(Level.WARN) ? SoulCore.log_level.WARN : SoulCore.log_level.INFO;
            String text = event.getMessage() == null ? "" : event.getMessage().getFormattedMessage();
            if (event.getThrown() != null) {
                text += "\n" + Native.trace(event.getThrown());
            }
            Native.log(out, source(event.getLoggerName()), clean(text));
        }
    }

    /** The server logger's name ({@code Bukkit.getLogger()}): the layer's own lines. */
    static final String SERVER_LOGGER = "Open Bukkit Layer";

    /**
     * The source a line of logger {@code name} shows, as on Paper's console: {@code [name]}, except
     * the root logger, Minecraft's loggers and the plugins Paper shows without one (they log under
     * class names); the server logger's lines are the layer's own ({@code [openbukkit]}).
     */
    static String source(String name) {
        if (name == null
                || name.isEmpty()
                || name.equals("Minecraft")
                || name.equals("Minecraft.AWE")
                || name.startsWith("net.minecraft.")
                || name.startsWith("com.mojang.")
                || name.startsWith("com.sk89q.")
                || name.startsWith("ru.tehkode.")) {
            return "";
        }
        return name.equals(SERVER_LOGGER) ? Native.ID : name;
    }

    /** The process's own streams while {@link #captureStdio} is in effect. */
    private static java.io.PrintStream stdout, stderr;

    /**
     * Sends what plugins print to {@code System.out} and {@code System.err} to the server log as
     * {@code [STDOUT]} and {@code [STDERR]} lines (the loggers' names), like Vanilla and Paper, so it also reaches
     * {@code logs/latest.log}.
     */
    static synchronized void captureStdio() {
        if (stdout != null) {
            return;
        }
        stdout = System.out;
        stderr = System.err;
        System.setOut(new java.io.PrintStream(
                new LineStream("STDOUT", Level.INFO, stdout), true, java.nio.charset.StandardCharsets.UTF_8));
        System.setErr(new java.io.PrintStream(
                new LineStream("STDERR", Level.WARN, stderr), true, java.nio.charset.StandardCharsets.UTF_8));
    }

    /** Gives the process its own streams back. */
    static synchronized void releaseStdio() {
        if (stdout == null) {
            return;
        }
        System.setOut(stdout);
        System.setErr(stderr);
        stdout = null;
        stderr = null;
    }

    /** Logs each line written to it; what logging itself prints goes to the original stream. */
    private static final class LineStream extends java.io.OutputStream {
        private static final ThreadLocal<Boolean> LOGGING = ThreadLocal.withInitial(() -> false);
        private final org.apache.logging.log4j.Logger logger;
        private final Level level;
        private final java.io.PrintStream original;
        private final java.io.ByteArrayOutputStream line = new java.io.ByteArrayOutputStream(128);

        LineStream(String name, Level level, java.io.PrintStream original) {
            this.logger = LogManager.getLogger(name);
            this.level = level;
            this.original = original;
        }

        @Override
        public void write(int b) {
            if (LOGGING.get()) {
                original.write(b);
                return;
            }
            synchronized (line) {
                if (b == '\n') {
                    emit();
                } else {
                    line.write(b);
                }
            }
        }

        @Override
        public void write(byte[] b, int off, int len) {
            if (LOGGING.get()) {
                original.write(b, off, len);
                return;
            }
            synchronized (line) {
                for (int i = off; i < off + len; i++) {
                    if (b[i] == '\n') {
                        emit();
                    } else {
                        line.write(b[i]);
                    }
                }
            }
        }

        private void emit() {
            String text = line.toString(java.nio.charset.StandardCharsets.UTF_8);
            line.reset();
            if (text.endsWith("\r")) {
                text = text.substring(0, text.length() - 1);
            }
            LOGGING.set(true);
            try {
                logger.log(level, text);
            } finally {
                LOGGING.set(false);
            }
        }
    }

    /** Logs a JUL record through Log4j (its root logger's filters and the appender). */
    static void log(String logger, java.util.logging.Level julLevel, String message, Throwable thrown) {
        int v = julLevel.intValue();
        Level level = v >= java.util.logging.Level.SEVERE.intValue()
                ? Level.ERROR
                : v >= java.util.logging.Level.WARNING.intValue()
                        ? Level.WARN
                        : v >= java.util.logging.Level.INFO.intValue()
                                ? Level.INFO
                                : v >= java.util.logging.Level.FINE.intValue() ? Level.DEBUG : Level.TRACE;
        LogManager.getLogger(logger == null ? "" : logger).log(level, message, thrown);
    }
}
