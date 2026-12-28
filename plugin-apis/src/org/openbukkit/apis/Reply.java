// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.apis;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * What a tool answers ({@link ToolOffer}). What it throws instead means that the request was wrong or
 * something is broken.
 */
public final class Reply {
    private static final int MAX_ORDER = 64;

    private final Data data;
    private final String order;

    private Reply(Data data, String order) {
        this.data = data;
        this.order = order;
    }

    /**
     * It is done, and these are the fields of the answer. A change best answers the old and the new value.
     */
    public static Reply done(Data answer) {
        return new Reply(fields(answer), null);
    }

    /**
     * No, and <b>nothing has changed</b>. {@code reason} is a short word: {@code not-found}, {@code limit},
     * {@code off} or one of yours. {@code text} tells the agent why.
     */
    public static Reply refused(String reason, String text) {
        return new Reply(
                new Data()
                        .with("refused", Objects.requireNonNull(reason, "reason"))
                        .with("text", text),
                null);
    }

    /**
     * <b>Nothing has happened yet, a person has to agree first.</b> {@code text} is what the person is asked.
     * After a yes the same request comes again with {@link ToolOffer.Call#confirmed}. Only for functions that
     * are restricted: an open one never believes a plugin in a sandbox.
     */
    public static Reply ask(String text) {
        return new Reply(new Data().with("ask", "confirm").with("text", text), null);
    }

    /**
     * It has begun and <b>goes on after the answer</b>: an order with an id of your own, at most 64 bytes,
     * that you give no second time. {@link ToolOffer#orders} tells how far it is. Only for a function with
     * {@link Tool#givesOrders}.
     */
    public static Reply order(String id) {
        return new Reply(new Data().with(Tool.ORDER, id), Objects.requireNonNull(id, "id"));
    }

    Data data(boolean orders) {
        if (order != null) {
            int bytes = order.getBytes(StandardCharsets.UTF_8).length;
            if (!orders) {
                throw new IllegalStateException(
                        "the work has begun, but its order is lost: the tool needs givesOrders");
            }
            if (bytes < 1 || bytes > MAX_ORDER) {
                throw new IllegalStateException("the work has begun, but its order is lost: the id has " + bytes
                        + " bytes, not 1 to " + MAX_ORDER);
            }
        }
        return data;
    }

    /** {@code answer} when it can be told apart from a refusal, a question and an order. */
    static Data fields(Data answer) {
        for (String name : Tool.TAKEN) {
            if (answer.fields().containsKey(name)) {
                throw new IllegalStateException(
                        "the tool ran, but its answer has a field " + name + ", which only Reply." + name + " may set");
            }
        }
        return answer;
    }
}
