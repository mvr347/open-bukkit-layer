# SPDX-License-Identifier: Apache-2.0
"""Log guard of the plugin lanes (scripts/behave_test.py, scripts/load_bench.py): every call the
layer rejected for its owner ("not allowed from this thread or task") or its phase ("failed with
status 7", a call from a thread outside any tick) and every listener that threw
("Could not pass event") in a server log becomes a finding with a stable key:

  log owner <call>                   a call rejected for its owner (Ctx.check WRONG_OWNER)
  log phase <call>                   a call rejected in this phase (status 7, e.g. from a network thread)
  log listener <event> <plugin>      a listener that threw (its first log line names the exception)
  log refused <reason> <plugin> <call>  a call another world's owner refused (Paper answers it);
                                     <call> is the host function it was made in (`?` when unnamed)
  log event-write <plugin> <call> <reason>  a change made in an event that reached nothing: Paper prints
                                     no line for one that no longer matters, any other is lost;
                                     "taken" for one whose slot, block or entity the game used first,
                                     which drops the event's later changes as well
  log wait-cycle <call>              a host call that may wait for a world's owner made under a
                                     lock that owner may wait for, or one that waits while another
                                     thread waits for its lock (org.openbukkit.jvm.WaitGuard)

A finding fails the lane unless a pattern of the registry (scripts/behave-known.txt) matches its
key; a finding Paper's log has as well is no divergence.
"""

import re

OWNER = re.compile(r"(?:Exception|Error): ([^:\n]+?): not allowed from this thread or task")
PHASE = re.compile(r"(?:Exception|Error): ([^:\n]+?) failed with status 7\b")
LISTENER = re.compile(r"Could not pass event (\w+) to ([^\s:]+)")
REFUSED = re.compile(r"plugin (\S+): a call on .* was refused \(reason=(\w+).*?(?:; call (\S+))?$")
EVENT_WRITE = re.compile(r"Plugin ([^:]+): a write made in an event(?: \((\S+)\))? failed at the end of the step: (.+)")
EVENT_TAKE = re.compile(r"Plugin ([^:]+): an event changed (\w+).* in the world before the plugin's write applied")
WAIT_CYCLE = re.compile(r"Wait cycle(?: risk)?: thread '[^']*' (?:makes host call|waits \d+ ms in host call) ([\w.]+)")


def findings(text):
    """{key: first log line} of the guarded lines of a server log."""
    out = {}
    for line in text.splitlines():
        for m in OWNER.finditer(line):
            out.setdefault(f"log owner {m.group(1).strip()}", line.strip()[:300])
        for m in PHASE.finditer(line):
            out.setdefault(f"log phase {m.group(1).strip()}", line.strip()[:300])
        m = LISTENER.search(line)
        if m:
            out.setdefault(f"log listener {m.group(1)} {m.group(2)}", line.strip()[:300])
        m = REFUSED.search(line)
        if m:
            out.setdefault(f"log refused {m.group(2)} {m.group(1)} {m.group(3) or '?'}", line.strip()[:300])
        m = EVENT_WRITE.search(line)
        if m:
            out.setdefault(f"log event-write {m.group(1)} {m.group(2) or '?'} {m.group(3).strip()}", line.strip()[:300])
        m = EVENT_TAKE.search(line)
        if m:
            out.setdefault(f"log event-write {m.group(1)} {m.group(2)} taken", line.strip()[:300])
        m = WAIT_CYCLE.search(line)
        if m:
            out.setdefault(f"log wait-cycle {m.group(1)}", line.strip()[:300])
    return out


def unregistered(soulshale, paper, known):
    """The findings of Soulshale's log Paper's has not and no registered pattern matches: {key: line}."""
    return {k: v for k, v in soulshale.items()
            if k not in paper and not any(rx.search(k) for rx, _ in known)}
