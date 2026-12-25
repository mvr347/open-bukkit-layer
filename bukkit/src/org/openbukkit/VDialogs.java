// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.google.gson.JsonElement;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.dialog.PaperDialogResponseView;
import io.papermc.paper.registry.RegistryBuilderFactory;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.DialogInstancesProvider;
import io.papermc.paper.registry.data.dialog.DialogRegistryEntry;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.action.DialogActionCallback;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.body.ItemDialogBody;
import io.papermc.paper.registry.data.dialog.body.PlainMessageBodyImpl;
import io.papermc.paper.registry.data.dialog.body.PlainMessageDialogBody;
import io.papermc.paper.registry.data.dialog.input.BooleanDialogInput;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.input.NumberRangeDialogInput;
import io.papermc.paper.registry.data.dialog.input.SingleOptionDialogInput;
import io.papermc.paper.registry.data.dialog.input.TextDialogInput;
import io.papermc.paper.registry.data.dialog.input.TextDialogInputImpl;
import io.papermc.paper.registry.data.dialog.type.ConfirmationType;
import io.papermc.paper.registry.data.dialog.type.DialogListType;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import io.papermc.paper.registry.data.dialog.type.MultiActionType;
import io.papermc.paper.registry.data.dialog.type.MultiActionTypeImpl;
import io.papermc.paper.registry.data.dialog.type.NoticeType;
import io.papermc.paper.registry.data.dialog.type.ServerLinksType;
import io.papermc.paper.registry.set.RegistryKeySet;
import io.papermc.paper.registry.set.RegistrySet;
import io.papermc.paper.registry.set.RegistryValueSet;
import io.papermc.paper.registry.set.RegistryValueSetBuilder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.dialog.DialogLike;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.api.BinaryTagHolder;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;

/**
 * Paper's dialog API: {@code Dialog.create} and the dialog parts' factories build plain values;
 * a dialog goes to the client as Vanilla's dialog definition in SNBT
 * ({@code soulshale.players} {@code show_dialog}), a registered dialog by its id. Callbacks of
 * {@code DialogAction.customClick(callback, options)} run when the player's custom click
 * (`PLAYER_CUSTOM_CLICK`) names them.
 */
public final class VDialogs implements io.papermc.paper.registry.data.RegistryBuilderProvider, DialogInstancesProvider {
    /** The namespace and path prefix of the ids of registered callbacks. */
    static final String CALLBACK_PREFIX = "openbukkit:dialog_callback/";

    private static final Map<UUID, Callback> CALLBACKS = new ConcurrentHashMap<>();

    private record Callback(DialogActionCallback run, int[] uses, long until) {}

    // ----- Providers

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public <
                    T extends io.papermc.paper.registry.RegistryElement.Inlineable<T, ?, B> & org.bukkit.Keyed,
                    B extends io.papermc.paper.registry.RegistryBuilder<T>>
            T create(
                    io.papermc.paper.registry.RegistryKey<T> key,
                    Consumer<RegistryBuilderFactory<T, ? extends B>> value) {
        if (key.equals(io.papermc.paper.registry.RegistryKey.DIALOG)) {
            return (T) inline((Consumer) value);
        }
        if (key.equals(io.papermc.paper.registry.RegistryKey.SOUND_EVENT)) {
            return (T) org.openbukkit.registry.SoundHolders.inline((Consumer) value);
        }
        if (key.equals(io.papermc.paper.registry.RegistryKey.INSTRUMENT)) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: inline music instruments are not implemented yet");
        }
        if (key.equals(io.papermc.paper.registry.RegistryKey.TRIM_MATERIAL)) {
            throw new UnsupportedOperationException("Open Bukkit Layer: inline trim materials are not implemented yet");
        }
        if (key.equals(io.papermc.paper.registry.RegistryKey.TRIM_PATTERN)) {
            throw new UnsupportedOperationException("Open Bukkit Layer: inline trim patterns are not implemented yet");
        }
        throw new IllegalArgumentException("No inlined values in " + key);
    }

    @Override
    public <T extends io.papermc.paper.registry.RegistryElement.Buildable<T, E, ?>, E>
            io.papermc.paper.registry.holder.RegistryHolder.Reference<T, E> createTransientReferenceHolder(
                    TypedKey<T> key) {
        return new org.openbukkit.registry.Holders.Reference<>(java.util.Objects.requireNonNull(key, "key"));
    }

    /** A dialog built in place (not registered). */
    static Dialog inline(Consumer<RegistryBuilderFactory<Dialog, ? extends DialogRegistryEntry.Builder>> value) {
        Objects.requireNonNull(value, "value");
        EntryBuilder builder = new EntryBuilder();
        value.accept(new RegistryBuilderFactory<>() {
            @Override
            public EntryBuilder empty() {
                return builder;
            }

            @Override
            public EntryBuilder copyFrom(TypedKey<Dialog> key) {
                throw new UnsupportedOperationException(
                        "Open Bukkit Layer: copying the registered dialog " + key.key() + " is not implemented yet");
            }
        });
        if (builder.base == null || builder.type == null) {
            throw new IllegalStateException("A dialog needs a base and a type");
        }
        return new InlineDialog(builder.base, builder.type);
    }

    @Override
    public DialogBase.Builder dialogBaseBuilder(Component title) {
        return new BaseBuilder(Objects.requireNonNull(title, "title"));
    }

    @Override
    public ActionButton.Builder actionButtonBuilder(Component label) {
        return new ButtonBuilder(Objects.requireNonNull(label, "label"));
    }

    @Override
    public DialogAction.CustomClickAction register(DialogActionCallback callback, ClickCallback.Options options) {
        long now = System.currentTimeMillis();
        CALLBACKS.values().removeIf(c -> c.until < now);
        UUID id = UUID.randomUUID();
        long lifetime = options.lifetime().toMillis();
        CALLBACKS.put(
                id,
                new Callback(callback, new int[] {options.uses()}, lifetime <= 0 ? Long.MAX_VALUE : now + lifetime));
        return new Custom(Key.key(CALLBACK_PREFIX + id), null);
    }

    @Override
    public DialogAction.StaticAction staticAction(ClickEvent<?> value) {
        return new Static(Objects.requireNonNull(value, "value"));
    }

    @Override
    public DialogAction.CommandTemplateAction commandTemplate(String template) {
        return new Template(Objects.requireNonNull(template, "template"));
    }

    @Override
    public DialogAction.CustomClickAction customClick(Key id, BinaryTagHolder additions) {
        return new Custom(Objects.requireNonNull(id, "id"), additions);
    }

    @Override
    public ItemDialogBody.Builder itemDialogBodyBuilder(ItemStack item) {
        return new ItemBodyBuilder(Objects.requireNonNull(item, "item"));
    }

    @Override
    public PlainMessageDialogBody plainMessageDialogBody(Component contents) {
        return new PlainMessageBodyImpl(contents);
    }

    @Override
    public PlainMessageDialogBody plainMessageDialogBody(Component contents, int width) {
        return new PlainMessageBodyImpl(contents, width);
    }

    @Override
    public BooleanDialogInput.Builder booleanBuilder(String key, Component label) {
        return new BoolBuilder(key, label);
    }

    @Override
    public NumberRangeDialogInput.Builder numberRangeBuilder(String key, Component label, float start, float end) {
        return new RangeBuilder(key, label, start, end);
    }

    @Override
    public SingleOptionDialogInput.Builder singleOptionBuilder(
            String key, Component label, List<SingleOptionDialogInput.OptionEntry> entries) {
        return new OptionBuilder(key, label, List.copyOf(entries));
    }

    @Override
    public SingleOptionDialogInput.OptionEntry singleOptionEntry(String id, Component display, boolean initial) {
        return new OptionEntry(id, display, initial);
    }

    @Override
    public TextDialogInput.Builder textBuilder(String key, Component label) {
        return new TextDialogInputImpl.BuilderImpl(key, label);
    }

    @Override
    public TextDialogInput.MultilineOptions multilineOptions(Integer maxLines, Integer height) {
        return new Multiline(maxLines, height);
    }

    @Override
    public ConfirmationType confirmation(ActionButton yesButton, ActionButton noButton) {
        return new Confirmation(yesButton, noButton);
    }

    @Override
    public DialogListType.Builder dialogList(RegistrySet<Dialog> dialogs) {
        return new ListBuilder(dialogs);
    }

    @Override
    public MultiActionType.Builder multiAction(List<ActionButton> actions) {
        return new MultiActionTypeImpl.BuilderImpl(actions);
    }

    @Override
    public NoticeType notice() {
        return new Notice(null);
    }

    @Override
    public NoticeType notice(ActionButton action) {
        return new Notice(action);
    }

    @Override
    public ServerLinksType serverLinks(ActionButton exitAction, int columns, int buttonWidth) {
        return new Links(exitAction, columns, buttonWidth);
    }

    // ----- Values

    /** A dialog made by {@code Dialog.create}: not in a registry, sent as its definition. */
    record InlineDialog(DialogBase base, DialogType type) implements Dialog, DialogRegistryEntry {
        @Override
        public NamespacedKey getKey() {
            throw new IllegalStateException("An inline dialog has no key");
        }

        @Override
        public boolean is(TypedKey<Dialog> key) {
            return false;
        }

        @Override
        public boolean is(net.kyori.adventure.key.Key key) {
            return false;
        }

        @Override
        public boolean is(io.papermc.paper.registry.tag.TagKey<Dialog> tag) {
            return false;
        }
    }

    record Base(
            Component title,
            Component externalTitle,
            boolean canCloseWithEscape,
            boolean pause,
            DialogBase.DialogAfterAction afterAction,
            List<DialogBody> body,
            List<DialogInput> inputs)
            implements DialogBase {}

    record Button(Component label, Component tooltip, int width, DialogAction action) implements ActionButton {}

    record Static(ClickEvent<?> value) implements DialogAction.StaticAction {}

    record Template(String template) implements DialogAction.CommandTemplateAction {}

    record Custom(Key id, BinaryTagHolder additions) implements DialogAction.CustomClickAction {}

    record ItemBody(
            ItemStack item,
            PlainMessageDialogBody description,
            boolean showDecorations,
            boolean showTooltip,
            int width,
            int height)
            implements ItemDialogBody {}

    record Bool(String key, Component label, boolean initial, String onTrue, String onFalse)
            implements BooleanDialogInput {}

    record Range(
            String key,
            int width,
            Component label,
            String labelFormat,
            float start,
            float end,
            Float initial,
            Float step)
            implements NumberRangeDialogInput {}

    record Option(
            String key,
            int width,
            List<SingleOptionDialogInput.OptionEntry> entries,
            Component label,
            boolean labelVisible)
            implements SingleOptionDialogInput {}

    record OptionEntry(String id, Component display, boolean initial) implements SingleOptionDialogInput.OptionEntry {}

    record Multiline(Integer maxLines, Integer height) implements TextDialogInput.MultilineOptions {}

    record Confirmation(ActionButton yesButton, ActionButton noButton) implements ConfirmationType {}

    record DialogList(RegistrySet<Dialog> dialogs, ActionButton exitAction, int columns, int buttonWidth)
            implements DialogListType {}

    record Notice(ActionButton action) implements NoticeType {
        @Override
        public ActionButton action() {
            return action != null ? action : new Button(Component.translatable("gui.ok"), null, 150, null);
        }
    }

    record Links(ActionButton exitAction, int columns, int buttonWidth) implements ServerLinksType {}

    // ----- Builders

    static final class EntryBuilder implements DialogRegistryEntry.Builder {
        private DialogBase base;
        private DialogType type;

        @Override
        public DialogBase base() {
            return base;
        }

        @Override
        public DialogType type() {
            return type;
        }

        @Override
        public EntryBuilder base(DialogBase base) {
            this.base = Objects.requireNonNull(base, "base");
            return this;
        }

        @Override
        public EntryBuilder type(DialogType type) {
            this.type = Objects.requireNonNull(type, "type");
            return this;
        }

        @Override
        public RegistryValueSetBuilder<Dialog, DialogRegistryEntry.Builder> registryValueSet() {
            return new ValueSetBuilder();
        }
    }

    /** Inline dialogs for a dialog list, each built as {@code Dialog.create} builds one. */
    static final class ValueSetBuilder implements RegistryValueSetBuilder<Dialog, DialogRegistryEntry.Builder> {
        private final List<Dialog> dialogs = new ArrayList<>();

        @Override
        public ValueSetBuilder add(
                Consumer<RegistryBuilderFactory<Dialog, ? extends DialogRegistryEntry.Builder>> builder) {
            dialogs.add(inline(builder));
            return this;
        }

        @Override
        public RegistryValueSet<Dialog> build() {
            return RegistrySet.valueSet(io.papermc.paper.registry.RegistryKey.DIALOG, dialogs);
        }
    }

    static final class BaseBuilder implements DialogBase.Builder {
        private final Component title;
        private Component externalTitle;
        private boolean escape = true;
        private boolean pause = true;
        private DialogBase.DialogAfterAction after = DialogBase.DialogAfterAction.CLOSE;
        private List<DialogBody> body = List.of();
        private List<DialogInput> inputs = List.of();

        BaseBuilder(Component title) {
            this.title = title;
        }

        @Override
        public BaseBuilder externalTitle(Component title) {
            externalTitle = title;
            return this;
        }

        @Override
        public BaseBuilder canCloseWithEscape(boolean can) {
            escape = can;
            return this;
        }

        @Override
        public BaseBuilder pause(boolean pause) {
            this.pause = pause;
            return this;
        }

        @Override
        public BaseBuilder afterAction(DialogBase.DialogAfterAction action) {
            after = Objects.requireNonNull(action, "afterAction");
            return this;
        }

        @Override
        public BaseBuilder body(List<? extends DialogBody> body) {
            this.body = List.copyOf(body);
            return this;
        }

        @Override
        public BaseBuilder inputs(List<? extends DialogInput> inputs) {
            this.inputs = List.copyOf(inputs);
            return this;
        }

        @Override
        public DialogBase build() {
            return new Base(title, externalTitle, escape, pause, after, body, inputs);
        }
    }

    static final class ButtonBuilder implements ActionButton.Builder {
        private final Component label;
        private Component tooltip;
        private int width = 150;
        private DialogAction action;

        ButtonBuilder(Component label) {
            this.label = label;
        }

        @Override
        public ButtonBuilder tooltip(Component tooltip) {
            this.tooltip = tooltip;
            return this;
        }

        @Override
        public ButtonBuilder width(int width) {
            this.width = width;
            return this;
        }

        @Override
        public ButtonBuilder action(DialogAction action) {
            this.action = action;
            return this;
        }

        @Override
        public ActionButton build() {
            return new Button(label, tooltip, width, action);
        }
    }

    static final class ItemBodyBuilder implements ItemDialogBody.Builder {
        private final ItemStack item;
        private PlainMessageDialogBody description;
        private boolean decorations = true;
        private boolean tooltip = true;
        private int width = 16;
        private int height = 16;

        ItemBodyBuilder(ItemStack item) {
            this.item = item;
        }

        @Override
        public ItemBodyBuilder description(PlainMessageDialogBody description) {
            this.description = description;
            return this;
        }

        @Override
        public ItemBodyBuilder showDecorations(boolean show) {
            decorations = show;
            return this;
        }

        @Override
        public ItemBodyBuilder showTooltip(boolean show) {
            tooltip = show;
            return this;
        }

        @Override
        public ItemBodyBuilder width(int width) {
            this.width = width;
            return this;
        }

        @Override
        public ItemBodyBuilder height(int height) {
            this.height = height;
            return this;
        }

        @Override
        public ItemDialogBody build() {
            return new ItemBody(item, description, decorations, tooltip, width, height);
        }
    }

    static final class BoolBuilder implements BooleanDialogInput.Builder {
        private final String key;
        private final Component label;
        private boolean initial;
        private String onTrue = "true";
        private String onFalse = "false";

        BoolBuilder(String key, Component label) {
            this.key = key;
            this.label = label;
        }

        @Override
        public BoolBuilder initial(boolean initial) {
            this.initial = initial;
            return this;
        }

        @Override
        public BoolBuilder onTrue(String value) {
            onTrue = value;
            return this;
        }

        @Override
        public BoolBuilder onFalse(String value) {
            onFalse = value;
            return this;
        }

        @Override
        public BooleanDialogInput build() {
            return new Bool(key, label, initial, onTrue, onFalse);
        }
    }

    static final class RangeBuilder implements NumberRangeDialogInput.Builder {
        private final String key;
        private final Component label;
        private final float start;
        private final float end;
        private int width = 200;
        private String format = "options.generic_value";
        private Float initial;
        private Float step;

        RangeBuilder(String key, Component label, float start, float end) {
            this.key = key;
            this.label = label;
            this.start = start;
            this.end = end;
        }

        @Override
        public RangeBuilder width(int width) {
            this.width = width;
            return this;
        }

        @Override
        public RangeBuilder labelFormat(String format) {
            this.format = format;
            return this;
        }

        @Override
        public RangeBuilder initial(Float initial) {
            this.initial = initial;
            return this;
        }

        @Override
        public RangeBuilder step(Float step) {
            this.step = step;
            return this;
        }

        @Override
        public NumberRangeDialogInput build() {
            return new Range(key, width, label, format, start, end, initial, step);
        }
    }

    static final class OptionBuilder implements SingleOptionDialogInput.Builder {
        private final String key;
        private final Component label;
        private final List<SingleOptionDialogInput.OptionEntry> entries;
        private int width = 200;
        private boolean labelVisible = true;

        OptionBuilder(String key, Component label, List<SingleOptionDialogInput.OptionEntry> entries) {
            this.key = key;
            this.label = label;
            this.entries = entries;
        }

        @Override
        public OptionBuilder width(int width) {
            this.width = width;
            return this;
        }

        @Override
        public OptionBuilder labelVisible(boolean visible) {
            labelVisible = visible;
            return this;
        }

        @Override
        public SingleOptionDialogInput build() {
            return new Option(key, width, entries, label, labelVisible);
        }
    }

    static final class ListBuilder implements DialogListType.Builder {
        private final RegistrySet<Dialog> dialogs;
        private ActionButton exit;
        private int columns = 2;
        private int buttonWidth = 150;

        ListBuilder(RegistrySet<Dialog> dialogs) {
            this.dialogs = dialogs;
        }

        @Override
        public ListBuilder exitAction(ActionButton exit) {
            this.exit = exit;
            return this;
        }

        @Override
        public ListBuilder columns(int columns) {
            this.columns = columns;
            return this;
        }

        @Override
        public ListBuilder buttonWidth(int width) {
            buttonWidth = width;
            return this;
        }

        @Override
        public DialogListType build() {
            return new DialogList(dialogs, exit, columns, buttonWidth);
        }
    }

    // ----- Vanilla's dialog definition

    /**
     * What {@code show_dialog} takes for a dialog: the id of a registered one, the SNBT
     * definition of an inline one.
     */
    static String spec(DialogLike dialog) {
        Object value = value(dialog);
        return value instanceof String id ? id : Snbt.write(value);
    }

    /**
     * The definition of an inline dialog, as the configuration's {@code show_dialog} carries it
     * (that packet has no registry to refer to).
     */
    static Map<String, Object> inline(DialogLike dialog) {
        if (Objects.requireNonNull(dialog, "dialog") instanceof InlineDialog d) {
            return definition(d.base(), d.type());
        }
        throw new UnsupportedOperationException(
                "Open Bukkit Layer: only inline dialogs can be shown during the configuration, not "
                        + (dialog instanceof Dialog d
                                ? d.getKey().toString()
                                : dialog.getClass().getName()));
    }

    /** A dialog as its id or its definition (a compound). */
    private static Object value(DialogLike dialog) {
        if (dialog instanceof InlineDialog d) {
            return definition(d.base(), d.type());
        }
        if (dialog instanceof Dialog d) {
            return d.getKey().toString();
        }
        throw new IllegalArgumentException(
                "Open Bukkit Layer: unknown dialog " + dialog.getClass().getName());
    }

    static Map<String, Object> definition(DialogBase base, DialogType type) {
        Map<String, Object> m = new LinkedHashMap<>();
        switch (type) {
            case NoticeType t -> {
                m.put("type", "minecraft:notice");
                m.put("action", button(t.action()));
            }
            case ConfirmationType t -> {
                m.put("type", "minecraft:confirmation");
                m.put("yes", button(t.yesButton()));
                m.put("no", button(t.noButton()));
            }
            case MultiActionType t -> {
                m.put("type", "minecraft:multi_action");
                m.put("actions", t.actions().stream().map(VDialogs::button).toList());
                putButton(m, "exit_action", t.exitAction());
                m.put("columns", t.columns());
            }
            case ServerLinksType t -> {
                m.put("type", "minecraft:server_links");
                putButton(m, "exit_action", t.exitAction());
                m.put("columns", t.columns());
                m.put("button_width", t.buttonWidth());
            }
            case DialogListType t -> {
                m.put("type", "minecraft:dialog_list");
                m.put("dialogs", dialogs(t.dialogs()));
                putButton(m, "exit_action", t.exitAction());
                m.put("columns", t.columns());
                m.put("button_width", t.buttonWidth());
            }
            default ->
                throw new IllegalArgumentException("Open Bukkit Layer: unknown dialog type "
                        + type.getClass().getName());
        }
        m.put("title", text(base.title()));
        if (base.externalTitle() != null) {
            m.put("external_title", text(base.externalTitle()));
        }
        m.put("can_close_with_escape", base.canCloseWithEscape());
        m.put("pause", base.pause());
        m.put("after_action", base.afterAction().name().toLowerCase(java.util.Locale.ROOT));
        m.put("body", base.body().stream().map(VDialogs::body).toList());
        m.put("inputs", base.inputs().stream().map(VDialogs::input).toList());
        return m;
    }

    private static Object dialogs(RegistrySet<Dialog> set) {
        if (set instanceof io.papermc.paper.registry.tag.Tag<Dialog> tag) {
            return "#" + tag.tagKey().key().asString();
        }
        List<Object> out = new ArrayList<>();
        if (set instanceof RegistryKeySet<Dialog> keys) {
            keys.values().forEach(k -> out.add(k.key().asString()));
        } else if (set instanceof RegistryValueSet<Dialog> values) {
            values.values().forEach(d -> out.add(value(d)));
        }
        return out;
    }

    private static void putButton(Map<String, Object> m, String field, ActionButton b) {
        if (b != null) {
            m.put(field, button(b));
        }
    }

    private static Map<String, Object> button(ActionButton b) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("label", text(b.label()));
        if (b.tooltip() != null) {
            m.put("tooltip", text(b.tooltip()));
        }
        m.put("width", b.width());
        if (b.action() != null) {
            m.put("action", action(b.action()));
        }
        return m;
    }

    private static Map<String, Object> action(DialogAction a) {
        Map<String, Object> m = new LinkedHashMap<>();
        switch (a) {
            case DialogAction.CommandTemplateAction t -> {
                m.put("type", "minecraft:dynamic/run_command");
                m.put("template", t.template());
            }
            case DialogAction.CustomClickAction c -> {
                m.put("type", "minecraft:dynamic/custom");
                m.put("id", c.id().asString());
                if (c.additions() != null) {
                    m.put("additions", Snbt.parse(c.additions().string()));
                }
            }
            case DialogAction.StaticAction s -> click(m, s.value());
            default ->
                throw new IllegalArgumentException("Open Bukkit Layer: unknown dialog action "
                        + a.getClass().getName());
        }
        return m;
    }

    /** A click event as Vanilla's static dialog action of the same name. */
    private static void click(Map<String, Object> m, ClickEvent<?> e) {
        String name = e.action().name();
        m.put("type", "minecraft:" + name);
        switch (e.payload()) {
            case ClickEvent.Payload.Int i -> m.put("page", i.integer());
            case ClickEvent.Payload.Dialog d -> m.put("dialog", value(d.dialog()));
            case ClickEvent.Payload.Custom c -> {
                m.put("id", c.key().asString());
                if (c.nbt() != null) {
                    m.put("payload", Snbt.parse(c.nbt().string()));
                }
            }
            case ClickEvent.Payload.Text t ->
                m.put(
                        switch (name) {
                            case "open_url" -> "url";
                            case "copy_to_clipboard" -> "value";
                            case "open_file" -> "path";
                            default -> "command";
                        },
                        t.value());
            default -> throw new IllegalArgumentException("Open Bukkit Layer: unknown click event " + e);
        }
    }

    private static Map<String, Object> body(DialogBody b) {
        Map<String, Object> m = new LinkedHashMap<>();
        switch (b) {
            case PlainMessageDialogBody p -> {
                m.put("type", "minecraft:plain_message");
                m.put("contents", text(p.contents()));
                m.put("width", p.width());
            }
            case ItemDialogBody i -> {
                m.put("type", "minecraft:item");
                m.put("item", Snbt.parse(VItemStack.of(i.item()).toSnbt()));
                if (i.description() != null) {
                    m.put(
                            "description",
                            Map.of(
                                    "contents",
                                    text(i.description().contents()),
                                    "width",
                                    i.description().width()));
                }
                m.put("show_decorations", i.showDecorations());
                m.put("show_tooltip", i.showTooltip());
                m.put("width", i.width());
                m.put("height", i.height());
            }
            default ->
                throw new IllegalArgumentException(
                        "Open Bukkit Layer: unknown dialog body " + b.getClass().getName());
        }
        return m;
    }

    private static Map<String, Object> input(DialogInput in) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", in.key());
        switch (in) {
            case TextDialogInput t -> {
                m.put("type", "minecraft:text");
                m.put("width", t.width());
                m.put("label", text(t.label()));
                m.put("label_visible", t.labelVisible());
                m.put("initial", t.initial());
                m.put("max_length", t.maxLength());
                if (t.multiline() != null) {
                    Map<String, Object> ml = new LinkedHashMap<>();
                    if (t.multiline().maxLines() != null) {
                        ml.put("max_lines", t.multiline().maxLines());
                    }
                    if (t.multiline().height() != null) {
                        ml.put("height", t.multiline().height());
                    }
                    m.put("multiline", ml);
                }
            }
            case BooleanDialogInput t -> {
                m.put("type", "minecraft:boolean");
                m.put("label", text(t.label()));
                m.put("initial", t.initial());
                m.put("on_true", t.onTrue());
                m.put("on_false", t.onFalse());
            }
            case SingleOptionDialogInput t -> {
                m.put("type", "minecraft:single_option");
                m.put("label", text(t.label()));
                m.put("label_visible", t.labelVisible());
                m.put("width", t.width());
                List<Object> options = new ArrayList<>();
                for (var e : t.entries()) {
                    Map<String, Object> o = new LinkedHashMap<>();
                    o.put("id", e.id());
                    if (e.display() != null) {
                        o.put("display", text(e.display()));
                    }
                    o.put("initial", e.initial());
                    options.add(o);
                }
                m.put("options", options);
            }
            case NumberRangeDialogInput t -> {
                m.put("type", "minecraft:number_range");
                m.put("label", text(t.label()));
                m.put("label_format", t.labelFormat());
                m.put("width", t.width());
                m.put("start", t.start());
                m.put("end", t.end());
                if (t.step() != null) {
                    m.put("step", t.step());
                }
                if (t.initial() != null) {
                    m.put("initial", t.initial());
                }
            }
            default ->
                throw new IllegalArgumentException("Open Bukkit Layer: unknown dialog input "
                        + in.getClass().getName());
        }
        return m;
    }

    /** A text component as the SNBT value Vanilla's component codec reads. */
    static Object text(Component c) {
        return plain(GsonComponentSerializer.gson().serializeToTree(c));
    }

    private static Object plain(JsonElement e) {
        if (e.isJsonObject()) {
            Map<String, Object> m = new LinkedHashMap<>();
            e.getAsJsonObject().entrySet().forEach(x -> m.put(x.getKey(), plain(x.getValue())));
            return m;
        }
        if (e.isJsonArray()) {
            List<Object> l = new ArrayList<>();
            e.getAsJsonArray().forEach(x -> l.add(plain(x)));
            return l;
        }
        var p = e.getAsJsonPrimitive();
        if (p.isBoolean()) {
            return p.getAsBoolean();
        }
        if (p.isNumber()) {
            double d = p.getAsDouble();
            return d == Math.rint(d) && Math.abs(d) <= Integer.MAX_VALUE ? (Object) (int) d : (Object) d;
        }
        return p.getAsString();
    }

    // ----- Clicks

    /**
     * The inputs a player sent with a custom click (the action's payload, SNBT), or null when
     * the payload is empty or (in NMS mode) no compound, as Paper's event answers. Only NMS mode
     * has Mojang's classes, so only there the view is Paper's class with its compound tag.
     */
    static DialogResponseView response(String snbt) {
        if (snbt == null || snbt.isEmpty()) {
            return null;
        }
        return NmsMode.running() ? NmsResponse.of(snbt) : new Response(snbt);
    }

    /** The response as Paper's class; loaded in NMS mode only (it links Mojang's classes). */
    private static final class NmsResponse {
        static DialogResponseView of(String snbt) {
            try {
                return PaperDialogResponseView.createUnvalidatedResponse(
                        // a copy: the parser's empty compounds and lists are shared
                        TagParser.parseCompoundFully(snbt).copy());
            } catch (CommandSyntaxException e) {
                return null;
            }
        }

        static DialogResponseView empty() {
            return PaperDialogResponseView.createUnvalidatedResponse(new CompoundTag());
        }
    }

    /** The inputs a player sent with a custom click (the action's payload, SNBT), without NMS mode. */
    record Response(String snbt) implements DialogResponseView {
        private Map<String, Object> values() {
            if (snbt == null || snbt.isEmpty()) {
                return Map.of();
            }
            return Snbt.parse(snbt) instanceof Map<?, ?> m ? castMap(m) : Map.of();
        }

        @SuppressWarnings("unchecked")
        private static Map<String, Object> castMap(Map<?, ?> m) {
            return (Map<String, Object>) m;
        }

        @Override
        public BinaryTagHolder payload() {
            return snbt == null || snbt.isEmpty() ? null : BinaryTagHolder.binaryTagHolder(snbt);
        }

        @Override
        public String getText(String key) {
            return values().get(key) instanceof String s ? s : null;
        }

        @Override
        public Boolean getBoolean(String key) {
            return switch (values().get(key)) {
                case Boolean b -> b;
                case Byte b -> b != 0;
                case null, default -> null;
            };
        }

        @Override
        public Float getFloat(String key) {
            return values().get(key) instanceof Number n ? n.floatValue() : null;
        }
    }

    /**
     * Runs the callback a custom click names (true), or false when the id is none of the
     * registered callbacks'.
     */
    static boolean runCallback(String id, String payload, Audience player) {
        if (!id.startsWith(CALLBACK_PREFIX)) {
            return false;
        }
        UUID key;
        try {
            key = UUID.fromString(id.substring(CALLBACK_PREFIX.length()));
        } catch (IllegalArgumentException e) {
            return true;
        }
        Callback c = CALLBACKS.get(key);
        if (c == null || c.until < System.currentTimeMillis()) {
            CALLBACKS.remove(key);
            return true;
        }
        synchronized (c) {
            if (c.uses[0] != ClickCallback.UNLIMITED_USES && c.uses[0]-- <= 0) {
                CALLBACKS.remove(key);
                return true;
            }
        }
        DialogResponseView response = response(payload);
        c.run.accept(response != null ? response : NmsMode.running() ? NmsResponse.empty() : new Response(""), player);
        return true;
    }
}
