/* SPDX-License-Identifier: GPL-3.0-only
 *
 * Takes the names of the server commands the Java layer runs itself and logs every line it gets
 * (scripts/server-commands-test.sh).
 */
#include <stdio.h>
#include <string.h>

#include "soulshale.h"

static const char *const NAMES[] = {
    "tick",      "datapack",        "setworldspawn",  "waypoint", "execute", "spectate",
    "whitelist", "defaultgamemode", "setidletimeout", "reload",   "stop",    "soulshale",
};

static const SoulHostRoot *root;
static SoulPluginId self;

static SoulStr str(const char *s) {
    SoulStr out = {(const uint8_t *)s, strlen(s)};
    return out;
}

static SoulStatus execute(void *user, SoulContext *ctx, const SoulCommandInvocation *call, int32_t *result) {
    (void)user;
    (void)ctx;
    char text[256];
    snprintf(text, sizeof text, "taken: %.*s", (int)call->line.len, (const char *)call->line.ptr);
    root->log(self, SOUL_LOG_LEVEL_INFO, str(text));
    *result = 1;
    return SOUL_STATUS_OK;
}

static SoulStatus load(const SoulHostRoot *host, SoulPluginId plugin) {
    root = host;
    self = plugin;
    uint16_t minor = 0;
    const SoulCommands *commands = root->interface(plugin, str(SOUL_COMMANDS_NAME), SOUL_COMMANDS_MAJOR, 0, &minor);
    if (commands == NULL) {
        return SOUL_STATUS_UNSUPPORTED;
    }
    for (size_t i = 0; i < sizeof NAMES / sizeof *NAMES; i++) {
        SoulCommandNode nodes[2] = {
            {.parent = SOUL_NODE_INDEX_ROOT, .kind = SOUL_NODE_LITERAL, .name = str(NAMES[i]), .executes = 1},
            {.parent = 0,
             .kind = SOUL_NODE_ARGUMENT,
             .name = str("line"),
             .arg_type = SOUL_ARG_GREEDY_STRING,
             .executes = 1},
        };
        SoulCommandSpec spec = {.size = sizeof spec, .nodes = {nodes, 2}, .execute = execute};
        SoulStatus status = commands->add(plugin, &spec);
        if (status != SOUL_STATUS_OK) {
            return status;
        }
    }
    return SOUL_STATUS_OK;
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
