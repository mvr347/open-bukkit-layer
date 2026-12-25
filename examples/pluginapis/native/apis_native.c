/* The native plugin of scripts/plugin-apis-test.sh: it calls the functions of the Java plugin
 * ApisShop (`apisshop`), from the main thread, from a thread of its own and with a later answer,
 * and Java plugins call it. Requests and answers pass through as they are. */
/* SPDX-License-Identifier: GPL-3.0-only */
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "soulshale.h"

static const SoulHostRoot *root;
static SoulPluginId self;
static const SoulInterop *interop;
static const SoulEvents *events;

/* The functions this plugin offers; the first ones call the shop's function of that name. */
enum { PRICE, GIVE_MONEY, BOOM, COUNT, ECHO, THREAD, LATER, PUBLISH, FUNCTIONS };
static const char *const names[FUNCTIONS] = {"price", "give_money", "boom", "count", "echo", "thread", "later", "publish"};

/* A request that is kept for a thread. */
struct Kept {
    size_t len;
    uint8_t bytes[];
};

static SoulStr str(const char *s) {
    SoulStr out = {(const uint8_t *)s, strlen(s)};
    return out;
}

static void say(const char *what, SoulStatus status, size_t len) {
    char line[128];
    snprintf(line, sizeof line, "%s: status %d, %zu bytes", what, (int)status, len);
    root->log(self, SOUL_LOG_LEVEL_INFO, str(line));
}

static SoulStatus shop(SoulContext *ctx, const char *function, SoulBytes data, const SoulByteSink *answer) {
    uint64_t number = 0;
    SoulStatus status = interop->find(self, str("apisshop"), 1, 0, str(function), &number);
    if (status != SOUL_STATUS_OK) {
        return status;
    }
    SoulCallRequest request = {sizeof request, 0, number, data, 0};
    return interop->call(self, ctx, &request, answer);
}

static void count(void *state, SoulBytes bytes) { *(size_t *)state += bytes.len; }

static void *thread(void *user) {
    struct Kept *kept = user;
    size_t len = 0;
    SoulByteSink sink = {sizeof sink, &len, count};
    SoulBytes data = {kept->bytes, kept->len};
    SoulStatus status = shop(NULL, "price", data, &sink);
    say("thread", status, len);
    free(kept);
    return NULL;
}

static SoulStatus on_reply(void *user, SoulContext *ctx, const SoulCallReply *reply) {
    (void)user;
    (void)ctx;
    say("later", reply->status, reply->data.len);
    return SOUL_STATUS_OK;
}

static SoulStatus run(void *user, SoulContext *ctx, const SoulFunctionCall *call, const SoulByteSink *answer) {
    (void)user;
    const SoulBytes none = {(const uint8_t *)"\xa0", 1};
    switch (call->function) {
    case ECHO:
        answer->write(answer->state, call->data);
        return SOUL_STATUS_OK;
    case THREAD: {
        struct Kept *kept = malloc(sizeof *kept + call->data.len);
        pthread_t id;
        if (kept == NULL) {
            return SOUL_STATUS_ERROR;
        }
        kept->len = call->data.len;
        memcpy(kept->bytes, call->data.ptr, call->data.len);
        if (pthread_create(&id, NULL, thread, kept) != 0) {
            free(kept);
            return SOUL_STATUS_ERROR;
        }
        pthread_detach(id);
        answer->write(answer->state, none);
        return SOUL_STATUS_OK;
    }
    case LATER: {
        uint64_t number = 0;
        SoulStatus status = interop->find(self, str("apisshop"), 1, 0, str("slow"), &number);
        if (status != SOUL_STATUS_OK) {
            return status;
        }
        SoulCallRequest request = {sizeof request, 0, number, call->data, 0};
        SoulReplySpec reply;
        memset(&reply, 0, sizeof reply);
        reply.size = sizeof reply;
        reply.owner.kind = SOUL_OWNER_GLOBAL;
        reply.run = on_reply;
        answer->write(answer->state, none);
        return interop->call_later(self, &request, &reply, &number);
    }
    case PUBLISH: {
        uint32_t kind = 0;
        SoulBool cancelled = 0;
        SoulStatus status = events->kind_of(self, str("apis-native:sold"), &kind);
        if (status == SOUL_STATUS_OK) {
            status = events->publish(self, ctx, 0, kind, call->data, &cancelled);
        }
        /* {"cancelled": true or false} */
        uint8_t map[] = "\xa1\x69" "cancelled" "\xf4";
        map[11] = cancelled ? 0xf5 : 0xf4;
        SoulBytes out = {map, 12};
        answer->write(answer->state, out);
        return status;
    }
    default: {
        SoulStatus status = shop(ctx, names[call->function], call->data, answer);
        if (status != SOUL_STATUS_OK) {
            char text[512];
            SoulStrBuf buf = {(uint8_t *)text, sizeof text, 0};
            if (root->last_error(&buf) == SOUL_STATUS_OK) {
                SoulBytes out = {(const uint8_t *)text, buf.len};
                answer->write(answer->state, out);
            }
        }
        return status;
    }
    }
}

static SoulStatus on_sold(void *user, SoulContext *ctx, SoulEventHeader *header) {
    (void)user;
    (void)ctx;
    const SoulCustomEvent *event = (const SoulCustomEvent *)header;
    say("heard apisshop:sold", SOUL_STATUS_OK, event->data.len);
    return SOUL_STATUS_OK;
}

static SoulStatus load(const SoulHostRoot *host, SoulPluginId plugin) {
    root = host;
    self = plugin;
    interop = root->interface(plugin, str(SOUL_INTEROP_NAME), SOUL_INTEROP_MAJOR, 0, NULL);
    events = root->interface(plugin, str(SOUL_EVENTS_NAME), SOUL_EVENTS_MAJOR, 65, NULL);
    if (interop == NULL || events == NULL) {
        return SOUL_STATUS_UNSUPPORTED;
    }
    SoulFunctionSpec functions[FUNCTIONS];
    memset(functions, 0, sizeof functions);
    for (int i = 0; i < FUNCTIONS; i++) {
        functions[i].size = sizeof functions[i];
        functions[i].access = SOUL_FUNCTION_ACCESS_RESTRICTED;
        functions[i].flags = SOUL_FUNCTION_FLAG_NESTED;
        functions[i].name = str(names[i]);
    }
    SoulApiSpec api;
    memset(&api, 0, sizeof api);
    api.size = sizeof api;
    api.name = str("apis-native");
    api.major = 1;
    api.later = SOUL_OWNER_GLOBAL;
    api.functions.ptr = functions;
    api.functions.len = FUNCTIONS;
    api.run = run;
    uint64_t handle = 0;
    SoulStatus status = interop->offer(plugin, &api, &handle);
    if (status != SOUL_STATUS_OK) {
        return status;
    }
    uint32_t kind = 0;
    status = events->kind_of(plugin, str("apisshop:sold"), &kind);
    if (status != SOUL_STATUS_OK) {
        return status;
    }
    SoulSubscribeSpec spec;
    memset(&spec, 0, sizeof spec);
    spec.size = sizeof spec;
    spec.kind = kind;
    spec.flags = SOUL_SUBSCRIBE_FLAG_GENUINE | SOUL_SUBSCRIBE_FLAG_NESTED;
    spec.run = on_sold;
    return events->subscribe(plugin, &spec, &handle);
}

static SoulStatus lifecycle(SoulContext *ctx) {
    (void)ctx;
    return SOUL_STATUS_OK;
}

__attribute__((visibility("default"))) const SoulPluginInfo *soulshale_plugin_abi(void) {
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
