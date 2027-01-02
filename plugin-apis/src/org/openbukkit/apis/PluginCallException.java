// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.apis;

/**
 * A failed call of another plugin's function. {@link #code} says whether the function ran. Also a question
 * of {@link Protection} without an answer, which changed nothing: you may ask it again.
 */
public final class PluginCallException extends RuntimeException {
    private static final long serialVersionUID = 1;

    /** Why a call failed. Only with {@link #UNCLEAR} and {@link #FAILED} did the function run, or may have. */
    public enum Code {
        /** It did not run: use {@link PluginApi#callLater}, or try again in a later tick. */
        BUSY(13),
        /** It did not run: the owner of the server has to allow it. The console names the command. */
        DENIED(12),
        /** It did not run: no plugin offers it. */
        NOT_FOUND(3),
        /** It did not run: its plugin is disabled, or yours is. */
        DISABLED(8),
        /** It did not run: the request is larger than 1 MiB, or too many calls are open. */
        LIMIT(10),
        /**
         * It did not run: the call or its request is wrong. Also a field that is missing or of another type
         * in a {@link Data} that is no answer: a request your function reads, or an event.
         */
        INVALID_ARGUMENT(5),
        /** It did not run: it is too early, call from {@code onEnable} on. */
        WRONG_PHASE(7),
        /** It did not run: this server does not connect plugins ({@link PluginApis#available}). */
        NOT_AVAILABLE(2),
        /**
         * It <b>may have run</b>. Never call again by yourself, or money arrives twice: ask the other
         * plugin what happened. Also when it did run and you cannot read its answer, because it is broken or
         * a field you ask for is missing or of another type.
         */
        UNCLEAR(14),
        /** It ran and failed; the message says why. */
        FAILED(1);

        final int status;

        Code(int status) {
            this.status = status;
        }

        static Code of(int status) {
            for (Code code : values()) {
                if (code.status == status) {
                    return code;
                }
            }
            return FAILED;
        }
    }

    /** What went wrong. */
    private final Code code;

    /** A failure; a function of yours may throw one, its caller then gets the message. */
    public PluginCallException(Code code, String message) {
        super(message);
        this.code = code;
    }

    /** What went wrong. */
    public Code code() {
        return code;
    }

    /** Whether the function ran or may have run: then calling again may do it twice. */
    public boolean mayHaveRun() {
        return code == Code.UNCLEAR || code == Code.FAILED;
    }
}
