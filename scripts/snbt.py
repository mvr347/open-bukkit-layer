"""Entity and block data as `data get` prints it."""
import re

# Keys Paper and CraftBukkit add to entity data for their own bookkeeping (spawn origin, ticks
# lived, update level, awareness): not Vanilla's, not compared.
PAPER_KEYS = re.compile(r"^(Bukkit|Paper|Spigot)\.|^(Paper|bukkit)$|^WorldUUID(Most|Least)$")


def parse_snbt(s):
    """Vanilla's SNBT as Python values (compounds as dicts, numbers as their text)."""
    pos = 0

    def ws():
        nonlocal pos
        while pos < len(s) and s[pos] in " \n\t":
            pos += 1

    def string():
        nonlocal pos
        q = s[pos]
        pos += 1
        out = []
        while s[pos] != q:
            if s[pos] == "\\":
                pos += 1
            out.append(s[pos])
            pos += 1
        pos += 1
        return "".join(out)

    def value():
        nonlocal pos
        ws()
        c = s[pos]
        if c == "{":
            pos += 1
            out = {}
            ws()
            while s[pos] != "}":
                key = string() if s[pos] in "\"'" else bare()
                ws()
                pos += 1  # ':'
                out[key] = value()
                ws()
                if s[pos] == ",":
                    pos += 1
                    ws()
            pos += 1
            return out
        if c == "[":
            pos += 1
            if s[pos:pos + 2] in ("I;", "L;", "B;"):
                pos += 2
            out = []
            ws()
            while s[pos] != "]":
                out.append(value())
                ws()
                if s[pos] == ",":
                    pos += 1
                    ws()
            pos += 1
            return out
        if c in "\"'":
            return string()
        return bare()

    def bare():
        nonlocal pos
        start = pos
        while pos < len(s) and s[pos] not in ",:}] \n":
            pos += 1
        return s[start:pos]

    return value()
