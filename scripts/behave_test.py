# SPDX-License-Identifier: Apache-2.0
"""Behaviour comparison: what the Bukkit/Paper API delivers on Soulshale against real Paper (the
build of nms/paper.txt). When a server does not start, its bots do not join, it stops or leaves a
command unanswered, all servers stop at once and the run fails (exit 1) without a comparison: it
names the command, how far each side came, and Paper's thread dump is in its server.log.

Started by scripts/behave-test.sh. A Paper and a Soulshale server (profile paper) run side by side,
each with the measurement plugin OpenBukkitBehave (examples/behave) and two bots. Phases:

1. Scenarios (scripts/behave_scenarios.py): from the same reset state, bot actions and API calls;
   recorded are every event (type, order, getter values, cancel state), what mutation policies
   (cancel, setters, random calls inside handlers) changed, the state of the test area after it and
   the chat the bots got.
2. API battery: every query of every test object, then every mutation followed by the matching
   queries (the state after it).
3. Seeded random calls: --seeds seeds of --calls calls each on the main thread (the test area reset
   every 25 calls), and one seed of asynchronous queries; the same seed makes the same calls on both
   servers, so every difference can be run again (--only-fuzz <seed>).

Every answer of the plugin ("bh" steps) is compared, setup commands as well. An answer that is an error
of the plugin itself (unknown method, no such entity) fails the run on either server, also when both
have it; the report counts the answers IGNORE_CALLS leaves out.

In every phase a listener of each synchronous event (Probe.java) reads the event's entities, blocks,
worlds, inventories and chunks and writes them back without effect, as plugins do; the calls only one
server rejects are compared (keys "probe <event> <call> <exception>: <message>"). After the run, the
log guard (scripts/thread_guard.py) takes the calls rejected for their owner and the listeners that
threw from Soulshale's log that Paper's log has not (keys "log owner ...", "log phase ..." and "log listener ...").
The report lists which event classes the run fired on either server.

Everything is compared and written to <out>/report.md and report.json, grouped by API area and
sorted by how many differences each has. Known differences that are not bugs (timing, entity
numbering, the world generator) are listed in IGNORE with the reason.
"""

import argparse
import collections
import difflib
import fnmatch
import json
import os
import re
import shutil
import signal
import sys
import threading
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import behave_scenarios as bs  # noqa: E402
import hand_items  # noqa: E402
from snbt import PAPER_KEYS, parse_snbt  # noqa: E402
import scenario_test as st  # noqa: E402
import thread_guard  # noqa: E402

# Event getters and API calls whose values differ by nature, not by behaviour: {pattern: reason}.
IGNORE_FIELDS = {
    r"\.(getTimestamp|getTimeStamp|getStartTime|getTicksLived|getEntityId)$": "timing or numbering",
    r"^ItemSpawnEvent\.getLocation$": "items drop at random offsets",
    r"Event\.getDeathSoundPitch$": "random per death (Vanilla's voice pitch)",
}
# Fields that depend on where a new player lands (a random spot around the spawn) in the start-up recording.
IGNORE_STARTUP = r"\.(getSpawnLocation|getLocation|getFrom|getTo|getRespawnLocation|getCriterion|getAdvancement)$"
# Events whose order among themselves is a hash order on Paper: compared as a set.
# Calls whose list answer is in a hash order on Paper: compared as a set.
UNORDERED_CALLS = r"\.(getTileEntities)\("
UNORDERED = {"PlayerAdvancementCriterionGrantEvent", "PlayerAdvancementDoneEvent", "PlayerRecipeDiscoverEvent"}
IGNORE_CALLS = {
    r"\.(getTicksLived|getEntityId|getUniqueId|getPing|getLastLogin|getLastSeen|getFirstPlayed|getLastPlayed|getLastFilled)\(": "timing or numbering",
    r"\.(getSoundPitch)\(": "random per call (Vanilla's voice pitch)",
    r"^(?!player)\w+\.(getScoreboardEntryName|teamDisplayName)\(": "the entity's random UUID",
    r"\.(getInhabitedTime|getWardenTimeSinceLastWarning)\(": "ticks since the server start",
    r"^itemStack\.hashCode\(": "the hash of the implementation's item meta",
    r"^item\.(getYaw|getLocation|getFacing)\(": "random per spawn (Vanilla's item entity yaw)",
    r"^(pig|villager|zombie)\.isLeftHanded\(": "random per spawn (Vanilla's left-handed mobs)",
    r"^world\.findLightningTarget\(": "random per call (Vanilla picks one of the living entities near the spot)",
    r"^player[AB]\.getDiscoveredRecipes\(": "recipes the inventory criteria unlock for items set and cleared within a "
                                            "tick: Paper answered both ways between runs (timing)",
    r"^player[AB]\.getDeathScreenScore\(": "Paper keeps the player object through a respawn and with it the score (Vanilla's "
                                            "restoreFrom starts it over without keepInventory)",
    r"^floor\.getBreakSpeed\(": "whether the bot stands on the ground right after the reset's teleport (off the ground a "
                                 "fifth): its client's packets decide, Paper answered both ways between runs",
    r"^pig\.getPossibleExperienceReward\(": "random per call (Vanilla's animal experience)",
    r"^pig\.(getSoundVariant|getAmbientSound|getHurtSound|getDeathSound)\(": "random per spawn (Vanilla's pig sound variant)",
    r"^pluginManager\.\w*(Permission|Perm)\w*\(|\.(addAttachment|recalculatePermissions)\(": "Paper's permission bookkeeping fails in itself (StackOverflowError, NullPointerException)",
    r"\.pointers\(\)": "Adventure's implementation class",
    r"^server\.(getTPS|getAverageTickTime|getTickTimes|getCurrentTick|getVersion|getBukkitVersion|getMinecraftVersion|getName|getUsedMemory|getIdleTimeout|getPluginsFolder|getWorldContainer|getUpdateFolder|getUpdateFolderFile|getServerIcon|getVersionMessage|getMaxMemory|getOfflinePlayers|getOnlineMode|getServerTickManager|getPort|getIp)\(": "the server itself",
    r"\.(getFullTime|getGameTime|getTime|getSeed|getPlayerTime|getPlayerTimeOffset)\(": "world time and seed",
    r"\.(getStatistic)\(": "statistics count from the server start",
    r"\.(isInDaylight)\(": "random per call (Vanilla's sun burn chance)",
    r"^villager\.(getReputations|rayTraceEntities)\(": "the battery converted the villager (zombify) before: Paper answers from the removed entity's stale state",
    r"^player[AB]\.getBodyYaw\(": "the body follows the bot's last moves and arm swings before the battery, tick by "
                                "tick (timing): Paper answered -50 and -34.5 for the same player between runs",
    r"^player[AB]\.getOrigin\(": "where the player first joined: a random spot of the generated world's spawn area",
    r"^player[AB]\.getSent(Chunks|ChunkKeys)\(": "the chunk ring follows the player's last tracked position (timing)",
    r"\.(getChunkSnapshot|getChunksTasks|getLoadedChunks|getChunkCount|getEntityCount|getTileEntityCount|getTickableTileEntityCount|getPlayerCount|getEntities|getLivingEntities|getPluginChunkTickets|getEntitiesByClass|getForceLoadedChunks)\(": "chunks and entities outside the test area",
}

# Known differences that are not gaps of Soulshale: randomness of Vanilla, artefacts of the bots
# and of the harness, faults of Paper. Their events are left out of both recordings before the
# comparison; where the left-out events differ the scenario gets a "known" entry with the reason,
# which is not counted.
RANDOM_DROPS = {"death", "death-keep", "break-survival", "break-survival-exp", "drop"}
PICKUP_CHAIN = {"PlayerPickupItemEvent", "EntityPickupItemEvent", "PlayerInventorySlotChangeEvent",
                "EntityEquipmentChangedEvent"}


def _block_y(v):
    m = re.search(r"@-?\d+,(-?\d+),", v or "")
    return int(m.group(1)) if m else None


def _handed_out(e):
    """Whether an item spawned where the listeners of the scenarios drop theirs."""
    return (e.get("f", {}).get("getLocation") or "").startswith("loc:world,4.5,201.0,-3.5,")


def _pickup_chain(events):
    """The pickups of drops and what they change (slot, equipment, the PICKUP statistic)."""
    out, chain = [], False
    for e in events:
        ev, f = e.get("ev"), e.get("f", {})
        if ev in UNORDERED:
            out.append(False)
            continue
        if ev == "PlayerAttemptPickupItemEvent":
            chain = True
        elif not chain or not (ev in PICKUP_CHAIN or (ev == "EntityRemoveEvent" and f.get("getCause") == "PICKUP")
                               or (ev == "PlayerStatisticIncrementEvent" and f.get("getStatistic") == "PICKUP")):
            chain = False
        out.append(chain)
    return out


KNOWN_EVENTS = [
    (r"", lambda e: e.get("ev") == "PlayerFailMoveEvent" and e.get("f", {}).get("getFailReason") == "MOVED_TOO_QUICKLY"
     and e["f"].get("getFrom") == e["f"].get("getTo"),
     "Paper refuses a bot's first move after its join (MOVED_TOO_QUICKLY with from = to) when the move comes before the "
     "connection's first tick, which sets the place moves are measured from: chance of the join"),
    (r"", lambda e: e.get("ev") in ("BlockFromToEvent", "FluidLevelChangeEvent")
     and (_block_y(e.get("f", {}).get("getBlock")) or 199) < 199,
     "the water of the fluid scenario that left the test platform falls on outside the reset area, in the "
     "harness's timing"),
    (r"", lambda e: e.get("ev") == "EntityLandEvent" and e.get("f", {}).get("getEntityType") in ("DROPPED_ITEM", "ITEM",
                                                                                                "EXPERIENCE_ORB"),
     "dropped items and orbs fly off with Vanilla's random motion: where and when they land is random"),
    (r"^spawn-api$", lambda e: e.get("ev") == "EntityTargetLivingEntityEvent",
     "a new mob's target goal looks for a target at Vanilla's random interval (1 in 10 ticks)"),
    (r"^spawn-api$", lambda e: e.get("ev") in ("EntityDamageByEntityEvent", "EntityKnockbackByEntityEvent",
                                               "EntityKnockbackByEntityEvent(paper)")
     and "entity:ZOMBIE" in (e.get("f", {}).get("getDamager"), e.get("f", {}).get("getSourceEntity"),
                             e.get("f", {}).get("getHitBy")),
     "one zombie in 20 is a baby (Vanilla's random): only that one is fast enough to hit the villager in the scenario"),
    (r"^break-survival-exp$", lambda e: e.get("ev") in ("PlayerPickupExperienceEvent", "PlayerExpCooldownChangeEvent",
                                                        "PlayerExpChangeEvent", "PlayerLevelChangeEvent")
     or e.get("ev") == "EntityRemoveEvent" and e.get("f", {}).get("getEntityType") == "EXPERIENCE_ORB",
     "the orbs fly off with Vanilla's random motion: which one the bot picks up first is random"),
    (r"^break-survival-exp$", lambda e: e.get("ev") == "EntityTargetLivingEntityEvent"
     and e.get("f", {}).get("getEntityType") == "EXPERIENCE_ORB",
     "Paper handles the bot's dig packet after the world's entities ticked (its equipment and slot events come "
     "first); Vanilla and Soulshale handle packets at the start of the tick, before the new orbs tick"),
    (r"^spread-grass$", lambda e: e.get("ev") == "BlockSpreadEvent",
     "a grass block's random tick tries random spots around it (Vanilla's random): where it spreads is random"),
    (r"^slime$", lambda e: e.get("ev", "").startswith("Slime")
     or e.get("ev") in ("EntityJumpEvent", "EntityLandEvent") and e.get("f", {}).get("getEntityType") == "SLIME",
     "a slime turns, jumps and lands at random times (Vanilla's random)"),
    (r"^bucket-fill$", lambda e: e.get("ev") in ("BlockFromToEvent", "FluidLevelChangeEvent"),
     "the water of the scenario flows every 5 ticks: how far it came before the bot takes its source is timing"),
    (r"^bat-wake$", lambda e: e.get("ev") == "EntityLandEvent" and e.get("f", {}).get("getEntityType") == "BAT",
     "a woken bat flutters towards random spots (Vanilla's random): whether and where it touches the ground is random"),
    (r"^lightning$", lambda e: e.get("ev") == "BlockIgniteEvent",
     "the fires a lightning bolt sets around its strike are at random positions (Vanilla)"),
    (r"^lightning$", lambda e: e.get("ev") == "EntityRemoveEvent" and e.get("f", {}).get("getEntityType") == "LIGHTNING_BOLT",
     "how long a lightning bolt flashes is random (Vanilla), so when it is gone too"),
    (r"^time$", lambda e: e.get("ev") in ("EntityCombustEvent", "EntityDamageEvent")
     and e.get("f", {}).get("getEntityType") == "ZOMBIE",
     "a zombie in daylight catches fire at random (Vanilla's sun burn roll) in the short day the scenario sets"),
    (r"", lambda e: e.get("ev") == "EntityPathfindEvent" and e.get("f", {}).get("getTargetEntity") is None,
     "a mob's random stroll (Vanilla's random)"),
    (r"^removed-copy-|^taken-drop-", lambda e: e.get("ev") == "ItemSpawnEvent" and _handed_out(e),
     "what a listener drops while the server lends it the world read-only spawns right after the event, on Paper inside "
     "it: the item is the same, its event comes a few places later"),
    (r"^hopper-copy-", lambda e: e.get("ev") == "ItemSpawnEvent" and _handed_out(e) or e.get("ev") == "ItemMergeEvent"
     or e.get("ev") == "EntityRemoveEvent" and e.get("f", {}).get("getEntityType") == "ITEM",
     "the copy of an item the hopper takes as well does not spawn (no dupes, see hopper-copy-* in behave-known.txt), so "
     "it neither merges nor goes"),
    (r"^hopper-copy-", lambda e: e.get("ev") == "HopperInventorySearchEvent",
     "a hopper searches every tick: which other events fall between two searches is timing"),
    (r"^live-item-pickup-", lambda e: e.get("ev") == "PlayerStatisticIncrementEvent"
     and e.get("f", {}).get("getStatistic") == "PICKUP",
     "deliberate: report-partial-pickups counts the items of a stack that fits only in part, Vanilla and Paper do not"),
    (r"^potion$", lambda e: e.get("ev") == "EntityPotionEffectEvent" and e.get("f", {}).get("getAction") == "CLEARED",
     "cleared effects come in the order of Vanilla's effect map, which hashes by identity (random per run)"),
]
# Pickups in scenarios whose drops fly off at random: whether a bot gets them in time is random.
PICKUP_WHY = "drops fly off with Vanilla's random motion: whether a bot picks them up within the scenario is random"
# Inventory criteria (has_*, get_*) a random pickup of an earlier or this scenario's drop granted.
UNORDERED_KNOWN = (RANDOM_DROPS | {"advancement"},
                   re.compile(r'"getCriterion": "(has_|get_)'),
                   "inventory criteria that a random pickup of drops granted (in this or an earlier scenario)")
# Each server's own commands in the command list a player gets: Paper's, Spigot's and spark's,
# Soulshale's and its layer's.
OWN_COMMANDS = re.compile(r"^((paper|spigot|spark|soulshale)(:.*)?|restart|soul|vjvm)$")
# Fields whose value has a random part: compared without it.
KNOWN_FIELDS = {
    r"^ProjectileLaunchEvent!?\.getLocation$": "a thrown projectile's direction has Vanilla's random spread",
    r"^EntitySpawnEvent\.getLocation$": "items and orbs spawn with a random yaw (Vanilla)",
}

# Zombies get a random knockback resistance at their spawn (Vanilla's random spawn bonus).
KNOCKBACK_FIELDS = re.compile(r"^EntityKnockback\w*Event(\(paper\))?!?\.(getForce|getKnockback|getFinalKnockback|"
                              r"getAcceleration|getKnockbackStrength)$")


def _stat_step(f):
    a, b = f.get("getNewValue"), f.get("getPreviousValue")
    return a - b if isinstance(a, int) and isinstance(b, int) else None


def _no_rotation(v):
    return re.sub(r"^(loc:[^,]*,[^,]*,[^,]*,[^,]*),.*$", r"\1", v) if isinstance(v, str) else v


def split_known(name, a, b):
    """Both recordings without the known events, and the known entries for where they differed."""
    known = []
    if not isinstance(a, dict) or not isinstance(b, dict) or "events" not in a or "events" not in b:
        return a, b, known
    ea, eb = list(a["events"]), list(b["events"])
    names = scenario_names(name)
    rules = [(rx, pred, why) for rx, pred, why in KNOWN_EVENTS if any(re.search(rx, n) for n in names)]
    if names & RANDOM_DROPS:
        rules.append(("", None, PICKUP_WHY))
    for rx, pred, why in rules:
        if pred is None:
            ca, cb = _pickup_chain(ea), _pickup_chain(eb)
            ka = [e for e, c in zip(ea, ca) if c]
            kb = [e for e, c in zip(eb, cb) if c]
            ea = [e for e, c in zip(ea, ca) if not c]
            eb = [e for e, c in zip(eb, cb) if not c]
        else:
            ka, kb = [e for e in ea if pred(e)], [e for e in eb if pred(e)]
            ea, eb = [e for e in ea if not pred(e)], [e for e in eb if not pred(e)]
        if json.dumps(ka, sort_keys=True) != json.dumps(kb, sort_keys=True):
            known.append({"kind": "known", "why": why, "paper": [ev_key(e) for e in ka][:20],
                          "soulshale": [ev_key(e) for e in kb][:20]})
    return dict(a, events=ea), dict(b, events=eb), known



# The episodes (fixed scenarios) each story strings together: their known differences hold in it.
STORY_PARTS = {}


def scenario_names(name):
    """A scenario's name and, for a story, the names of its episodes."""
    return {name} | set(STORY_PARTS.get(name, ()))


def log(*a):
    print(*a, file=sys.stderr, flush=True)


OTHER_DEAD = "stopped because another server does not start or answers no more"


class Aborted(Exception):
    """One side's server answers no more: neither side goes on."""


class Side(st.Side):
    """One server of the comparison; answers of ssbehave instead of ssprobe."""

    def __init__(self, kind, args, port, part=0):
        scenario = {"name": f"behave-{part}" if part else "behave", "plugins": [], "bots": 2}
        super().__init__(kind, args, scenario, [], port)
        self.out_path = os.path.join(self.work, "plugins", "OpenBukkitBehave", "out.jsonl")
        self.read_pos = 0
        self.answers = {}
        self.eids = {}
        self.dead = None
        self.last = False
        self.ran = 0
        self.errors = []
        self.faults = []
        self.kicks = []
        self.log_findings = {}

    def come_up(self):
        """Starts the server and lets the bots join, one pair of servers at a time: all at once they take longer
        than their timeouts. A server that does not get there ends the run on all."""
        with self.args.starting:
            if self.args.aborted.is_set():
                raise Aborted(OTHER_DEAD)
            self.start()
            try:
                if self.ready():
                    return
            except st.pt.LayerReplaced as e:
                self.error = str(e)
        self.args.aborted.set()
        raise Aborted(self.error)

    def ready(self):
        """The bots join one after the other, the second once the first is in the world and its
        join events are done: at the same time their logins interleave by how fast each server is."""
        if not self.server.wait_for(r"Done \(", self.args.start_timeout):
            self.error = "server did not start"
            return False
        return self.join_bots("bot.log")

    def join_bots(self, logname):
        count = self.scenario.get("bots", 2)
        self.bots = st.Bots(self.args.loadbot, self.port, os.path.join(self.work, logname), 1)
        for n in range(1, count + 1):
            if n > 1:
                self.bots.send(f"target {n}")
            end = time.time() + 60
            while self.bots.joined < n and time.time() < end:
                time.sleep(0.5)
            if self.bots.joined < n:
                self.error = f"bots did not join ({self.bots.joined})"
                return False
            time.sleep(2)
        return True

    def behave(self, command, timeout=120):
        if self.args.aborted.is_set():
            raise Aborted(self.dead or OTHER_DEAD)
        if self.dead:  # in the last scenario only, see abort
            return {"error": self.dead}
        self.seq += 1
        qid = f"q{self.seq}"
        self.server.send(f"ssbehave {qid} {command}")
        end = time.time() + timeout
        while time.time() < end:
            if os.path.exists(self.out_path):
                with open(self.out_path, errors="replace") as fh:
                    fh.seek(self.read_pos)
                    while True:
                        line = fh.readline()
                        if not line.endswith("\n"):
                            break
                        self.read_pos = fh.tell()
                        try:
                            m = json.loads(line)
                        except ValueError:
                            continue
                        self.answers[m.get("id")] = m.get("result")
            if qid in self.answers:
                r = self.answers.pop(qid)
                self.faults += [f"{command[:120]}: {e}" for e in errors_in(r)]
                return r
            if self.server.proc.poll() is not None:
                return self.abort(f"server stopped (exit {self.server.proc.returncode}) at: {command[:80]}")
            if self.args.aborted.is_set():
                raise Aborted(OTHER_DEAD)
            time.sleep(0.2)
        return self.abort(f"no answer within {timeout} s to: {command[:80]}")

    def abort(self, why):
        """Ends the run on both sides. The last scenario is over by then: Paper leaves its commands
        unanswered after the kick, which compare() knows."""
        self.dead = why
        if self.last:
            return {"error": "no answer"}
        self.args.aborted.set()
        if self.kind == "paper" and self.server.proc.poll() is None:
            self.server.proc.send_signal(signal.SIGQUIT)  # a JVM writes its thread dump and runs on
            time.sleep(2)
        raise Aborted(why)

    def wait(self, seconds):
        """Waits as many ticks as a server at 20 a second makes in that time, and at least the time
        (for the bots): on a busy machine the two servers fall behind by different amounts."""
        end = time.time() + seconds
        self.behave(f"wait {max(1, round(seconds * 20))}")
        time.sleep(max(0, end - time.time()))

    def rejoin(self, new=False):
        """The bots leave one after the other and join again: when both connections end at once,
        their order is chance. "new": without their saved data, as players who join the first time."""
        for bot in "ab":
            st.step(self, f"{bot} !leave", [])
            self.wait(0.5)
        if new:
            self.wait(1)
            # the folder stays: Paper creates it only at its start
            data = os.path.join(self.work, "world", "players", "data")
            for name in os.listdir(data):
                os.remove(os.path.join(data, name))
        st.step(self, "rejoin", [])

    def eid(self, name):
        if name not in self.eids:
            self.eids[name] = self.behave(f"eid {name}")
            if self.eids[name] == -1:
                self.faults.append(f"eid {name}: no such entity")
        return self.eids[name]


def errors_in(r):
    """The errors of the measurement plugin in an answer (an unknown command or method, an exception of its own), also
    of the calls inside events. The same on both servers they are no difference, but then nothing was measured."""
    if isinstance(r, dict):
        if set(r) == {"error"}:
            return [r["error"]]
        return [e for x in r.get("inside") or [] for e in errors_in(x.get("call"))]
    return [e for x in r for e in errors_in(x)] if isinstance(r, list) else []


def answers_of(command, r):
    """The answer of a "bh" step as the records compare_calls() compares: every answer gives at least one."""
    if command.startswith(("call ", "chain ", "seq ", "draft ")):
        return r if isinstance(r, list) else [r]
    return [r] if isinstance(r, dict) and "call" in r else [{"call": command, "args": [], "r": r, "answer": True}]


def run_steps(side, steps, results, label):
    """Runs scenario steps on one side; recording steps go into results[label + ...]."""
    for n, s in enumerate(steps):
        if side.server.proc.poll() is not None:
            raise RuntimeError("server stopped")
        word, _, rest = s.partition(" ")
        if word == "bh":
            r = side.behave(rest)
            if rest.startswith("click set "):
                clicked = rest.split(" ", 2)[2]
            if rest == "persist":
                results.setdefault(label + "/persist", []).append(r)
                time.sleep(0.3)
                continue
            if rest.startswith("click look "):
                r = {"call": "click", "args": [clicked], "r": r}
            results.setdefault(label + "/calls", []).extend(
                {**x, "step": n} if isinstance(x, dict) else x for x in answers_of(rest, r))
            time.sleep(0.3)
        elif word == "wait" and label != bs.LAST["name"]:
            side.wait(float(rest))
        elif word == "rejoin":
            side.rejoin(rest == "new")
        elif word == "clients":
            # The effects of this kind the bots' clients got since the last such step ("forget": only drops them).
            got = st.step(side, "view x", [])[1]
            if rest == "forget":
                continue
            results.setdefault(label + "/calls", []).append({"call": "clients", "args": [rest], "step": n, "r": {
                bot: [line for line in lines if line.startswith("view: got " + rest)] for bot, lines in sorted(got.items())}})
        elif word == "quick":
            # A bot step whose effect is there after a few ticks, without the pause of the others.
            bot, _, text = rest.partition(" ")
            side.bots.send(f"say @{st.BOTS[bot]} {text}")
            side.wait(0.25)
        elif word in st.BOTS:
            rest = re.sub(r"\{eid:([@:\w]+)\}", lambda m: str(side.eid(m.group(1))), rest)
            st.step(side, f"{word} {rest}", [])
        else:
            st.step(side, s, [])
            if word == "con" and label != bs.LAST["name"]:
                # on a busy machine a tick is longer than a step: two commands would run in the same one
                side.behave("wait 2")


def picked(rec, sc):
    """What counts of a recording: a scenario's "events" name the only ones compared (none with an empty list),
    "distinct" keeps the first of equal ones (events that repeat every tick)."""
    if not isinstance(rec, dict) or "events" not in rec or not ("events" in sc or sc.get("distinct")):
        return rec
    events = [e for e in rec["events"] if "events" not in sc or e.get("ev") in sc["events"]]
    if sc.get("distinct"):
        seen = {}
        for e in events:
            seen.setdefault(json.dumps({k: v for k, v in e.items() if k != "t"}, sort_keys=True), e)
        events = list(seen.values())
    return {**rec, "events": events, "noise": {}}


def scenario(side, sc, results):
    name = sc["name"]
    side.eids = {}
    side.behave("reset")
    side.wait(0.5)
    side.bots.take()
    side.behave("begin")
    run_steps(side, sc["steps"], results, name)
    if sc is bs.LAST:
        time.sleep(1.2)
    else:
        side.wait(1.2)
    rec = side.behave("end")
    results[name + "/events"] = picked(rec, sc)
    results[name + "/state"] = side.behave("state")
    results[name + "/chat"] = st.step(side, "chat x", [])[1]


def check_kick(side, name):
    """A bot kicked by a scenario other than the last (kick) one: the later scenarios would compare
    a missing player. Records it (the run fails on it) and lets the bots join again."""
    chat = side.results.get(name + "/chat") or {}
    reasons = [line for lines in chat.values() if isinstance(lines, list) for line in lines
               if isinstance(line, str) and line.startswith("kick:")]
    if not reasons:
        return
    side.kicks.append(f"{name}: {reasons[0]}")
    side.bots.quit()
    if not side.join_bots(f"rejoin-{len(side.kicks)}.log"):
        raise RuntimeError(side.error)
    side.behave("reset")


def split(scenarios, jobs):
    """The scenarios in order, cut into parts that take about equally long; the last part also runs the API battery,
    the random calls, the stories and the restart, so it gets fewer."""
    if jobs < 2:
        return [scenarios]
    costs = [SCENARIO_SECONDS + sum(step_seconds(s) for s in sc["steps"]) for sc in scenarios]
    share = (sum(costs) + REST_SECONDS) / jobs
    parts, spent = [[] for _ in range(jobs)], 0
    for sc, cost in zip(scenarios, costs):
        parts[min(int(spent / share), jobs - 1)].append(sc)
        spent += cost
    return [p for p in parts[:-1] if p] + [parts[-1]]


# About how long the parts of a run take on servers that keep 20 ticks a second.
SCENARIO_SECONDS, REST_SECONDS = 4.5, 600


def step_seconds(step):
    word, _, rest = step.partition(" ")
    if word == "wait":
        return float(rest) + 0.1
    return {"bh": 0.5, "quick": 0.35, "con": st.STEP_PAUSE + 0.2, "rejoin": 10}.get(word, st.STEP_PAUSE)


class Joined:
    """What the servers of one kind recorded in all parts, as compare() and report() read one server's."""

    def __init__(self, sides):
        self.results = {}
        for side in sides:
            for label, value in side.results.items():
                if label == "_probe":
                    add_probe(self.results.setdefault(label, {}), value)
                elif label.startswith("_coverage"):
                    self.results[label] = join_coverage(self.results.get(label), value)
                else:
                    self.results[label] = value  # _startup: the last part's; every other label is in one part only
        if "_coverage_stories" in self.results:
            self.results["_coverage_stories"] = join_coverage(self.results["_coverage_stories"], self.results.get("_coverage"))
        self.error = "; ".join(s.error for s in sides if s.error) or None
        self.kicks = [k for s in sides for k in s.kicks]
        self.faults = list(dict.fromkeys(e for s in sides for e in s.faults))
        self.errors = [e for s in sides for e in s.errors][:30]
        self.log_findings = {k: v for s in reversed(sides) for k, v in s.log_findings.items()}
        self.ran = sum(s.ran for s in sides)


def join_coverage(a, b):
    """Two servers' answers to "coverage": what either saw; of the counts the battery's server has the most."""
    if not isinstance(a, dict) or not isinstance(b, dict) or "keys" not in a or "keys" not in b:
        return a if isinstance(a, dict) and "keys" in a else b
    out = {}
    for k in a.keys() | b.keys():
        x, y = a.get(k), b.get(k)
        if k == "uncovered":
            out[k] = sorted(set(x or []) & set(y or []))
        elif isinstance(x, list) or isinstance(y, list):
            out[k] = sorted(set(x or []) | set(y or []))
        else:
            out[k] = max(x or 0, y or 0)
    return out


def run_side(side, args, scenarios, stories=(), rest=True):
    """"rest": this server also runs what follows the scenarios (API battery, random calls, stories, restart)."""
    try:
        side.come_up()
        # The events of the start: plugins, worlds, the bots joining.
        time.sleep(2)
        side.results["_startup/events"] = side.behave("end")
        side.behave("reset")
        side.wait(3)
        # The light of the platform the reset built is computed beside the ticks: on a busy machine it comes seconds
        # later on either server.
        until = time.time() + 60
        while (side.behave("call floor getLightFromSky") or {}).get("r") != 0 and time.time() < until:
            side.wait(0.5)
        # The first scenario needs entities that tick and, in the Nether, chunks that load within a second.
        until = time.time() + 60
        while side.behave("settled") is not True and time.time() < until:
            side.wait(0.5)
        if not args.only_fuzz and not args.no_scenarios:
            for sc in scenarios:
                try:
                    scenario(side, sc, side.results)
                except Aborted:
                    raise
                except Exception as e:  # noqa: BLE001 - a broken scenario is reported, the others go on
                    side.results[sc["name"] + "/error"] = str(e)
                check_kick(side, sc["name"])
                side.ran += 1
                log(f"  {side.kind}: {sc['name']}")
        if not rest:
            side.results["_coverage"] = side.behave("coverage")
            take_probe(side)
            return
        if not args.only_fuzz:
            if not args.only:
                for target in TARGETS:
                    side.results[f"api:{target}"] = side.behave(f"api {target}", timeout=300)
                log(f"  {side.kind}: api battery")
        if not args.only:
            seeds = [int(args.only_fuzz)] if args.only_fuzz else range(args.seed, args.seed + args.seeds)
            for seed in seeds:
                side.results[f"fuzz:{seed}"] = side.behave(f"fuzz {seed} {args.calls}", timeout=600)
                log(f"  {side.kind}: fuzz {seed}")
            if not args.only_fuzz:
                side.results["fuzzasync"] = side.behave(f"fuzzasync {args.seed} {args.calls}", timeout=900)
                side.results["_coverage"] = side.behave("coverage")
        if stories and not args.only_fuzz:
            for sc in stories:
                try:
                    scenario(side, sc, side.results)
                except Aborted:
                    raise
                except Exception as e:  # noqa: BLE001 - a broken story is reported, the others go on
                    side.results[sc["name"] + "/error"] = str(e)
                check_kick(side, sc["name"])
                side.ran += 1
                log(f"  {side.kind}: {sc['name']}")
            side.results["_coverage_stories"] = side.behave("coverage")
        if not args.only and not args.only_fuzz:
            take_probe(side)
            if args.restart:
                restart(side)
            side.last = True
            scenario(side, bs.LAST, side.results)
            if side.kind != "paper":
                side.error = side.dead
        else:
            take_probe(side)
    except Aborted as e:
        side.error = str(e)
    except Exception as e:  # noqa: BLE001
        side.error = f"harness: {e}"
    finally:
        side.stop()
        disable_probe(side)
        side.errors = (side.errors + log_errors(side))[:30]
        side.log_findings = guarded_log(side)


def take_probe(side):
    """Adds the calls the plugin's Probe saw fail since the last take (it forgets them) to _probe."""
    r = side.behave("probe")
    if not isinstance(r, dict) or "failures" not in r:
        side.results.setdefault("_probe", {}).setdefault("_errors", []).append(r)
        return
    add_probe(side.results.setdefault("_probe", {}), r)


def add_probe(acc, r):
    """Adds the answer to a "probe", or what add_probe summed up of several, to acc."""
    for k, v in r.get("failures", {}).items():
        acc.setdefault("failures", {}).setdefault(k, {"n": 0, "at": v.get("at", "")})["n"] += v.get("n", 0)
    for k, n in r.get("probed", {}).items():
        acc.setdefault("probed", {})[k] = acc.setdefault("probed", {}).get(k, 0) + n
    if r.get("_errors"):
        acc.setdefault("_errors", []).extend(r["_errors"])


def disable_probe(side):
    """Adds what the probe saw fail in the plugin's onDisable (written at the stop) to _probe."""
    path = os.path.join(os.path.dirname(side.out_path), "probe-disable.json")
    try:
        with open(path) as fh:
            r = json.load(fh)
        os.remove(path)
    except (OSError, ValueError):
        return
    add_probe(side.results.setdefault("_probe", {}), r)


def guarded_log(side):
    """The log guard's findings (thread_guard) in the whole server log, before a restart as well."""
    text = ""
    try:
        if side.server:
            if os.path.exists(side.server.logpath + ".1"):
                with open(side.server.logpath + ".1", errors="replace") as fh:
                    text = fh.read()
            text += side.server.text()
    except OSError as e:
        return {"log unreadable": str(e)}
    return thread_guard.findings(st.pt.strip_ansi(text))


def log_errors(side):
    try:
        text = side.server.text() if side.server else ""
    except OSError as e:
        return [f"server log unreadable: {e}"]
    return [st.pt.strip_ansi(l).strip()[:300] for l in text.splitlines()
            if "/ERROR]" in l or "ERROR]:" in l or l.startswith("Exception in thread")]


def restart(side):
    """Saves, stops and starts the server again on the same folder (the bots join again): the state
    of the test area and the bots afterwards is what both servers persisted."""
    side.behave("reset")
    side.behave("call playerInventory setItem 3 DIAMOND_SWORDx1")
    side.behave("call world setType 3 200 -3 CHEST")
    side.results["_restart/before"] = side.behave("persist")
    side.errors = log_errors(side)
    side.stop()
    disable_probe(side)
    os.replace(side.server.logpath, side.server.logpath + ".1")
    side.answers, side.eids = {}, {}
    # The test's server settings again: random calls (setMaxPlayers ...) are saved into them on Paper.
    with open(os.path.join(side.work, "server.properties"), "w") as fh:
        fh.write(st.pt.PROPERTIES.format(port=side.port) + "gamemode=survival\nwhite-list=false\nenforce-whitelist=false\n")
    side.come_up()
    time.sleep(2)
    side.results["_restart/events"] = side.behave("end")
    side.results["_restart/state"] = side.behave("state")


TARGETS = ["server", "world", "playerA", "playerB", "offline", "console", "air", "floor", "chest", "sign", "chunk",
           "pig", "zombie", "stand", "item", "cart", "villager", "itemStack", "itemMeta", "inventory",
           "playerInventory", "view", "scoreboard", "objective", "team", "bossBar", "border", "pluginManager",
           "itemFactory", "blockData", "maxHealth", "merchant", "chestInventory", "enderChest", "furnace", "playerData",
           "chestData", "score", "advancement", "progress", "bookMeta", "potionMeta", "skullMeta", "leatherMeta",
           "storageMeta", "fireworkMeta", "bannerMeta", "stateMeta"]


# ---------------------------------------------------------------- comparison

def ignored_field(name):
    return any(re.search(rx, name) for rx in IGNORE_FIELDS) or (STARTUP and re.search(IGNORE_STARTUP, name))


STARTUP = False
SCENARIO = ""
# How many answers were not compared, by the reason (IGNORE_CALLS), for the report.
LEFT_OUT = collections.Counter()


def ignored_call(call, label=""):
    if not isinstance(call, str):
        call = json.dumps(call, sort_keys=True)
    why = next((why for rx, why in IGNORE_CALLS.items() if re.search(rx, call)), None)
    if why is None and label.startswith("fuzz") and re.search(IGNORE_FUZZ_CALLS, call):
        why = "follows Paper's broken permission bookkeeping of earlier random calls"
    return why


# Permission answers in random call runs: earlier random calls (addAttachment, addPermission ...)
# break Paper's permission bookkeeping (StackOverflowError, NullPointerException), so the later
# answers there depend on that state and not on the server under test.
IGNORE_FUZZ_CALLS = r"\.(hasPermission|isPermissionSet|permissionValue|getEffectivePermissions|broadcast|broadcastMessage)\("

def same_json(a, b):
    """Two answers that are the same JSON object up to the order of keys (Adventure keeps an item's
    hover components in a Map.copyOf, whose order changes with every JVM)."""
    if not isinstance(a, str) or not isinstance(b, str) or a == b or not a.startswith("{") or not b.startswith("{"):
        return False
    try:
        return json.loads(a) == json.loads(b)
    except ValueError:
        return False


def entity_data(call, text):
    """An entity's getAsString data for the comparison: without Paper's own keys and with the
    values Vanilla draws at random per spawn masked."""
    try:
        data = parse_snbt(text)
    except (IndexError, ValueError):
        return text
    if not isinstance(data, dict):
        return text
    data = {k: v for k, v in data.items() if not PAPER_KEYS.search(k)}
    # whether it ticked since the spawn (timing)
    data.pop("HasTicked", None)
    if call.startswith("item."):
        data.pop("Rotation", None)  # random per spawn (Vanilla's item entity yaw)
    if call.startswith("pig."):
        data.pop("sound_variant", None)  # random per spawn
    # ticks counted since the player's join (timing) and a mob's random UUID
    if isinstance(data.get("warden_spawn_tracker"), dict):
        data["warden_spawn_tracker"].pop("ticks_since_last_warning", None)
    data.pop("ticks_since_last_hurt_by_mob", None)
    if call.startswith("player"):
        data.pop("OnGround", None)  # the bot's client after the reset's teleport (timing, see getBreakSpeed)
        data.pop("recipeBook", None)  # timing, see getDiscoveredRecipes
        data.pop("Score", None)  # Paper's score survives a respawn, see getDeathScreenScore
    if "last_hurt_by_mob" in data:
        data["last_hurt_by_mob"] = "#"
    for a in data.get("attributes") or []:
        if not isinstance(a, dict):
            continue
        # the random spawn bonuses of Mob.finalizeSpawn and the zombies' handleAttributes
        if a.get("id") == '"minecraft:spawn_reinforcements"' or a.get("id") == "minecraft:spawn_reinforcements":
            a["base"] = "#"
        if a.get("id") == "minecraft:follow_range" and a.get("modifiers"):
            a["base"] = "#"
        for m in a.get("modifiers") or []:
            if isinstance(m, dict):
                m["amount"] = "#"
    if isinstance(data.get("attributes"), list):
        # Paper's attribute map is saved in a hash order that changes from run to run
        data["attributes"] = sorted(data["attributes"], key=lambda a: json.dumps(a.get("id")) if isinstance(a, dict) else "")
    return data


def ev_key(e):
    return e.get("ev", "?") + ("!" if e.get("cancelled") else "")


def open_streak(events):
    """The indices of the event that came once in every tick up to the end of the recording (a hopper that looks for
    a container), if there is one."""
    if not events or "t" not in events[-1]:
        return []
    last = events[-1]
    same = [i for i, e in enumerate(events) if ev_key(e) == ev_key(last) and e.get("f") == last.get("f")]
    streak = [same[-1]]
    for i in reversed(same[:-1]):
        if events[streak[-1]]["t"] - events[i]["t"] != 1:
            break
        streak.append(i)
    return streak


def cut_open_streaks(a, b, most=10):
    """An event of every tick goes on until the recording ends, a few ticks earlier or later: the ones over on one
    side (up to `most`) leave the comparison."""
    sa, sb = open_streak(a), open_streak(b)
    over = len(sa) - len(sb)
    if min(len(sa), len(sb)) < 20 or not 0 < abs(over) <= most or ev_key(a[-1]) != ev_key(b[-1]):
        return a, b
    cut = set((sa if over > 0 else sb)[:abs(over)])
    keep = lambda events: [e for i, e in enumerate(events) if i not in cut]
    return (keep(a), b) if over > 0 else (a, keep(b))


def compare_events(a, b):
    """Differences of two event recordings: missing/extra events and differing getter values."""
    out = []
    if not isinstance(a, dict) or not isinstance(b, dict) or "events" not in a or "events" not in b:
        return [{"kind": "error", "paper": a if not isinstance(a, dict) else a.get("error"),
                 "soulshale": b if not isinstance(b, dict) else b.get("error")}] if a != b else []
    sync_a = [e for e in a["events"] if not e.get("async") and e.get("ev") not in UNORDERED]
    sync_b = [e for e in b["events"] if not e.get("async") and e.get("ev") not in UNORDERED]
    sync_a, sync_b = cut_open_streaks(sync_a, sync_b)
    # Soulshale sends the command tree of a world change with the next tick: when it comes among the
    # events of that change is no difference, whether it comes is.
    # A story's next step can come before or after the 60 ticks a client has to load a world; the fixed
    # scenarios compare the event's place.
    late = {"PlayerCommandSendEvent"} | ({"PlayerClientLoadedWorldEvent"} if SCENARIO.startswith("story-") else set())
    for events in (sync_a, sync_b):
        events.sort(key=lambda e: e.get("ev") in late)
    unordered_a = sorted(ev_key(e) + " " + json.dumps(e.get("f"), sort_keys=True) for e in a["events"] if e.get("ev") in UNORDERED)
    unordered_b = sorted(ev_key(e) + " " + json.dumps(e.get("f"), sort_keys=True) for e in b["events"] if e.get("ev") in UNORDERED)
    if unordered_a != unordered_b and not STARTUP:
        missing, extra = sorted(set(unordered_a) - set(unordered_b)), sorted(set(unordered_b) - set(unordered_a))
        names, criteria, why = UNORDERED_KNOWN
        if scenario_names(SCENARIO) & names and all(criteria.search(x) or "PlayerAdvancementDoneEvent" in x
                                     or "PlayerRecipeDiscoverEvent" in x for x in missing + extra):
            out.append({"kind": "known", "why": why, "paper": missing[:20], "soulshale": extra[:20]})
        else:
            out.append({"kind": "unordered", "missing": missing[:20], "extra": extra[:20]})
    async_a = sorted(ev_key(e) for e in a["events"] if e.get("async"))
    async_b = sorted(ev_key(e) for e in b["events"] if e.get("async"))
    ka, kb = [ev_key(e) for e in sync_a], [ev_key(e) for e in sync_b]
    sm = difflib.SequenceMatcher(None, ka, kb, autojunk=False)
    for op, i1, i2, j1, j2 in sm.get_opcodes():
        if op == "equal":
            for ea, eb in zip(sync_a[i1:i2], sync_b[j1:j2]):
                fields = field_diff(ea.get("f", {}), eb.get("f", {}), ev_key(ea))
                if fields:
                    out.append({"kind": "fields", "event": ev_key(ea), "fields": fields})
        else:
            if i2 > i1:
                out.append({"kind": "missing", "events": ka[i1:i2]})
            if j2 > j1:
                out.append({"kind": "extra", "events": kb[j1:j2]})
    if async_a != async_b:
        out.append({"kind": "async", "paper": async_a, "soulshale": async_b})
        # Field values of the async events of the same type.
        for name in sorted(set(async_a) & set(async_b)):
            ea = next(e for e in a["events"] if e.get("async") and ev_key(e) == name)
            eb = next(e for e in b["events"] if e.get("async") and ev_key(e) == name)
            fields = field_diff(ea.get("f", {}), eb.get("f", {}), name)
            if fields:
                out.append({"kind": "fields", "event": name, "fields": fields})
    else:
        for ea, eb in zip([e for e in a["events"] if e.get("async")], [e for e in b["events"] if e.get("async")]):
            fields = field_diff(ea.get("f", {}), eb.get("f", {}), ev_key(ea))
            if fields and ev_key(ea) == ev_key(eb):
                out.append({"kind": "fields", "event": ev_key(ea), "fields": fields})
    na, nb = set(a.get("noise", {})), set(b.get("noise", {}))
    if na != nb:
        out.append({"kind": "noise", "missing": sorted(na - nb), "extra": sorted(nb - na)})
    ia, ib = a.get("inside", []), b.get("inside", [])
    for x, y in zip(ia, ib):
        if x != y and not ignored_call(x.get("call", "")):
            out.append({"kind": "inside", "call": x.get("call"), "args": x.get("args"), "paper": x.get("r"),
                        "soulshale": y.get("r")})
    if len(ia) != len(ib):
        out.append({"kind": "inside-count", "paper": len(ia), "soulshale": len(ib)})
    return out


def no_port(v):
    """A handshake host without its port: the two servers listen on ports of their own."""
    return re.sub(r":\d+$", "", v) if isinstance(v, str) else v


def same_effect(a, b, most=40):
    """The same effect with up to `most` ticks more or less left of its time: an effect that ended runs while the
    harness goes from step to step."""
    if not isinstance(a, str) or not isinstance(b, str) or not a.startswith("effect:"):
        return False
    (ka, _, ta), (kb, _, tb) = a.rpartition(","), b.rpartition(",")
    return ka == kb and int(ta) > 0 and int(tb) > 0 and abs(int(ta) - int(tb)) <= most


def field_diff(fa, fb, event=""):
    out = {}
    for k in sorted(set(fa) | set(fb)):
        if ignored_field(event.rstrip("!") + "." + k):
            continue
        if k == "getHostname" and no_port(fa.get(k)) == no_port(fb.get(k)):
            continue
        if k == "getOldEffect" and same_effect(fa.get(k), fb.get(k)):
            continue
        if any(re.search(rx, event + "." + k) for rx in KNOWN_FIELDS) and _no_rotation(fa.get(k)) == _no_rotation(fb.get(k)):
            continue
        if k == "getCommands" and event.startswith("PlayerCommandSendEvent") and isinstance(fa.get(k), list) \
                and isinstance(fb.get(k), list) and [c for c in fa[k] if not OWN_COMMANDS.match(str(c))] \
                == [c for c in fb[k] if not OWN_COMMANDS.match(str(c))]:
            continue
        if KNOCKBACK_FIELDS.search(event + "." + k) and str(fa.get("getEntity", "")).startswith("entity:ZOMBIE"):
            continue
        # The statistics of pickups and drops also count the earlier scenarios', some of them random:
        # compared by the step.
        if k in ("getNewValue", "getPreviousValue") and fa.get("getStatistic") in ("PICKUP", "DROP", "DROP_COUNT") \
                and fb.get("getStatistic") == fa["getStatistic"] and _stat_step(fa) == _stat_step(fb):
            continue
        if fa.get(k, "<absent>") != fb.get(k, "<absent>"):
            out[k] = [fa.get(k, "<absent>"), fb.get(k, "<absent>")]
    return out


# The events of a random-call run's first call: the ticks between two runs (the reset, players and
# mobs a random call of the run before left jumping or gliding) fire them before the call.
FUZZ_START_WHY = ("events of the ticks before a random-call run (the reset, what earlier random calls left "
                  "jumping or gliding) land on its first call: timing")


def compare_calls(a, b, label=""):
    """Per call of an API battery or a seed: the differing calls (first ones of a segment marked)."""
    out = []
    if not isinstance(a, list) or not isinstance(b, list):
        return [{"call": "_answer", "paper": a, "soulshale": b}] if a != b else []
    if any(isinstance(x, dict) and "step" in x for x in a + b):
        # A scenario's answers step by step: where the calls of one part ways, the next step's are compared again.
        steps = [collections.defaultdict(list), collections.defaultdict(list)]
        for by_step, answers in zip(steps, (a, b)):
            for x in answers:
                by_step[x.get("step", -1)].append({k: v for k, v in x.items() if k != "step"})
        for n in sorted(steps[0].keys() | steps[1].keys()):
            out += compare_calls(steps[0][n], steps[1][n], label)
        return out
    diverged = set()
    for x, y in zip(a, b):
        if not isinstance(x, dict) or not isinstance(y, dict):
            if x != y:
                out.append({"call": "_answer", "paper": x, "soulshale": y})
            continue
        if x.get("call") != y.get("call") or x.get("args") != y.get("args"):
            out.append({"call": x.get("call"), "paper": "different call sequence", "soulshale": y.get("call")})
            break
        if "call" not in x:
            if x != y:
                out.append({"call": "_answer", "paper": x, "soulshale": y})
            continue
        why = None if x.get("answer") else ignored_call(x["call"], label)
        if why:
            LEFT_OUT[why] += 1
            continue
        if same_json(x.get("r"), y.get("r")):
            x = dict(x, r=y.get("r"))
        if x["call"].endswith(".getAsString()") and isinstance(x.get("r"), str) and isinstance(y.get("r"), str):
            x, y = dict(x, r=entity_data(x["call"], x["r"])), dict(y, r=entity_data(x["call"], y["r"]))
        if re.search(UNORDERED_CALLS, x["call"]) and isinstance(x.get("r"), list) and isinstance(y.get("r"), list):
            x, y = dict(x, r=sorted(x["r"], key=json.dumps)), dict(y, r=sorted(y["r"], key=json.dumps))
        if label.startswith("fuzz:") and x.get("i") == 0 and x.get("ev") != y.get("ev"):
            # what the ticks before a run did lands on its first call
            out.append({"kind": "known", "why": FUZZ_START_WHY, "paper": x.get("ev"), "soulshale": y.get("ev")})
            x, y = dict(x, ev=None), dict(y, ev=None)
        if x.get("r") != y.get("r") or x.get("ev") != y.get("ev"):
            seg = x.get("i", 0) // 25 if "i" in x else None
            d = {"call": x["call"], "args": x.get("args"), "paper": x.get("r"), "soulshale": y.get("r")}
            if y.get("why"):
                d["why"] = y["why"]
            if x.get("answer"):
                d["answer"] = True
            if x.get("ev") != y.get("ev"):
                d["events"] = [x.get("ev"), y.get("ev")]
            if "after" in x:
                d["after"] = x["after"]
            d["first"] = seg is None or seg not in diverged
            if seg is not None:
                diverged.add(seg)
            out.append(d)
    if len(a) != len(b):
        out.append({"call": "_count", "paper": len(a), "soulshale": len(b)})
    return out


def compare_state(a, b):
    out = {}
    if not isinstance(a, dict) or not isinstance(b, dict):
        return {"_": [a, b]} if a != b else {}
    for k in sorted(set(a) | set(b)):
        x, y = a.get(k), b.get(k)
        if isinstance(x, dict) and isinstance(y, dict):
            for kk in sorted(set(x) | set(y)):
                if x.get(kk) != y.get(kk):
                    out[f"{k}.{kk}"] = [x.get(kk), y.get(kk)]
        elif x != y:
            out[k] = [x, y]
    return out


def area(call):
    """The API area of a call (its target's interface) for the report."""
    target, _, method = call.partition(".")
    return target


def compare(paper, soul):
    diffs = {}
    for label in sorted(paper.results.keys() | soul.results.keys()):
        a, b = paper.results.get(label), soul.results.get(label)
        if label.endswith("/events"):
            global STARTUP
            STARTUP = label.startswith(("_startup", "_restart"))
            global SCENARIO
            SCENARIO = label[:-len("/events")]
            a, b, known = split_known(SCENARIO, a, b)
            if paper_left_first(paper, SCENARIO):
                a = json.loads(json.dumps(a).replace('"getReason": "DISCONNECT"', '"getReason": "CANT_USE"'))
            if SCENARIO == bs.LAST["name"] and isinstance(a, dict) and a.get("error") == "no answer" and isinstance(b, dict) \
                    and "events" in b:
                # Paper's side of the last scenario: the kicked bot's server leaves the command unanswered
                d = [{"kind": "known", "why": "Paper answers the measurement plugin no more after the kick of the last "
                      "scenario (a fault on Paper's side of the harness)", "paper": [], "soulshale": []}]
            else:
                d = known + compare_events(a, b)
            STARTUP = False
        elif label.endswith("/calls"):
            d = compare_calls(a, b, label)
        elif label.endswith("/state") or label == "_restart/before":
            d = compare_state(a, b)
        elif label.endswith("/persist"):
            d = {}
            for n, (x, y) in enumerate(zip(a or [], b or [])):
                d.update({f"{n}.{k}": v for k, v in compare_state(x, y).items()})
            if len(a or []) != len(b or []):
                d["_count"] = [len(a or []), len(b or [])]
        elif label.startswith(("api:", "fuzz:")) or label == "fuzzasync":
            d = compare_calls(a, b, label)
        elif label.startswith("_coverage"):
            continue
        elif label == "_probe":
            d = compare_probe(a, b)
        else:
            if label.endswith("/chat"):
                a, b = kills(a), kills(b)
                if paper_left_first(paper, label[:-len("/chat")]):
                    a, b = without_place(a), without_place(b)
            d = [] if st.mask(json.dumps(a, sort_keys=True)) == st.mask(json.dumps(b, sort_keys=True)) else [[a, b]]
        if d:
            diffs[label] = d
    return diffs


def paper_left_first(paper, scenario):
    """Whether Paper took a leaving or kicked player out before the player's next tick. That tick closes the block's
    menu of a closed connection (CANT_USE, the cursor's stack goes to the inventory); taken out first, the menu closes
    with DISCONNECT and the stack drops. Which comes first is chance on Paper."""
    events = paper.results.get(scenario + "/events")
    return scenario in ("cursor-leave-menu", "cursor-kick-menu") and isinstance(events, dict) and any(
        e.get("ev") == "InventoryCloseEvent" and e.get("f", {}).get("getReason") == "DISCONNECT"
        for e in events.get("events", []))


def without_place(chat):
    """The chat without where a stack is (its slot, or a /kill that hit it on the ground); the total stays."""
    return {k: [line for line in v if not re.match(r"system: (slot \d+ |.*commands\.kill\.success)", str(line))]
            if isinstance(v, list) else v for k, v in chat.items()} if isinstance(chat, dict) else chat


def kills(chat):
    """The chat without how many entities a /kill hit: dropped items merge by chance."""
    count = r"commands\.kill\.success\.(multiple\(\d+\)|single\((block|item)\.minecraft\.\w+\))"
    return {k: [re.sub(count, "commands.kill.success", line) if isinstance(line, str) else line for line in v]
            if isinstance(v, list) else v for k, v in chat.items()} if isinstance(chat, dict) else chat


def compare_probe(a, b):
    """The probe's failed calls only one server has: [{call, paper, soulshale}] (counts, Soulshale's stack)."""
    fa = (a or {}).get("failures", {}) if isinstance(a, dict) else {}
    fb = (b or {}).get("failures", {}) if isinstance(b, dict) else {}
    out = [{"call": k, "paper": (fa.get(k) or {}).get("n", 0), "soulshale": (fb.get(k) or {}).get("n", 0),
            "at": (fb.get(k) or fa.get(k) or {}).get("at", "")}
           for k in sorted(set(fa) ^ set(fb))]
    for side, r in (("paper", a), ("soulshale", b)):
        if not isinstance(r, dict) or r.get("_errors"):
            out.append({"call": "_answer", side: (r or {}).get("_errors") if isinstance(r, dict) else r})
    return out


# ---------------------------------------------------------------- registered divergences

def load_known(path):
    """The registered divergences: one regular expression per line, tab, the reason (a ticket)."""
    out = []
    if os.path.exists(path):
        with open(path) as fh:
            for line in fh:
                if line.strip() and not line.startswith("#"):
                    rx, _, why = line.rstrip("\n").partition("\t")
                    out.append((re.compile(rx), why))
    return out


def scenario_key(label):
    """A label's scenario for the keys: stories by their kind (their names change with the seed)."""
    name = label.rsplit("/", 1)[0]
    return "story" if name.startswith("story-") else name


def divergence_keys(label, d):
    """Stable keys of one label's differences, independent of seeds: what the registry matches."""
    if label == "_probe":
        return [f"probe {x.get('call')}" + ("" if x.get("soulshale") else " (Paper only)") for x in d]
    if label == "_log":
        return list(d)
    if label.startswith(("api:", "fuzz:")) or label == "fuzzasync" or label.endswith("/calls"):
        kind = re.sub(r":.*$", "", label) if ":" in label else ("fuzzasync" if label == "fuzzasync" else "calls")
        scen = scenario_key(label) if label.endswith("/calls") else "story"
        out = []
        for x in d:
            if x.get("kind") == "known":
                continue
            if x.get("paper") == "different call sequence" or x.get("call") in ("_count", "_answer"):
                out.append(f"call {kind} sequence" if scen == "story" else f"answer {scen} sequence")
            else:
                out.append(f"answer {scen} {x['call']}" if x.get("answer") else f"call {kind} {x.get('call', '?')}")
        return out
    scen = scenario_key(label)
    part = label.rsplit("/", 1)[-1]
    if part == "events":
        out = []
        for x in d:
            kind = x.get("kind")
            if kind == "known":
                continue
            if kind == "fields":
                out.append(f"events {scen} fields {x.get('event')} {','.join(sorted(x.get('fields', {})))}")
            elif kind in ("missing", "extra"):
                out += [f"events {scen} {kind} {e}" for e in x.get("events", [])]
            elif kind == "inside":
                out.append(f"events {scen} inside {x.get('call')}")
            elif kind == "async":
                p, q = collections.Counter(x["paper"]), collections.Counter(x["soulshale"])
                names = (p - q) + (q - p)
                out.append(f"events {scen} async {','.join(sorted(names))}")
            else:
                out.append(f"events {scen} {kind}")
        return out
    if isinstance(d, dict):
        return [f"{part} {scen} {re.sub(r'^[0-9]+[.]', '', k)}" for k in d]
    return [f"{part} {scen}"]


def divergences(diffs, known):
    """The differences no registered pattern matches: {key: first label}."""
    out = {}
    for label, d in diffs.items():
        for key in divergence_keys(label, d):
            if key not in out and not any(rx.search(key) for rx, _ in known):
                out[key] = label
    return out


# ---------------------------------------------------------------- report

def short(v, n=400):
    return st.short(v, n)


def report(args, paper, soul, diffs, unregistered):
    cov = paper.results.get("_coverage") or {}
    scov = soul.results.get("_coverage") or {}
    # The API methods each run invoked on Soulshale (scripts/api-coverage.sh --audit): before the
    # stories (the fixed scenarios, the battery, the random calls) and in all.
    for name, label in (("covered-before.txt", "_coverage"), ("covered.txt", "_coverage_stories")):
        keys = (soul.results.get(label) or scov).get("keys") or []
        with open(os.path.join(args.out, name), "w") as fh:
            fh.write("".join(k + "\n" for k in keys))
    stories_cov = soul.results.get("_coverage_stories") or {}
    scen = [k[:-7] for k in paper.results if k.endswith("/events") and not k.startswith("_")]
    differing = sorted({k.rsplit("/", 1)[0] for k, v in diffs.items() if "/" in k and not k.startswith("_")
                        and not (isinstance(v, list) and all(isinstance(x, dict) and x.get("kind") == "known" for x in v))})
    known = sum(1 for v in diffs.values() if isinstance(v, list) for x in v if isinstance(x, dict) and x.get("kind") == "known")
    calls = 0
    for k, v in paper.results.items():
        if k.startswith(("api:", "fuzz:")) or k == "fuzzasync":
            calls += len(v) if isinstance(v, list) else 0
    by_call = {}
    for k, v in diffs.items():
        if k.startswith(("api:", "fuzz:")) or k == "fuzzasync" or k.endswith("/calls"):
            for d in v:
                if d.get("kind") == "known":
                    continue
                key = re.sub(r"^\w+\.", lambda m: m.group(0), d.get("call") or "?")
                by_call.setdefault(key, []).append((k, d))
    events_compared = sum(len(r.get("events", [])) for k, r in paper.results.items()
                          if k.endswith("/events") and isinstance(r, dict))
    summary = {
        "scenarios": len(scen), "scenarios_differing": len(differing), "known_differences": known,
        "events_recorded_paper": events_compared,
        "event_types_registered": cov.get("events_registered"),
        "event_types_seen_paper": len(cov.get("events_seen", [])),
        "event_types_seen_soulshale": len(scov.get("events_seen", [])),
        "api_methods": cov.get("methods"), "api_methods_callable": cov.get("callable"),
        "api_methods_covered": cov.get("covered"), "api_calls": calls,
        "api_signatures_differing": len(by_call),
        "api_methods_invoked_soulshale": len(scov.get("keys") or []),
        "api_methods_invoked_soulshale_with_stories": len(stories_cov.get("keys") or []) or None,
        "unregistered_divergences": len(unregistered),
        "paper_error": paper.error, "soulshale_error": soul.error,
        "paper_faults": paper.faults or None, "soulshale_faults": soul.faults or None,
        "paper_bot_kicks": paper.kicks or None, "soulshale_bot_kicks": soul.kicks or None,
    }
    with open(os.path.join(args.out, "report.json"), "w") as fh:
        json.dump({"summary": summary, "unregistered": unregistered, "diffs": diffs, "paper": paper.results, "soulshale": soul.results,
                   "paper_errors": paper.errors, "soulshale_errors": soul.errors}, fh, indent=1, ensure_ascii=False)
    lines = [f"# Behaviour comparison (Paper {args.paper_version} vs. Soulshale)", "",
             ", ".join(f"{k}: {v}" for k, v in summary.items() if v is not None), "",
             f"## Unregistered divergences: {len(unregistered)}", "",
             "Not in the registry (" + os.path.relpath(args.known) + "): fix them or register them with a ticket.", ""]
    lines += [f"- `{k}` (first in {v})" for k, v in sorted(unregistered.items())]
    for name, side in (("Paper", paper), ("Soulshale", soul)):
        if side.faults:
            lines += ["", f"## Commands without an answer on {name}: nothing was measured", ""] + [f"- `{e}`" for e in side.faults]
    lines += ["", "## Answers not compared (IGNORE_CALLS)", ""]
    lines += [f"- {n}×: {why}" for why, n in LEFT_OUT.most_common()] or ["- none"]
    lines += probe_report(paper, soul, diffs)
    lines += ["",
             "## API calls that differ (by method, most first)", "",
             "| Method | Differences | First in segment | Example (args → Paper / Soulshale) |", "|---|---|---|---|"]
    for key, items in sorted(by_call.items(), key=lambda kv: (-sum(1 for _, d in kv[1] if d.get("first", True)), kv[0])):
        d = items[0][1]
        lines.append(f"| {key} | {len(items)} | {sum(1 for _, x in items if x.get('first', True))} | "
                     f"{short(d.get('args'), 120)} → {short(d.get('paper'), 160)} / {short(d.get('soulshale'), 160)} |")
    lines += ["", "## Scenarios", ""]
    for name in differing:
        lines.append(f"### {name}")
        lines.append("")
        for part in ("events", "state", "chat", "calls", "error"):
            d = diffs.get(f"{name}/{part}")
            if not d:
                continue
            if part == "events":
                for x in d:
                    lines.append(f"- {x['kind']}: {short({k: v for k, v in x.items() if k != 'kind'}, 1200)}")
            elif part == "state":
                for k, (x, y) in d.items():
                    lines.append(f"- state {k}: Paper `{short(x, 600)}` / Soulshale `{short(y, 600)}`")
            else:
                lines.append(f"- {part}: {short(d, 1500)}")
        lines.append("")
    lines += ["## Errors in the logs", "", "Paper:", ""] + [f"- `{short(e, 300)}`" for e in paper.errors] + \
             ["", "Soulshale:", ""] + [f"- `{short(e, 300)}`" for e in soul.errors]
    with open(os.path.join(args.out, "report.md"), "w") as fh:
        fh.write("\n".join(lines) + "\n")
    print(json.dumps(summary))
    print(f"report: {os.path.join(args.out, 'report.md')}")


def probe_report(paper, soul, diffs):
    """Report sections of the listener probe, the log guard and which event classes the run fired."""
    lines = ["", "## Listener probe: calls only one server rejected inside an event", "",
             "Reads and harmless writes of each synchronous event's objects (examples/behave Probe.java); "
             "Paper allows them on its main thread.", ""]
    lines += [f"- `{x.get('call')}`: Paper {x.get('paper')}×, Soulshale {x.get('soulshale')}× at `{short(x.get('at'), 400)}`"
              for x in diffs.get("_probe", [])] or ["- none"]
    lines += ["", "## Log guard: owner rejections and throwing listeners only in Soulshale's log", ""]
    lines += [f"- `{k}`: `{short(v, 300)}`" for k, v in sorted(diffs.get("_log", {}).items())] or ["- none"]
    cov = paper.results.get("_coverage_stories") or paper.results.get("_coverage") or {}
    scov = soul.results.get("_coverage_stories") or soul.results.get("_coverage") or {}
    registered = set(cov.get("events_registered_names") or [])
    seen_p, seen_s = set(cov.get("events_seen") or []), set(scov.get("events_seen") or [])
    probed = (soul.results.get("_probe") or {}).get("probed") or {}
    lines += ["", "## Event coverage", "",
              f"{len(registered)} event classes listened to; Paper fired {len(seen_p)}, Soulshale {len(seen_s)}; "
              f"the probe ran in {len(probed)} on Soulshale ({sum(probed.values())} events).", "",
              "Fired on Paper, not on Soulshale: " + (", ".join(sorted(seen_p - seen_s)) or "none"), "",
              "Fired on Soulshale, not on Paper: " + (", ".join(sorted(seen_s - seen_p)) or "none"), "",
              "Fired on neither (no scenario drives them yet): " + (", ".join(sorted(registered - seen_p - seen_s)) or "none")]
    return lines


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--server", required=True)
    ap.add_argument("--ready", default=st.pt.READY, help="regular expression of the host's log line once it runs")
    ap.add_argument("--loadbot", required=True)
    ap.add_argument("--layer", required=True)
    ap.add_argument("--probe", required=True, help="the OpenBukkitBehave jar")
    ap.add_argument("--paper", required=True)
    ap.add_argument("--paper-version", default="", help="its Minecraft version (for the report)")
    ap.add_argument("--java-home", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--cache", required=True)
    ap.add_argument("--port", type=int, default=30880)
    ap.add_argument("--only", default="", help="comma separated scenario names, * for any part (no API battery, no random calls)")
    ap.add_argument("--only-fuzz", default="", help="only this random seed")
    ap.add_argument("--no-scenarios", action="store_true", help="only the API battery and the random calls")
    ap.add_argument("--seed", type=int, default=1)
    ap.add_argument("--seeds", type=int, default=6)
    ap.add_argument("--calls", type=int, default=400)
    ap.add_argument("--stories", type=int, help="seeded connected scenarios (story-<seed>-<n>), 0: none (default: 6, "
                                                "with --only, --only-fuzz and --no-scenarios none)")
    ap.add_argument("--jobs", type=int, default=1, help="pairs of servers that share the scenarios (two ports and "
                                                        "about 2 GiB of memory each)")
    ap.add_argument("--story-length", type=int, default=6, help="links of each story")
    ap.add_argument("--no-restart", dest="restart", action="store_false",
                    help="no save, stop and start again before the last scenario")
    ap.add_argument("--known", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "behave-known.txt"),
                    help="the registered divergences (see there); any other one fails the run")
    ap.add_argument("--start-timeout", type=int, default=240)
    ap.add_argument("--preload", default="", help="LD_PRELOAD of the test servers and bots")
    ap.add_argument("--mojang", nargs=2, metavar=("VERSION", "JAR"), help="Mojang's server jar for Paper's launcher")
    args = ap.parse_args()
    st.pt.run_gate()
    st.pt.CACHE_DIR = args.cache
    os.makedirs(args.out, exist_ok=True)
    scenarios = bs.SCENARIOS + hand_items.DAILY
    if args.only:
        wanted = args.only.split(",")
        scenarios = [s for s in bs.SCENARIOS + hand_items.ALL if any(fnmatch.fnmatchcase(s["name"], w) for w in wanted)]
    args.paper_template = st.paper_template(args)
    args.soulshale_template = st.soulshale_template(args)
    if args.mojang:
        # Soulshale keeps Mojang's jar for plugins (the layer's English texts) in its cache.
        sha = os.path.basename(os.path.dirname(args.mojang[1]))
        kept = os.path.join(args.soulshale_template, "cache", "vanilla", f"server-{sha}.jar")
        if os.path.isdir(os.path.dirname(kept)) and not os.path.exists(kept):
            shutil.copy2(args.mojang[1], kept)
    if args.preload:
        # The test servers and bots only, not the downloads of the templates above.
        os.environ["LD_PRELOAD"] = args.preload
    if args.stories is None:
        args.stories = 0 if args.only or args.only_fuzz or args.no_scenarios else 6
    stories = bs.stories(args.seed, args.stories, args.story_length)
    STORY_PARTS.update({sc["name"]: sc["parts"] for sc in stories})
    args.aborted, args.starting = threading.Event(), threading.Semaphore(2)
    for name in ("report.md", "report.json", "covered-before.txt", "covered.txt"):
        if os.path.exists(os.path.join(args.out, name)):
            os.remove(os.path.join(args.out, name))
    parts = [[]] if args.only_fuzz or args.no_scenarios else split(scenarios, args.jobs)
    sides = {"paper": [], "soulshale": []}
    threads = []
    for n, part in enumerate(parts):
        rest = n == len(parts) - 1
        for offset, (kind, of_kind) in enumerate(sides.items()):
            of_kind.append(Side(kind, args, args.port + 2 * n + offset, n))
            threads.append(threading.Thread(target=run_side, args=(of_kind[-1], args, part, stories if rest else (), rest)))
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    paper, soul = Joined(sides["paper"]), Joined(sides["soulshale"])
    if args.aborted.is_set():
        total = len(scenarios) * (not args.only_fuzz and not args.no_scenarios) + len(stories) * (not args.only_fuzz)
        sys.exit("FAILED: aborted, nothing compared: " + "; ".join(
            f"{name} ran {side.ran} of {total} scenarios, {side.error or 'finished'}"
            for name, side in (("Paper", paper), ("Soulshale", soul))))
    diffs = compare(paper, soul)
    # Log guard: owner rejections and throwing listeners only Soulshale's log has.
    log_only = thread_guard.unregistered(soul.log_findings, paper.log_findings, [])
    if log_only:
        diffs["_log"] = log_only
    unregistered = divergences(diffs, load_known(args.known))
    report(args, paper, soul, diffs, unregistered)
    failed = [f"{name} run failed: {side.error}" for name, side in (("Paper", paper), ("Soulshale", soul)) if side.error]
    for name, side in (("Paper", paper), ("Soulshale", soul)):
        broken = side.faults + [f"{k}: {v}" for k, v in side.results.items() if k.endswith("/error")]
        if broken:
            failed.append(f"{len(broken)} commands without an answer on {name} (report.md): " + "; ".join(broken[:5]))
    failed += [f"{name} bot kicked in {k}" for name, side in (("Paper", paper), ("Soulshale", soul)) for k in side.kicks]
    if unregistered:
        failed.append(f"{len(unregistered)} unregistered divergences (report.md; fix them or register them in "
                      f"{os.path.relpath(args.known)})")
    if failed:
        sys.exit("FAILED: " + "; ".join(failed))


if __name__ == "__main__":
    main()
