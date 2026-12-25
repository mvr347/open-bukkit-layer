/* SPDX-License-Identifier: GPL-3.0-only
 *
 * Asks the server's protection contract, as a native plugin does, and logs the answer
 * (scripts/worldguard-test.sh): /protectionask <key> <action> <x> <y> <z> <player> <target or 0>,
 * in the default world, the UUIDs as 32 hexadecimal digits. It also asks in the middle of the event of
 * each hit by an entity, as if that were the player: event/<x>/<z>, the block the entity stands in.
 */
#include <inttypes.h>
#include <math.h>
#include <stdio.h>
#include <string.h>

#include "soulshale.h"

static const SoulHostRoot *root;
static const SoulWorlds *worlds;
static const SoulServices *services;
static const SoulEntities *entities;
static SoulPluginId self;

static SoulStr str(const char *s) {
    SoulStr out = {(const uint8_t *)s, strlen(s)};
    return out;
}

static SoulStatus execute(void *user, SoulContext *ctx, const SoulCommandInvocation *call, int32_t *result) {
    (void)user;
    (void)ctx;
    char line[256], key[64], player[33], target[33], text[128];
    SoulProtectionQuery query = {.size = sizeof query};
    snprintf(line, sizeof line, "%.*s", (int)call->line.len, (const char *)call->line.ptr);
    if (sscanf(line, "%*s %63s %" SCNu32 " %" SCNd32 " %" SCNd32 " %" SCNd32 " %32s %32s", key, &query.action,
               &query.pos.x, &query.pos.y, &query.pos.z, player, target) != 7 ||
        sscanf(player, "%16" SCNx64 "%16" SCNx64, &query.player.hi, &query.player.lo) != 2) {
        return SOUL_STATUS_ERROR;
    }
    sscanf(target, "%16" SCNx64 "%16" SCNx64, &query.target.hi, &query.target.lo);
    SoulBool allowed = 0;
    SoulStatus status = worlds->find(self, str("minecraft:overworld"), &query.world);
    if (status == SOUL_STATUS_OK) {
        status = services->may(self, &query, &allowed);
    }
    snprintf(text, sizeof text, "bridge %s %d", key, status == SOUL_STATUS_OK ? (int)allowed : -(int)status);
    root->log(self, SOUL_LOG_LEVEL_INFO, str(text));
    *result = 1;
    return SOUL_STATUS_OK;
}

static SoulStatus damaged(void *user, SoulContext *ctx, SoulEventHeader *event) {
    (void)user;
    const SoulEntityDamageEvent *hit = (const SoulEntityDamageEvent *)event;
    SoulLocation at;
    char text[128];
    if ((hit->attacker.hi == 0 && hit->attacker.lo == 0) ||
        entities->location(ctx, hit->entity, &at) != SOUL_STATUS_OK) {
        return SOUL_STATUS_OK;
    }
    SoulProtectionQuery query = {.size = sizeof query,
                                 .action = SOUL_PROTECTION_ACTION_DAMAGE,
                                 .player = hit->attacker,
                                 .world = hit->world,
                                 .pos = {(int32_t)floor(at.pos.x), (int32_t)floor(at.pos.y), (int32_t)floor(at.pos.z)},
                                 .target = hit->entity};
    SoulBool allowed = 0;
    SoulStatus status = services->may(self, &query, &allowed);
    snprintf(text, sizeof text, "bridge event/%d/%d %d", query.pos.x, query.pos.z,
             status == SOUL_STATUS_OK ? (int)allowed : -(int)status);
    root->log(self, SOUL_LOG_LEVEL_INFO, str(text));
    return SOUL_STATUS_OK;
}

static SoulStatus load(const SoulHostRoot *host, SoulPluginId plugin) {
    root = host;
    self = plugin;
    uint16_t minor = 0;
    const SoulCommands *commands = root->interface(plugin, str(SOUL_COMMANDS_NAME), SOUL_COMMANDS_MAJOR, 0, &minor);
    worlds = root->interface(plugin, str(SOUL_WORLDS_NAME), SOUL_WORLDS_MAJOR, 0, &minor);
    services = root->interface(plugin, str(SOUL_SERVICES_NAME), SOUL_SERVICES_MAJOR, 0, &minor);
    entities = root->interface(plugin, str(SOUL_ENTITIES_NAME), SOUL_ENTITIES_MAJOR, 0, &minor);
    const SoulEvents *events = root->interface(plugin, str(SOUL_EVENTS_NAME), SOUL_EVENTS_MAJOR, 0, &minor);
    if (commands == NULL || worlds == NULL || services == NULL || entities == NULL || events == NULL) {
        return SOUL_STATUS_UNSUPPORTED;
    }
    SoulSubscribeSpec hits = {.size = sizeof hits, .kind = SOUL_EVENT_ENTITY_DAMAGE, .run = damaged};
    uint64_t handle = 0;
    SoulStatus status = events->subscribe(plugin, &hits, &handle);
    if (status != SOUL_STATUS_OK) {
        return status;
    }
    SoulCommandNode nodes[2] = {
        {.parent = SOUL_NODE_INDEX_ROOT, .kind = SOUL_NODE_LITERAL, .name = str("protectionask"), .executes = 1},
        {.parent = 0,
         .kind = SOUL_NODE_ARGUMENT,
         .name = str("line"),
         .arg_type = SOUL_ARG_GREEDY_STRING,
         .executes = 1},
    };
    SoulCommandSpec spec = {.size = sizeof spec, .nodes = {nodes, 2}, .execute = execute};
    return commands->add(plugin, &spec);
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
