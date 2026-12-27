// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.apis;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.openbukkit.apis.PluginApis.PluginKind;
import org.openbukkit.apis.PluginCallException.Code;

/**
 * Functions you offer to AI agents ({@link PluginApis#offerTools}). A server's owner may let an AI agent
 * help on the server. A plugin that connects AI agents finds the functions {@code <your id>:tools} of every
 * other plugin, reads what they are for, and calls them. The description, and whether a function is open or
 * restricted, follow from {@link Tool}. When nobody reads them, nothing happens.
 *
 * <pre>{@code
 * PluginApis.of(this).offerTools()
 *         .tool(Tool.read("get_price", "Tells what an item costs in the shop.").input(schema), call -> {
 *             Double price = prices.get(call.request().text("item"));
 *             return price != null
 *                     ? Reply.done(new Data().with("price", price))
 *                     : Reply.refused("not-found", "The shop does not sell this item.");
 *         })
 *         .register();
 * }</pre>
 *
 * Every plugin can call a tool, not only one that connects agents, and nobody checks the request against
 * {@link Tool#input} for you: read and check everything first, then change something.
 *
 * <p>A call can be bound: to what a player may do, to an area, to a number of blocks. A tool that keeps to a
 * bound says so with {@link Tool#heeds} and looks at it in the {@link Call}. <b>A call with any other bound is
 * refused before it reaches the tool</b>, so you cannot forget it.
 */
public final class ToolOffer {
    /** The version of the agreement that is kept here, which is the version of the functions. */
    private static final int[] VERSION = {1, 4};
    /** The field of a request that says who asks. */
    private static final String BY = "_by";
    /** The field of it that holds the bounds of later versions. */
    private static final String BOUNDS = "bounds";

    /** A tool that answers at once, on the main thread. */
    @FunctionalInterface
    public interface Now {
        /** Answers the call. */
        Reply run(Call call) throws Exception;
    }

    /** A tool that answers later. What it throws is its answer. */
    @FunctionalInterface
    public interface Later {
        /** Takes the call, on the main thread; {@code answer} may be sent from any thread. */
        void run(Call call, Answer answer) throws Exception;
    }

    /** Tells how far an order is. */
    @FunctionalInterface
    public interface Orders {
        /** Answers how far the order is, on the main thread. */
        OrderState run(Follow follow) throws Exception;
    }

    /**
     * A call of a tool.
     *
     * @param request what it asks
     * @param caller the id of the plugin that calls. The server says it, so nobody can lie about it
     * @param callerKind what kind of plugin that is
     * @param agent the name of the agent that asks, as the plugin that calls says. Null when it says nothing,
     *     or is in a sandbox and the tool is open: then nobody vouches for it
     * @param confirmed whether <b>a person has agreed to exactly this request</b>. The plugin that calls says
     *     so; it is false for one in a sandbox when the tool is open
     * @param preview whether to <b>say only what would happen</b>, and change nothing. Never set for a tool
     *     without {@link Tool#preview}
     * @param player <b>for whom the agent asks</b>, or null. They are in the game and have allowed it. Do only
     *     what they could do themself ({@link Bound#PLAYER}). Never set, as the next two, for a tool that does
     *     not {@link Tool#heeds heed} it: such a call is refused
     * @param area <b>outside of it nothing may change</b>; null for the whole server. Say in the answer what
     *     was left as it is
     * @param blocks how many blocks <b>may change at most</b>; null for any number. An order tells how many have
     *     changed with {@link OrderState#blocks}
     */
    public record Call(
            Data request,
            String caller,
            PluginKind callerKind,
            String agent,
            boolean confirmed,
            boolean preview,
            UUID player,
            Area area,
            Long blocks) {
        static Call read(ApiOffer.Call call, boolean open) {
            Data request = new Data();
            request.fields().putAll(call.request().fields());
            Data by = by(call);
            request.fields().remove(BY);
            // Every plugin in a sandbox may call what is open, so nobody has allowed this one to speak for an
            // agent or a person.
            boolean believed = !open || call.callerKind() != PluginKind.SANDBOXED;
            String agent = by.get("agent") == null ? null : by.text("agent");
            boolean confirmed = by.get("confirmed") != null && by.bool("confirmed");
            boolean preview = by.get("preview") != null && by.bool("preview");
            UUID player = by.get("player") == null ? null : by.uuid("player");
            Area area = by.get("area") == null ? null : Area.read(by.data("area"));
            Long blocks = by.get("blocks") == null ? null : Long.valueOf(by.integer("blocks"));
            if (blocks != null && blocks < 0) {
                throw new PluginCallException(Code.INVALID_ARGUMENT, "the field " + BY + ".blocks: it is below 0");
            }
            return new Call(
                    request,
                    call.caller(),
                    call.callerKind(),
                    believed ? agent : null,
                    believed && confirmed,
                    preview,
                    player,
                    area,
                    blocks);
        }

        private static Data by(ApiOffer.Call call) {
            Object by = call.request().get(BY);
            if (by != null && !(by instanceof Data)) {
                throw new PluginCallException(Code.INVALID_ARGUMENT, "the field " + BY + ": it has no fields");
            }
            return by == null ? new Data() : (Data) by;
        }
    }

    /**
     * Somebody asks how far an order is.
     *
     * @param id the id, as {@link Reply#order} gave it
     * @param cancel the order shall stop. It may do so later and be {@link OrderState#running} until then
     * @param call who asks
     */
    public record Follow(String id, boolean cancel, Call call) {}

    /** How far an order is. */
    public static final class OrderState {
        private final Data data;

        private OrderState(Data data) {
            this.data = data;
        }

        /** There is no such order. */
        public static OrderState unknown() {
            return new OrderState(
                    Reply.refused("not-found", "There is no such order.").data(false));
        }

        /**
         * It goes on. {@code share} is what is done of it, from 0 to 1, or null; {@code text} what it is doing,
         * in a few words, or null.
         */
        public static OrderState running(Double share, String text) {
            Double known = share == null || share.isNaN() ? null : Double.valueOf(Math.clamp(share, 0.0, 1.0));
            return new OrderState(new Data().with("share", known).with("text", text));
        }

        /** It is done: the answer the tool gives, as in {@link Reply#done}. */
        public static OrderState done(Data answer) {
            return new OrderState(new Data().with("end", "done").with("answer", Reply.fields(answer)));
        }

        /** It has not worked or was stopped, and a part may have happened. */
        public static OrderState failed(String why) {
            return new OrderState(new Data().with("end", "failed").with("text", why));
        }

        /** How many blocks have changed until now, for a tool that heeds {@link Bound#BLOCKS}. */
        public OrderState blocks(long changed) {
            return data.get("refused") != null ? this : new OrderState(data.with("blocks", changed));
        }
    }

    /** The answer a tool still owes. Send it within 30 seconds. */
    public static final class Answer {
        private final ApiOffer.Answer answer;
        private final boolean orders;

        private Answer(ApiOffer.Answer answer, boolean orders) {
            this.answer = answer;
            this.orders = orders;
        }

        /** Answers the call, from any thread; whether the caller still waited for it. */
        public boolean send(Reply reply) {
            return answer.send(reply.data(orders));
        }

        /** Answers with a failure; the caller gets the text. */
        public boolean fail(String why) {
            return answer.fail(why);
        }
    }

    private final ApiOffer offer;
    private final List<Tool> tools = new ArrayList<>();
    private String guide;
    private boolean orders;
    private volatile Data description;

    ToolOffer(PluginApis apis) {
        offer = apis.offer(apis.id() + ":tools", VERSION[0], VERSION[1]).open(Tool.DESCRIBE, call -> description);
    }

    /** Says how the tools work together, in at most 4000 letters. */
    public ToolOffer guide(String text) {
        guide = text;
        return this;
    }

    /** Adds a tool that answers at once. Whether it is open or restricted follows from its class. */
    public ToolOffer tool(Tool tool, Now run) {
        Objects.requireNonNull(run, "run");
        boolean open = tool.isOpen();
        ApiOffer.Now now = raw -> {
            Reply refusal = refusal(raw, tool.heeds, tool.preview);
            return (refusal != null ? refusal : run.run(Call.read(raw, open))).data(tool.orders);
        };
        if (open) {
            offer.open(tool.name, now);
        } else {
            offer.restricted(tool.name, now);
        }
        tools.add(tool);
        return this;
    }

    /** Adds a tool that answers later, for example after asking a database. */
    public ToolOffer toolLater(Tool tool, Later run) {
        Objects.requireNonNull(run, "run");
        tool.later = true;
        boolean open = tool.isOpen();
        ApiOffer.Later later = (raw, sender) -> {
            Answer answer = new Answer(sender, tool.orders);
            Reply refusal = refusal(raw, tool.heeds, tool.preview);
            if (refusal != null) {
                answer.send(refusal);
            } else {
                run.run(Call.read(raw, open), answer);
            }
        };
        if (open) {
            offer.openLater(tool.name, later);
        } else {
            offer.restrictedLater(tool.name, later);
        }
        tools.add(tool);
        return this;
    }

    /**
     * The refusal of a call that asks for something the tool would pass over, or null. What later versions add
     * to the bounds stands in {@code bounds}, and none of it is known here; every other new field is information.
     */
    static Reply refusal(ApiOffer.Call call, Set<Bound> heeds, boolean preview) {
        Data by = Call.by(call);
        for (Bound bound : Bound.values()) {
            if (by.get(bound.word) != null && !heeds.contains(bound)) {
                return notHeeded(bound.word);
            }
        }
        if (by.get(BOUNDS) != null) {
            if (!(by.get(BOUNDS) instanceof Data later)) {
                throw new PluginCallException(
                        Code.INVALID_ARGUMENT, "the field " + BY + "." + BOUNDS + ": it has no fields");
            }
            for (String word : later.fields().keySet()) {
                if (later.get(word) != null) {
                    return notHeeded(BOUNDS + "." + word);
                }
            }
        }
        if (!preview && by.get("preview") != null && by.bool("preview")) {
            return Reply.refused(
                    "no-preview", "This function cannot say beforehand what it would do. Nothing has changed.");
        }
        return null;
    }

    private static Reply notHeeded(String name) {
        return Reply.refused(
                "not-heeded",
                "This function cannot keep to the limit " + BY + "." + name + " of the call. Nothing has changed.");
    }

    /**
     * Tells how far the orders are that tools gave with {@link Reply#order}, and stops one when {@link
     * Follow#cancel} is set. It is asked about once a second until the order has ended, so keep the end for
     * some minutes. It is restricted. Limits belong to the call that began the order, so a question about it
     * that has some is refused.
     */
    public ToolOffer orders(Orders run) {
        Objects.requireNonNull(run, "run");
        offer.restricted(Tool.ORDER, raw -> {
            Reply refusal = refusal(raw, Set.of(), false);
            if (refusal != null) {
                return refusal.data(false);
            }
            Call call = Call.read(raw, false);
            Data request = call.request();
            boolean cancel = request.get("cancel") != null && request.bool("cancel");
            return run.run(new Follow(request.text(Tool.ORDER), cancel, call)).data;
        });
        orders = true;
        return this;
    }

    /**
     * Offers the tools, in place of those you offered before. False where that is not possible, as {@link
     * ApiOffer#register}.
     *
     * @throws PluginCallException for a description agents cannot read, also on Paper; the text names the
     *     tool, the field and what is wrong
     */
    public boolean register() {
        description = Tool.description(tools, guide, orders);
        return offer.register();
    }

    /** Takes the tools back before your plugin is disabled, which does it too. */
    public void withdraw() {
        offer.withdraw();
    }
}
