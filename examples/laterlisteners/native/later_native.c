/* SPDX-License-Identifier: GPL-3.0-only
 *
 * A handler before and one after the listeners of examples/laterlisteners
 * (scripts/later-listeners-test.sh): what they do to the drops of a block is in its position, what
 * they do to a death in the count of the first drop.
 */
#include <stdint.h>
#include <stdio.h>
#include <string.h>

#include "soulshale.h"

enum { NOTHING, WRITE_BACK, TAKE_ALL, TAKE_FIRST, FLAG, CANCEL, ADD };
enum { MAX = 64 };

static const SoulHostRoot *root;
static const SoulEvents *events;
static const SoulItems *stacks;
static SoulPluginId self;

static SoulStr str(const char *s) {
    SoulStr out = {(const uint8_t *)s, strlen(s)};
    return out;
}

static void set_items(const SoulItemsOut *out, const SoulItemStack *list, size_t len) {
    SoulItems_ItemStack items = {list, len};
    out->set(out->state, items);
}

static void set_text(const SoulTextOut *out, const char *json) {
    out->set(out->state, str(json), SOUL_TEXT_FORMAT_JSON);
}

static SoulStatus drop(void *user, SoulContext *ctx, SoulEventHeader *header) {
    (void)ctx;
    SoulBlockDropEvent *e = (SoulBlockDropEvent *)header;
    if (e->pos.y < 200) {
        return SOUL_STATUS_OK;
    }
    SoulItemStack list[MAX];
    size_t len = e->drops.len < MAX - 1 ? e->drops.len : MAX - 1;
    memcpy(list, e->drops.ptr, len * sizeof *list);
    switch ((user == NULL ? e->pos.x : e->pos.z) & 15) {
        case WRITE_BACK:
            set_items(e->drops_out, list, len);
            break;
        case TAKE_ALL:
            set_items(e->drops_out, list, 0);
            break;
        case TAKE_FIRST:
            set_items(e->drops_out, list + (len > 0), len - (len > 0));
            break;
        case FLAG:
            for (size_t i = 0; i < e->add.len; i++) {
                if (e->add.ptr[i]) {
                    e->add.ptr[i] = 0;
                    break;
                }
            }
            break;
        case CANCEL:
            header->cancelled = 1;
            break;
        case ADD:
            if (len > 0) {
                list[len] = list[0];
                set_items(e->drops_out, list, len + 1);
            }
            break;
        default:
            break;
    }
    return SOUL_STATUS_OK;
}

/* Every drop of the highest blocks, after the listeners of every priority. */
static SoulStatus last_drop(void *user, SoulContext *ctx, SoulEventHeader *header) {
    (void)user;
    (void)ctx;
    SoulBlockDropEvent *e = (SoulBlockDropEvent *)header;
    if (e->pos.y >= 210) {
        set_items(e->drops_out, NULL, 0);
    }
    return SOUL_STATUS_OK;
}

static void heard(const char *what, SoulStr message, SoulItems_ItemStack drops) {
    char text[512];
    int at = snprintf(text, sizeof text, "%s: %.*s |", what, (int)(message.len < 300 ? message.len : 300),
                      (const char *)message.ptr);
    for (size_t i = 0; i < drops.len && at < 480; i++) {
        uint32_t count = 0;
        stacks->count(self, drops.ptr[i], &count);
        at += snprintf(text + at, sizeof text - (size_t)at, " %u", count);
    }
    root->log(self, SOUL_LOG_LEVEL_INFO, str(text));
}

static SoulStatus death(void *user, SoulContext *ctx, SoulEventHeader *header) {
    (void)ctx;
    static uint32_t act;
    SoulPlayerDeathEvent *e = (SoulPlayerDeathEvent *)header;
    if (user == NULL) {
        act = 0;
        if (e->drops.len > 0) {
            stacks->count(self, e->drops.ptr[0], &act);
        }
        set_text(e->message_out, "{\"text\":\"native\"}");
        if (act == 1) {
            set_items(e->drops_out, e->drops.ptr + 1, e->drops.len - 1);
        } else if (act == 31) {
            e->keep_inventory = 1;
        }
        return SOUL_STATUS_OK;
    }
    heard("death", e->message, e->drops);
    if (act == 1) {
        set_items(e->drops_out, e->drops.ptr, e->drops.len);
    } else if (act == 41) {
        e->keep_inventory = 1;
    }
    return SOUL_STATUS_OK;
}

static SoulStatus join(void *user, SoulContext *ctx, SoulEventHeader *header) {
    (void)ctx;
    SoulPlayerJoinEvent *e = (SoulPlayerJoinEvent *)header;
    SoulItems_ItemStack none = {NULL, 0};
    if (user == NULL) {
        set_text(e->message_out, header->kind == SOUL_EVENT_PLAYER_JOIN ? "{\"text\":\"native\"}" : "");
    } else {
        heard(header->kind == SOUL_EVENT_PLAYER_JOIN ? "join" : "leave", e->message, none);
    }
    return SOUL_STATUS_OK;
}

static SoulStatus load(const SoulHostRoot *host, SoulPluginId plugin) {
    static int after;
    static const struct {
        uint32_t kind;
        SoulEventFn run;
    } HANDLERS[] = {
        {SOUL_EVENT_BLOCK_DROP, drop},
        {SOUL_EVENT_PLAYER_DEATH, death},
        {SOUL_EVENT_PLAYER_JOIN, join},
        {SOUL_EVENT_PLAYER_LEAVE, join},
    };
    root = host;
    self = plugin;
    uint16_t minor = 0;
    events = root->interface(plugin, str(SOUL_EVENTS_NAME), SOUL_EVENTS_MAJOR, 50, &minor);
    stacks = root->interface(plugin, str(SOUL_ITEMS_NAME), SOUL_ITEMS_MAJOR, 0, &minor);
    if (events == NULL || stacks == NULL) {
        return SOUL_STATUS_UNSUPPORTED;
    }
    for (size_t i = 0; i < sizeof HANDLERS / sizeof *HANDLERS; i++) {
        for (int late = 0; late < 2; late++) {
            SoulSubscribeSpec spec = {
                .size = sizeof spec,
                .kind = HANDLERS[i].kind,
                .priority = late ? SOUL_PRIORITY_HIGH : SOUL_PRIORITY_LOW,
                .run = HANDLERS[i].run,
                .user = late ? &after : NULL,
            };
            uint64_t handler;
            SoulStatus status = events->subscribe(plugin, &spec, &handler);
            if (status != SOUL_STATUS_OK) {
                return status;
            }
        }
    }
    SoulSubscribeSpec last = {
        .size = sizeof last, .kind = SOUL_EVENT_BLOCK_DROP, .priority = SOUL_PRIORITY_MONITOR, .run = last_drop};
    uint64_t handler;
    return events->subscribe(plugin, &last, &handler);
}

static SoulStatus lifecycle(SoulContext *ctx) {
    (void)ctx;
    return SOUL_STATUS_OK;
}

const SoulPluginInfo *soulshale_plugin_abi(void) {
    static SoulPluginInfo info;
    info.size = sizeof info;
    info.abi_major = 1;
    info.panic_strategy = SOUL_PANIC_STRATEGY_UNWIND;
    info.sdk_version = str("c");
    info.target = str(SOUL_TARGET);
    info.load = load;
    info.enable = lifecycle;
    info.disable = lifecycle;
    return &info;
}
