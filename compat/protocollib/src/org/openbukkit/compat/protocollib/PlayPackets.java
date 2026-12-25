// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.protocollib;

import static org.openbukkit.compat.protocollib.Codecs.*;

import com.comphenix.protocol.wrappers.EnumWrappers;
import com.comphenix.protocol.wrappers.Pair;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;

/**
 * The play packets of Minecraft 26.4: the fields of each packet class in declaration order and
 * their wire format (see {@link Codecs}). Fields the layer has no value format for are kept as
 * their bytes; their types still count for ProtocolLib's accessors, as on Paper.
 */
final class PlayPackets {
    private PlayPackets() {}

    private static volatile boolean done;

    static void init() {
        if (!done) {
            build();
        }
    }

    /** Once, before the first look: the packet listeners look on many network threads at once. */
    private static synchronized void build() {
        if (done) {
            return;
        }
        clientbound();
        clientboundMore();
        serverbound();
        serverboundMore();
        PlayPacketsMore.init();
        done = true;
    }

    static void cb(String name, Part... parts) {
        put(true, name, parts);
    }

    static void sb(String name, Part... parts) {
        put(false, name, parts);
    }

    static Slot rawSlot(String type) {
        return slot(type, Kind.RAW, () -> null);
    }

    static Slot intSlot() {
        return slot("int", Kind.INT, 0);
    }

    static Slot boolSlot() {
        return slot("boolean", Kind.BOOLEAN, false);
    }

    static Part kept(String type, Skip skip, byte[] empty) {
        return Codecs.kept(type, Kind.RAW, skip, empty);
    }

    /** A Vanilla int field whose value is sent as id + 1 (0 for none: -1). */
    private static Part varIntPlusOne() {
        return one("int", Kind.INT, () -> 0, (in, v) -> in.varInt() - 1, (out, x, v) -> out.varInt((Integer) x + 1));
    }

    /** A {@code Vec3} as three doubles, optional. */
    private static Part optVec3() {
        return optional("Optional<Vec3>", in -> new Vector(in.f64(), in.f64(), in.f64()), (out, x) -> {
            Vector v = (Vector) x;
            out.f64(v.getX()).f64(v.getY()).f64(v.getZ());
        });
    }

    /** A registry entry by its id, kept as a number ({@code MenuType}, {@code MapId}). */
    private static Part registryId(String type) {
        return one(type, Kind.INT, () -> 0, (in, v) -> in.varInt(), (out, x, v) -> out.varInt((Integer) x));
    }

    // ----- Formats of nested structures, to measure them

    /** {@code PositionMoveRotation}: position, delta movement, yRot, xRot. */
    static final Skip POSITION_MOVE_ROTATION = bytes(8 * 6 + 4 + 4);

    /** {@code LastSeenMessages.Update}: offset, acknowledged bits (20), checksum. */
    static final Skip LAST_SEEN_UPDATE = seq(VARINT, bytes(3), bytes(1));

    /** {@code MessageSignature.Packed}: id + 1, or 0 and the signature. */
    static final Skip PACKED_SIGNATURE = in -> {
        if (in.varInt() == 0) {
            in.skip(256);
        }
    };

    /** {@code NumberFormat}: its type and its value (blank, styled: a style tag, fixed: a component). */
    static final Skip NUMBER_FORMAT = in -> {
        int type = in.varInt();
        if (type == 1 || type == 2) {
            in.nbt();
        }
    };

    /** {@code HashedStack}: present, item, count, hashed components added and removed. */
    static final Skip HASHED_STACK = optional(seq(VARINT, VARINT, list(seq(VARINT, bytes(4))), list(VARINT)));

    /** {@code CommonPlayerSpawnInfo}. */
    static final Skip SPAWN_INFO = seq(
            VARINT, // dimension type
            STRING, // dimension
            VARINT, // game type
            VARINT, // previous game type + 1, 0 for none
            bytes(1), // flat
            optional(seq(STRING, BLOCK_POS)), // last death location
            VARINT, // portal cooldown
            VARINT); // sea level

    /** {@code PositionPath}: its type, then the end position (linear) or the steps and whether they start at once. */
    static final Skip POSITION_PATH = in -> {
        if (in.varInt() == 0) {
            in.skip(24);
        } else {
            list(seq(bytes(24), VARINT)).skip(in);
            in.skip(1);
        }
    };

    /** An equipment list: slot bytes (bit 7: more follow) and stacks. */
    private static Part equipment() {
        return one(
                "List<Pair<EquipmentSlot,ItemStack>>",
                Kind.ITEM_LIST,
                ArrayList::new,
                (in, v) -> {
                    List<Pair<EnumWrappers.ItemSlot, ItemStack>> out = new ArrayList<>();
                    int slot;
                    do {
                        slot = in.u8();
                        out.add(new Pair<>(EnumWrappers.ItemSlot.values()[slot & 0x7f], Items.read(in)));
                    } while ((slot & 0x80) != 0);
                    return out;
                },
                (out, x, v) -> {
                    @SuppressWarnings("unchecked")
                    List<Pair<EnumWrappers.ItemSlot, ItemStack>> list =
                            (List<Pair<EnumWrappers.ItemSlot, ItemStack>>) x;
                    for (int i = 0; i < list.size(); i++) {
                        int slot = list.get(i).getFirst().ordinal();
                        out.u8(i < list.size() - 1 ? slot | 0x80 : slot);
                        Items.write(out, list.get(i).getSecond());
                    }
                });
    }

    private static void clientbound() {
        cb("block_changed_ack", varInt());
        cb("award_stats", kept("Object2IntMap<Stat<?>>", list(seq(VARINT, VARINT, VARINT)), ZERO));
        cb("animate", varInt(), u8Int());
        cb("add_entity", varInt(), uuid(), entityType(), f64(), f64(), f64(), lpVec3(), i8(), i8(), i8(), varInt());
        cb("block_update", blockPos(), blockState());
        cb("block_event", blockPos(), u8Int(), u8Int(), block());
        cb("block_entity_data", blockPos(), kept("BlockEntityType<?>", VARINT, ZERO), kept("CompoundTag", NBT, ZERO));
        cb("block_destruction", varInt(), blockPos(), u8Int());
        cb("chunk_batch_start");
        cb("chunk_batch_finished", varInt());
        cb("change_difficulty", enumVarInt("Difficulty", DIFFICULTIES), bool());
        cb("boss_event", uuid(), rest(new byte[] {1}, rawSlot("ClientboundBossEventPacket$Operation")));
        // The node list comes before the root index on the wire.
        cb("commands", rest(new byte[] {1, 0, 0, 0}, intSlot(), rawSlot("List<ClientboundCommandsPacket$Entry>")));
        cb(
                "command_suggestions",
                varInt(),
                varInt(),
                varInt(),
                kept("List<ClientboundCommandSuggestionsPacket$Entry>", list(seq(STRING, optional(COMPONENT))), ZERO));
        cb("clear_titles", bool());
        cb(
                "chunks_biomes",
                kept("List<ClientboundChunksBiomesPacket$ChunkBiomeData>", list(seq(bytes(8), BYTES)), ZERO));
        cb("container_set_slot", varInt(), varInt(), i16Int(), item());
        cb("container_set_data", varInt(), i16Int(), i16Int());
        cb("container_set_content", varInt(), varInt(), itemList(), item());
        cb("container_close", varInt());
        cb("custom_payload", rest(null, rawSlot("CustomPacketPayload")));
        cb(
                "custom_chat_completions",
                enumVarInt("ClientboundCustomChatCompletionsPacket$Action", "ADD", "REMOVE", "SET"),
                stringList());
        cb("cooldown", identifier(), varInt());
        cb("cookie_request", identifier());
        cb("debug/entity_value", varInt(), rest(null, rawSlot("DebugSubscription$Update<?>")));
        cb("debug/chunk_value", chunkPos(), rest(null, rawSlot("DebugSubscription$Update<?>")));
        cb("debug/block_value", blockPos(), rest(null, rawSlot("DebugSubscription$Update<?>")));
        cb(
                "damage_event",
                varInt(),
                kept("Holder<DamageType>", VARINT, ZERO),
                varIntPlusOne(),
                varIntPlusOne(),
                optVec3());
        cb("disconnect", component());
        cb("delete_chat", kept("MessageSignature$Packed", PACKED_SIGNATURE, new byte[] {1}));
        cb("debug_sample", longArray(), enumVarInt("RemoteDebugSampleType", "TICK_TIME"));
        cb("debug/event", rest(null, rawSlot("DebugSubscription$Event<?>")));
        cb(
                "explode",
                vec3(),
                f32(),
                int32(),
                rest(
                        null,
                        rawSlot("Optional<ParticleOptions>"),
                        rawSlot("Optional<Holder<SoundEvent>>"),
                        rawSlot("WeightedList<ExplosionParticleInfo>")));
        cb(
                "entity_position_sync",
                varInt(),
                kept("PositionPath", POSITION_PATH, new byte[25]),
                f32(),
                f32(),
                f32(),
                bool());
        cb("entity_event", int32(), i8());
        cb("disguised_chat", component(), rest(null, rawSlot("ChatType$Bound")));
        cb("game_rule_values", rest(ZERO, rawSlot("Map<ResourceKey<GameRule<?>>,String>")));
        cb(
                "game_event",
                one(
                        "ClientboundGameEventPacket$Type",
                        Kind.INT,
                        () -> 0,
                        (in, v) -> in.u8(),
                        (out, x, v) -> out.u8((Integer) x)),
                f32());
        cb("forget_level_chunk", chunkPos());
        cb("add_transient_block", blockPos(), blockState());
        cb("initialize_border", f64(), f64(), f64(), f64(), varLong(), varInt(), varInt(), varInt());
        cb("hurt_animation", varInt(), f32());
        cb("mount_screen_open", varInt(), varInt(), int32());
        cb("game_test_highlight_pos", blockPos(), blockPos());
        cb("level_event", int32(), blockPos(), int32(), bool());
        cb(
                "level_chunk_with_light",
                int32(),
                int32(),
                rest(null, rawSlot("ClientboundLevelChunkPacketData"), rawSlot("ClientboundLightUpdatePacketData")));
        cb("keep_alive", i64());
        cb(
                "map_item_data",
                registryId("MapId"),
                i8(),
                bool(),
                rest(
                        new byte[] {0, 0},
                        rawSlot("Optional<List<MapDecoration>>"),
                        rawSlot("Optional<MapItemSavedData$MapPatch>")));
        cb("low_disk_space_warning");
        cb("light_update", varInt(), varInt(), rest(null, rawSlot("ClientboundLightUpdatePacketData")));
        cb("move_minecart_along_track", varInt(), rest(ZERO, rawSlot("List<NewMinecartBehavior$MinecartStep>")));
        cb(
                "merchant_offers",
                varInt(),
                rest(
                        new byte[] {0, 0, 0, 0, 0},
                        rawSlot("MerchantOffers"),
                        intSlot(),
                        intSlot(),
                        boolSlot(),
                        boolSlot()));
        cb("open_screen", varInt(), registryId("MenuType<?>"), component());
        cb("open_book", hand());
        cb("move_vehicle", kept("PositionAndRotation", bytes(32), new byte[32]));
        cb("place_ghost_recipe", varInt(), rest(null, rawSlot("RecipeDisplay")));
        cb("pong_response", i64());
        cb("ping", int32());
        cb("player_combat_enter");
        cb("player_combat_end", varInt());
        cb("player_combat_kill", varInt(), component());
        cb("player_abilities", flags(1, 2, 4, 8), f32(), f32());
        cb("player_info_update", Entries.infoActions(), Entries.infoData());
        cb("player_info_remove", uuidList());
        cb("recipe_book_remove", kept("List<RecipeDisplayId>", list(VARINT), ZERO));
        cb(
                "recipe_book_add",
                rest(new byte[] {0, 0}, rawSlot("List<ClientboundRecipeBookAddPacket$Entry>"), boolSlot()));
        cb("reset_score", string(), optString());
        cb("remove_mob_effect", varInt(), effect());
        cb("remove_entities", intList("IntList"));
        cb("recipe_book_settings", kept("RecipeBookSettings", bytes(8), new byte[8]));
        cb("post_effects", identifierList("List<Identifier>"));
        cb("resource_pack_push", uuid(), string(), string(), bool(), optComponent());
        cb("resource_pack_pop", optional("Optional<UUID>", Wire.In::uuid, (out, x) -> out.uuid((UUID) x)));
        cb("server_data", component(), optional("Optional<byte[]>", in -> in.bytes(in.varInt()), (out, x) -> {
            byte[] b = (byte[]) x;
            out.varInt(b.length).raw(b);
        }));
        cb("select_advancements_tab", optIdentifier());
        cb("section_blocks_update", sectionPos(), sectionChanges());
        cb("rotate_head", varInt(), i8());
    }

    private static void clientboundMore() {
        cb("set_border_size", f64());
        cb("set_border_lerp_size", f64(), f64(), varLong());
        cb("set_border_center", f64(), f64());
        cb("set_border_warning_distance", varInt());
        cb("set_border_warning_delay", varInt());
        cb("set_action_bar_text", component());
        cb("set_chunk_cache_center", varInt(), varInt());
        cb("set_camera", varInt());
        cb(
                "set_display_objective",
                enumVarInt(
                        "DisplaySlot",
                        "LIST",
                        "SIDEBAR",
                        "BELOW_NAME",
                        "TEAM_BLACK",
                        "TEAM_DARK_BLUE",
                        "TEAM_DARK_GREEN",
                        "TEAM_DARK_AQUA",
                        "TEAM_DARK_RED",
                        "TEAM_DARK_PURPLE",
                        "TEAM_GOLD",
                        "TEAM_GRAY",
                        "TEAM_DARK_GRAY",
                        "TEAM_BLUE",
                        "TEAM_GREEN",
                        "TEAM_AQUA",
                        "TEAM_RED",
                        "TEAM_LIGHT_PURPLE",
                        "TEAM_YELLOW",
                        "TEAM_WHITE"),
                string());
        cb("set_default_spawn_position", kept("LevelData$RespawnData", seq(STRING, BLOCK_POS, bytes(8)), null));
        cb("set_cursor_item", item());
        cb("set_chunk_cache_radius", varInt());
        cb("set_equipment", varInt(), equipment(), absent("boolean", Kind.BOOLEAN, () -> false));
        cb("set_entity_motion", varInt(), lpVec3());
        cb("set_entity_link", int32(), int32());
        cb("set_entity_data", varInt(), Entries.dataValues());
        cb("set_held_slot", varInt());
        cb("set_health", f32(), varInt(), f32());
        // Progress, then level and total on the wire; the class has progress, total, level.
        cb(
                "set_experience",
                f32(),
                part(
                        new Slot[] {intSlot(), intSlot()},
                        (in, v, at) -> {
                            v[at + 1] = in.varInt();
                            v[at] = in.varInt();
                        },
                        (out, v, at) -> out.varInt((Integer) v[at + 1]).varInt((Integer) v[at])));
        cb(
                "set_score",
                string(),
                string(),
                varInt(),
                optComponent(),
                kept("Optional<NumberFormat>", optional(NUMBER_FORMAT), ZERO));
        cb("set_player_inventory", varInt(), item());
        cb("set_passengers", varInt(), intArray());
        cb("set_title_text", component());
        cb("set_time", i64(), rest(ZERO, rawSlot("Map<Holder<WorldClock>,ClockNetworkState>")));
        cb("set_subtitle_text", component());
        cb("set_simulation_distance", varInt());
        cb("start_configuration");
        cb("sound", sound(), soundSource(), int32(), int32(), int32(), f32(), f32(), i64());
        cb("sound_entity", sound(), soundSource(), varInt(), f32(), f32(), i64());
        cb("set_titles_animation", int32(), int32(), int32());
        cb("system_chat", component(), bool());
        cb("store_cookie", identifier(), byteArray());
        cb("take_item_entity", varInt(), varInt(), varInt());
        cb("tag_query", varInt(), kept("CompoundTag", NBT, ZERO));
        cb("tab_list", component(), component());
        cb("ticking_step", varInt());
        cb("ticking_state", f32(), bool());
        cb(
                "update_recipes",
                rest(
                        new byte[] {0, 0},
                        rawSlot("Map<ResourceKey<RecipePropertySet>,RecipePropertySet>"),
                        rawSlot("SelectableRecipe$SingleInputSet<StonecutterRecipe>")));
        cb("update_mob_effect", varInt(), effect(), varInt(), varInt(), i8());
        cb(
                "update_attributes",
                varInt(),
                kept(
                        "List<ClientboundUpdateAttributesPacket$AttributeSnapshot>",
                        list(seq(VARINT, bytes(8), list(seq(STRING, bytes(8), VARINT)))),
                        ZERO));
        cb(
                "update_advancements",
                bool(),
                rest(
                        new byte[] {0, 0, 0, 0},
                        rawSlot("List<ClientboundUpdateAdvancementsPacket$PositionedAdvancement>"),
                        rawSlot("Set<Identifier>"),
                        rawSlot("Map<Identifier,AdvancementProgress>"),
                        boolSlot()));
        cb("server_links", rest(ZERO, rawSlot("List<ServerLinks$UntrustedEntry>")));
        cb("custom_report_details", rest(ZERO, rawSlot("Map<String,String>")));
        cb("projectile_power", varInt(), f64());
        cb(
                "update_tags",
                rest(ZERO, rawSlot("Map<ResourceKey<?extendsRegistry<?>>,TagNetworkSerialization$NetworkPayload>")));
        cb("show_dialog", rest(null, rawSlot("Holder<Dialog>")));
        cb("clear_dialog");
        cb("waypoint", rest(null, rawSlot("ClientboundTrackedWaypointPacket$Operation"), rawSlot("TrackedWaypoint")));
    }

    private static void serverbound() {
        sb("chat_ack", varInt());
        sb("change_game_mode", enumVarInt("GameType", GAME_TYPES));
        sb(
                "chat_command_signed",
                string(),
                instant(),
                i64(),
                kept("ArgumentSignatures", list(seq(STRING, bytes(256))), ZERO),
                kept("LastSeenMessages$Update", LAST_SEEN_UPDATE, new byte[5]));
        sb("chat_command", string());
        sb("block_entity_tag_query", varInt(), blockPos());
        sb("attack", varInt());
        sb("change_difficulty", enumVarInt("Difficulty", DIFFICULTIES));
        sb("bundle_item_selected", varInt(), varInt());
        sb("client_tick_end");
        sb("configuration_acknowledged");
        sb("command_suggestion", varInt(), string());
        sb(
                "chat_session_update",
                one(
                        "RemoteChatSession$Data",
                        Kind.CHAT_SESSION,
                        () -> null,
                        (in, v) -> chatSession(in),
                        (out, x, v) ->
                                out.raw(((com.comphenix.protocol.wrappers.WrappedRemoteChatSessionData) x).bytes())));
        sb(
                "chat",
                string(),
                instant(),
                i64(),
                kept("Optional<MessageSignature>", optional(bytes(256)), ZERO),
                kept("LastSeenMessages$Update", LAST_SEEN_UPDATE, new byte[5]));
        sb(
                "client_command",
                enumVarInt(
                        "ServerboundClientCommandPacket$Action",
                        "PERFORM_RESPAWN",
                        "REQUEST_STATS",
                        "REQUEST_GAMERULE_VALUES"));
        sb("chunk_batch_received", f32());
        sb("set_carried_item", i16Int());
        sb(
                "set_beacon",
                kept("Optional<Holder<MobEffect>>", optional(VARINT), ZERO),
                kept("Optional<Holder<MobEffect>>", optional(VARINT), ZERO));
        sb("set_command_minecart", varInt(), string(), bool());
        sb(
                "resource_pack",
                uuid(),
                enumVarInt(
                        "ServerboundResourcePackPacket$Action",
                        "SUCCESSFULLY_LOADED",
                        "DECLINED",
                        "FAILED_DOWNLOAD",
                        "ACCEPTED",
                        "DOWNLOADED",
                        "INVALID_URL",
                        "FAILED_RELOAD",
                        "DISCARDED"));
        sb("rename_item", string());
        sb("select_trade", varInt());
        sb("teleport_to_entity", uuid());
        sb(
                "set_creative_mode_slot",
                i16(),
                one(
                        "ItemStack",
                        Kind.ITEM,
                        ItemStack::empty,
                        (in, v) -> Items.readUntrusted(in),
                        (out, x, v) -> Items.writeUntrusted(out, x)));
        sb("custom_payload", rest(null, rawSlot("CustomPacketPayload")));
        sb(
                "cookie_response",
                identifier(),
                one(
                        "byte[]",
                        Kind.BYTE_ARRAY,
                        () -> null,
                        (in, v) -> in.bool() ? in.bytes(in.varInt()) : null,
                        (out, x, v) -> {
                            out.bool(x != null);
                            if (x != null) {
                                byte[] b = (byte[]) x;
                                out.varInt(b.length).raw(b);
                            }
                        }));
        sb(
                "edit_book",
                varInt(),
                stringList(),
                optional("Optional<String>", Wire.In::string, (out, x) -> out.string((String) x)));
        sb("debug_subscription_request", rest(ZERO, rawSlot("Set<DebugSubscription<?>>")));
        sb(
                "container_click",
                varInt(),
                varInt(),
                i16(),
                i8(),
                enumVarInt(
                        "ContainerInput",
                        "PICKUP",
                        "QUICK_MOVE",
                        "SWAP",
                        "CLONE",
                        "THROW",
                        "QUICK_CRAFT",
                        "PICKUP_ALL"),
                kept("Int2ObjectMap<HashedStack>", list(seq(bytes(2), HASHED_STACK)), ZERO),
                kept("HashedStack", HASHED_STACK, ZERO));
        sb("container_button_click", varInt(), varInt());
        sb("container_slot_state_changed", varInt(), varInt(), bool());
        sb("container_close", varInt());
    }

    /** A {@code move_player_*} packet: x, y, z, yRot, xRot, onGround, horizontalCollision, hasPos, hasRot. */
    private static Part[] move(boolean pos, boolean rot) {
        List<Part> parts = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            parts.add(pos ? f64() : absent("double", Kind.DOUBLE, () -> 0.0));
        }
        for (int i = 0; i < 2; i++) {
            parts.add(rot ? f32() : absent("float", Kind.FLOAT, () -> 0f));
        }
        parts.add(flags(1, 2));
        parts.add(absent("boolean", Kind.BOOLEAN, () -> pos));
        parts.add(absent("boolean", Kind.BOOLEAN, () -> rot));
        return parts.toArray(Part[]::new);
    }

    private static void serverboundMore() {
        sb("move_player_pos", move(true, false));
        sb("move_player_pos_rot", move(true, true));
        sb("move_player_rot", move(false, true));
        sb("move_player_status_only", move(false, false));
        sb("lock_difficulty", bool());
        sb("interact", varInt(), hand(), lpVec3(), bool());
        sb("entity_tag_query", varInt(), varInt());
        sb("keep_alive", i64());
        sb("jigsaw_generate", blockPos(), varInt(), bool());
        sb("ping_request", i64());
        sb("pick_item_from_entity", varInt(), bool());
        sb("player_abilities", flags(2));
        sb("place_recipe", varInt(), registryId("RecipeDisplayId"), bool());
        sb("move_vehicle", kept("PositionAndRotation", bytes(32), new byte[32]), bool());
        sb("pick_item_from_block", blockPos(), bool());
        sb("paddle_boat", bool(), bool());
        sb("pong", int32());
        sb("recipe_book_seen_recipe", registryId("RecipeDisplayId"));
        sb(
                "recipe_book_change_settings",
                enumVarInt("RecipeBookType", "CRAFTING", "FURNACE", "BLAST_FURNACE", "SMOKER"),
                bool(),
                bool());
        sb(
                "player_command",
                varInt(),
                enumVarInt(
                        "ServerboundPlayerCommandPacket$Action",
                        "STOP_SLEEPING",
                        "START_SPRINTING",
                        "STOP_SPRINTING",
                        "START_RIDING_JUMP",
                        "STOP_RIDING_JUMP",
                        "OPEN_INVENTORY",
                        "START_FALL_FLYING"),
                varInt());
        sb("player_loaded");
        sb("player_input", kept("Input", bytes(1), ZERO));
        sb("use_item", hand(), varInt(), f32(), f32(), absent("long", Kind.LONG, System::currentTimeMillis));
        sb("use_item_on", hand(), blockHit(), varInt(), absent("long", Kind.LONG, System::currentTimeMillis));
        sb("seen_advancements", seenAdvancements());
        sb("set_test_block", blockPos(), enumVarInt("TestBlockMode", "START", "LOG", "FAIL", "ACCEPT"), string());
    }

    /** The action and, when it opened a tab, the tab. */
    private static Part seenAdvancements() {
        String[] actions = {"OPENED_TAB", "CLOSED_SCREEN"};
        return part(
                new Slot[] {
                    enumSlot("ServerboundSeenAdvancementsPacket$Action", actions),
                    slot("Identifier", Kind.KEY, () -> null)
                },
                (in, v, at) -> {
                    v[at] = constant("ServerboundSeenAdvancementsPacket$Action", actions, in.varInt());
                    v[at + 1] = ((Constant) v[at]).id() == 0
                            ? com.comphenix.protocol.wrappers.MinecraftKey.fromHandle(in.string())
                            : null;
                },
                (out, v, at) -> {
                    int action = ((Constant) v[at]).id();
                    out.varInt(action);
                    if (action == 0) {
                        out.string(key(v[at + 1]));
                    }
                });
    }
}
