/* The native plugin of scripts/other-worlds-test.sh: it creates and unloads worlds, one while it is
 * enabled and the others with its commands `nativecreate <name or key>` and `nativeunload <key>`.
 * Java plugins must find them like their own (examples/otherworlds). */
/* SPDX-License-Identifier: GPL-3.0-only */
#include <stdio.h>
#include <string.h>

#include "soulshale.h"

static const SoulHostRoot *root;
static SoulPluginId self;
static const SoulWorlds *worlds;

static SoulStr str(const char *s) {
    SoulStr out = {(const uint8_t *)s, strlen(s)};
    return out;
}

static SoulStatus create(SoulStr name) {
    SoulWorldCreate spec;
    memset(&spec, 0, sizeof spec);
    spec.size = sizeof spec;
    spec.name = name;
    spec.environment = SOUL_ENVIRONMENT_NORMAL;
    spec.generator = str("flat");
    SoulWorldHandle world;
    return worlds->create(self, &spec, &world);
}

static SoulStatus unload(SoulStr key) {
    SoulWorldHandle world;
    SoulStatus status = worlds->find(self, key, &world);
    return status == SOUL_STATUS_OK ? worlds->unload(self, world, 1) : status;
}

/* `user`: NULL creates, anything else unloads. */
static SoulStatus execute(void *user, SoulContext *ctx, const SoulCommandInvocation *call, int32_t *result) {
    (void)ctx;
    SoulStr name = call->line;
    while (name.len > 0 && *name.ptr != ' ') {
        name.ptr++;
        name.len--;
    }
    if (name.len > 0) {
        name.ptr++;
        name.len--;
    }
    SoulStatus status = user == NULL ? create(name) : unload(name);
    char text[256];
    snprintf(text, sizeof text, "%.*s: status %d", (int)call->line.len, (const char *)call->line.ptr, (int)status);
    root->log(self, SOUL_LOG_LEVEL_INFO, str(text));
    *result = 1;
    return SOUL_STATUS_OK;
}

static SoulStatus load(const SoulHostRoot *host, SoulPluginId plugin) {
    static int unloads;
    root = host;
    self = plugin;
    worlds = root->interface(plugin, str(SOUL_WORLDS_NAME), SOUL_WORLDS_MAJOR, 0, NULL);
    const SoulCommands *commands = root->interface(plugin, str(SOUL_COMMANDS_NAME), SOUL_COMMANDS_MAJOR, 0, NULL);
    if (worlds == NULL || commands == NULL) {
        return SOUL_STATUS_UNSUPPORTED;
    }
    const char *const names[] = {"nativecreate", "nativeunload"};
    for (int i = 0; i < 2; i++) {
        SoulCommandNode nodes[2] = {
            {.parent = SOUL_NODE_INDEX_ROOT, .kind = SOUL_NODE_LITERAL, .name = str(names[i])},
            {.parent = 0,
             .kind = SOUL_NODE_ARGUMENT,
             .name = str("world"),
             .arg_type = SOUL_ARG_GREEDY_STRING,
             .executes = 1},
        };
        SoulCommandSpec spec = {
            .size = sizeof spec, .nodes = {nodes, 2}, .execute = execute, .user = i == 0 ? NULL : &unloads};
        SoulStatus status = commands->add(plugin, &spec);
        if (status != SOUL_STATUS_OK) {
            return status;
        }
    }
    return SOUL_STATUS_OK;
}

static SoulStatus enable(SoulContext *ctx) {
    (void)ctx;
    return create(str("maker:atstart"));
}

static SoulStatus disable(SoulContext *ctx) {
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
    info.enable = enable;
    info.disable = disable;
    return &info;
}
