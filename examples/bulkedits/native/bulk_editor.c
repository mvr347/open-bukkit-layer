/* SPDX-License-Identifier: GPL-3.0-only
 *
 * Changes many blocks at once, as a native world editor does (scripts/bulk-edits-test.sh), in the
 * default world. The UUID is 32 hexadecimal digits, 0 for no player.
 *   /bulkedit <key> <x0> <y0> <z0> <x1> <y1> <z1> <player> <state>
 *       asks may_area for the box and sets the blocks it does not refuse, with the player as source
 *   /bulkask <key> <x0> <y0> <z0> <x1> <y1> <z1> <player> <threads>
 *       compares may_area for the box with may for each of its blocks, on that many threads at once
 */
#include <inttypes.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "soulshale.h"

enum { MAX_THREADS = 16, EDIT = 1, ASK = 2 };

static const SoulHostRoot *root;
static const SoulWorlds *worlds;
static const SoulServices *services;
static const SoulBlocks *blocks;
static SoulPluginId self;

typedef struct {
    char key[64];
    SoulProtectionAreaQuery query;
    size_t volume;
} Question;

static SoulStr str(const char *s) {
    SoulStr out = {(const uint8_t *)s, strlen(s)};
    return out;
}

static void say(const char *text) {
    root->log(self, SOUL_LOG_LEVEL_INFO, str(text));
}

static int bit(const uint64_t *mask, size_t i) {
    return (int)(mask[i / 64] >> (i % 64) & 1);
}

/* May for each block against the mask and the answers for the whole box; counts what differs. */
static void *ask(void *arg) {
    const Question *q = arg;
    size_t words = (q->volume + 63) / 64;
    uint64_t *mask = calloc(words, sizeof *mask);
    char text[256];
    size_t wrong = 0, denied[2] = {0, 0};
    uint32_t open = 0;
    for (int a = 0; a < 2 && mask != NULL; a++) {
        SoulProtectionAreaQuery area = q->query;
        area.action = a == 0 ? SOUL_PROTECTION_ACTION_PLACE : SOUL_PROTECTION_ACTION_BREAK;
        SoulItemsMut_u64 out = {mask, words}, none = {NULL, 0};
        uint32_t whole = 0;
        open = 0;
        wrong += services->may_area(self, &area, out, &whole) != SOUL_STATUS_OK;
        wrong += services->may_area(self, &area, none, &open) != SOUL_STATUS_OK;
        SoulProtectionQuery one = {.size = sizeof one,
                                   .action = area.action,
                                   .player = area.player,
                                   .world = area.world,
                                   .state = SOUL_BLOCK_STATE_NONE};
        size_t i = 0;
        for (one.pos.y = area.area.min.y; one.pos.y <= area.area.max.y; one.pos.y++) {
            for (one.pos.z = area.area.min.z; one.pos.z <= area.area.max.z; one.pos.z++) {
                for (one.pos.x = area.area.min.x; one.pos.x <= area.area.max.x; one.pos.x++, i++) {
                    SoulBool allowed = 0;
                    wrong += services->may(self, &one, &allowed) != SOUL_STATUS_OK || (allowed == 0) != bit(mask, i);
                    denied[a] += !allowed;
                }
            }
        }
        uint32_t right = denied[a] == 0           ? SOUL_PROTECTION_ANSWER_ALLOW
                         : denied[a] == q->volume ? SOUL_PROTECTION_ANSWER_DENY
                                                  : SOUL_PROTECTION_ANSWER_MIXED;
        /* Without a mask the answer may stay open. */
        wrong += whole != right || (open != right && open != SOUL_PROTECTION_ANSWER_MIXED);
    }
    snprintf(text, sizeof text, "asked %s place %zu break %zu open %" PRIu32 " wrong %zu", q->key, denied[0], denied[1],
             open, mask == NULL ? 1 : wrong);
    say(text);
    free(mask);
    return NULL;
}

/* Starts the threads and waits for them, off the server's thread. */
static void *ask_all(void *arg) {
    Question *q = arg;
    pthread_t threads[MAX_THREADS];
    int count = (int)q->query.size, started = 0;
    q->query.size = sizeof q->query;
    while (started < count && pthread_create(&threads[started], NULL, ask, q) == 0) {
        started++;
    }
    for (int i = 0; i < started; i++) {
        pthread_join(threads[i], NULL);
    }
    free(q);
    return NULL;
}

static SoulStatus edit(SoulContext *ctx, Question *q, const char *state) {
    size_t words = (q->volume + 63) / 64;
    uint64_t *mask = calloc(words, sizeof *mask);
    SoulBlockState *states = malloc(q->volume * sizeof *states);
    SoulBlockState set = 0;
    uint32_t answer = 0;
    uint64_t changed = 0;
    char text[160];
    SoulItemsMut_u64 out = {mask, words};
    SoulStatus status = mask == NULL || states == NULL ? SOUL_STATUS_ERROR : blocks->parse_state(self, str(state), &set);
    q->query.action = SOUL_PROTECTION_ACTION_EDIT;
    if (status == SOUL_STATUS_OK) {
        status = services->may_area(self, &q->query, out, &answer);
    }
    if (status == SOUL_STATUS_OK) {
        for (size_t i = 0; i < q->volume; i++) {
            states[i] = bit(mask, i) ? SOUL_BLOCK_STATE_NONE : set;
        }
        SoulItems_BlockState all = {states, q->volume};
        SoulEditSource source = {.size = sizeof source, .player = q->query.player, .label = str("bulk edit")};
        status = blocks->set_box_as(ctx, q->query.world, q->query.area, all,
                                    SOUL_SET_MODE_NO_PHYSICS | SOUL_SET_MODE_SKIP_BLOCK_ENTITY_DROPS, &source, &changed);
    }
    snprintf(text, sizeof text, "edited %s answer %" PRIu32 " changed %" PRIu64 " status %d", q->key, answer, changed,
             (int)status);
    say(text);
    free(mask);
    free(states);
    return status;
}

static SoulStatus execute(void *user, SoulContext *ctx, const SoulCommandInvocation *call, int32_t *result) {
    (void)user;
    char line[256], player[33], last[96];
    SoulWorldHandle world;
    Question *q = calloc(1, sizeof *q);
    if (q == NULL) {
        return SOUL_STATUS_ERROR;
    }
    SoulBlockPos *min = &q->query.area.min, *max = &q->query.area.max;
    snprintf(line, sizeof line, "%.*s", (int)call->line.len, (const char *)call->line.ptr);
    if (sscanf(line, "%*s %63s %" SCNd32 " %" SCNd32 " %" SCNd32 " %" SCNd32 " %" SCNd32 " %" SCNd32 " %32s %95s", q->key,
               &min->x, &min->y, &min->z, &max->x, &max->y, &max->z, player, last) != 9 ||
        worlds->find(self, str("minecraft:overworld"), &world) != SOUL_STATUS_OK) {
        free(q);
        return SOUL_STATUS_ERROR;
    }
    sscanf(player, "%16" SCNx64 "%16" SCNx64, &q->query.player.hi, &q->query.player.lo);
    q->query.size = sizeof q->query;
    q->query.world = world;
    q->volume = (size_t)(max->x - min->x + 1) * (size_t)(max->y - min->y + 1) * (size_t)(max->z - min->z + 1);
    *result = 1;
    if (call->command == EDIT) {
        SoulStatus status = edit(ctx, q, last);
        free(q);
        return status;
    }
    int threads = atoi(last);
    q->query.size = (uint32_t)(threads < 1 ? 1 : threads > MAX_THREADS ? MAX_THREADS : threads);
    pthread_t thread;
    if (pthread_create(&thread, NULL, ask_all, q) != 0) {
        free(q);
        return SOUL_STATUS_ERROR;
    }
    pthread_detach(thread);
    return SOUL_STATUS_OK;
}

static SoulStatus add(const SoulCommands *commands, const char *name, uint32_t command) {
    SoulCommandNode nodes[2] = {
        {.parent = SOUL_NODE_INDEX_ROOT, .kind = SOUL_NODE_LITERAL, .name = str(name), .executes = command},
        {.parent = 0,
         .kind = SOUL_NODE_ARGUMENT,
         .name = str("line"),
         .arg_type = SOUL_ARG_GREEDY_STRING,
         .executes = command},
    };
    SoulCommandSpec spec = {.size = sizeof spec, .nodes = {nodes, 2}, .execute = execute};
    return commands->add(self, &spec);
}

static SoulStatus load(const SoulHostRoot *host, SoulPluginId plugin) {
    root = host;
    self = plugin;
    uint16_t minor = 0;
    const SoulCommands *commands = root->interface(plugin, str(SOUL_COMMANDS_NAME), SOUL_COMMANDS_MAJOR, 0, &minor);
    worlds = root->interface(plugin, str(SOUL_WORLDS_NAME), SOUL_WORLDS_MAJOR, 0, &minor);
    services = root->interface(plugin, str(SOUL_SERVICES_NAME), SOUL_SERVICES_MAJOR, 2, &minor);
    blocks = root->interface(plugin, str(SOUL_BLOCKS_NAME), SOUL_BLOCKS_MAJOR, 20, &minor);
    if (commands == NULL || worlds == NULL || services == NULL || blocks == NULL) {
        return SOUL_STATUS_UNSUPPORTED;
    }
    SoulStatus status = add(commands, "bulkedit", EDIT);
    return status == SOUL_STATUS_OK ? add(commands, "bulkask", ASK) : status;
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
