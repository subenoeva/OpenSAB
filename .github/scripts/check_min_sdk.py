"""Fails if the app uses something of Java or Android that its oldest supported Android does not have.

The modules without Android compile against the JDK, which has more than a phone does, and lint does not
look at them. This looks at what ends up in the APK, once D8 has replaced what it knows how to, against
the list of which version each thing came with that every Android SDK platform brings.

Usage: check_min_sdk.py <folder of the APK> <api-versions.xml>
"""
import json
import re
import struct
import sys
import zipfile
from collections import defaultdict
from pathlib import Path
from xml.etree import ElementTree

OWN = "com/opensab/"
PLATFORM = re.compile(r"(java|javax|android|dalvik|org/json|org/xml|org/w3c)/")

# Only reached from a caller that has asked for the version. A class named ApiNNImpl needs no line here.
GUARDED_BY_ITS_CALLER = {
    "com/opensab/app/source/message/AndroidSimQueries.isInUse",
    "com/opensab/app/ui/safety/SosFrameKt.withCorners",
}


def level(text):
    return int(float(text or 1))


def read_platform(path):
    """Class name to when it came, what it extends and when each member came."""
    platform = {}
    for _, element in ElementTree.iterparse(path):
        if element.tag != "class":
            continue
        since = level(element.get("since"))
        parents, members = [], {}
        for child in element:
            if child.tag in ("method", "field"):
                members[child.get("name")] = max(since, level(child.get("since")))
            elif child.tag in ("extends", "implements"):
                parents.append((child.get("name"), level(child.get("since"))))
        platform[element.get("name")] = (since, parents, members)
        element.clear()
    return platform


def instruction_sizes():
    """In units of 16 bits, by opcode."""
    sizes = [1] * 256
    for first, last, size in (
        (0x02, 0x02, 2), (0x03, 0x03, 3), (0x05, 0x05, 2), (0x06, 0x06, 3), (0x08, 0x08, 2), (0x09, 0x09, 3),
        (0x13, 0x13, 2), (0x14, 0x14, 3), (0x15, 0x16, 2), (0x17, 0x17, 3), (0x18, 0x18, 5), (0x19, 0x1A, 2),
        (0x1B, 0x1B, 3), (0x1C, 0x1C, 2), (0x1F, 0x20, 2), (0x22, 0x23, 2), (0x24, 0x26, 3), (0x29, 0x29, 2),
        (0x2A, 0x2C, 3), (0x2D, 0x3D, 2), (0x44, 0x6D, 2), (0x6E, 0x72, 3), (0x74, 0x78, 3), (0x90, 0xAF, 2),
        (0xD0, 0xE2, 2), (0xFA, 0xFB, 4), (0xFC, 0xFD, 3), (0xFE, 0xFF, 2),
    ):
        sizes[first:last + 1] = [size] * (last - first + 1)
    return sizes


SIZES = instruction_sizes()


def uleb(data, at):
    value = shift = 0
    while True:
        byte = data[at]
        at += 1
        value |= (byte & 0x7F) << shift
        if byte < 0x80:
            return value, at
        shift += 7


class Dex:
    """https://source.android.com/docs/core/runtime/dex-format"""

    def __init__(self, data):
        self.data = data
        (_, self.strings, _, self.types, _, self.protos, _, self.fields, _, self.methods,
         self.class_count, self.classes) = struct.unpack_from("<12I", data, 56)

    def string(self, index):
        start = struct.unpack_from("<I", self.data, self.strings + 4 * index)[0]
        _, start = uleb(self.data, start)
        return self.data[start:self.data.index(0, start)].decode("utf-8", "replace")

    def type(self, index):
        return self.string(struct.unpack_from("<I", self.data, self.types + 4 * index)[0])

    def type_list(self, at):
        if not at:
            return []
        count = struct.unpack_from("<I", self.data, at)[0]
        return [self.type(index) for index in struct.unpack_from(f"<{count}H", self.data, at + 4)]

    def field(self, index):
        owner, _, name = struct.unpack_from("<HHI", self.data, self.fields + 8 * index)
        return self.type(owner), self.string(name)

    def method(self, index):
        owner, proto, name = struct.unpack_from("<HHI", self.data, self.methods + 8 * index)
        _, returned, taken = struct.unpack_from("<III", self.data, self.protos + 12 * proto)
        return self.type(owner), f"{self.string(name)}({''.join(self.type_list(taken))}){self.type(returned)}"

    def read_classes(self):
        """Name, parents, members and, by method, where its code is."""
        for position in range(self.class_count):
            name, _, parent, interfaces, _, _, content, _ = struct.unpack_from("<8I", self.data, self.classes + 32 * position)
            parents = self.type_list(interfaces) + ([self.type(parent)] if parent != 0xFFFFFFFF else [])
            members, code = set(), {}
            if content:
                counts, at = [], content
                for _ in range(4):
                    count, at = uleb(self.data, at)
                    counts.append(count)
                for kind, count in enumerate(counts):
                    index = 0
                    for _ in range(count):
                        step, at = uleb(self.data, at)
                        index += step
                        _, at = uleb(self.data, at)
                        member = (self.field if kind < 2 else self.method)(index)[1]
                        members.add(member)
                        if kind >= 2:
                            code[member], at = uleb(self.data, at)
            yield self.type(name)[1:-1], [p[1:-1] for p in parents], members, code

    def uses(self, at):
        """What the code at [at] names: (class, member), or (class, None) for the class alone."""
        size = struct.unpack_from("<I", self.data, at + 12)[0]
        units = struct.unpack_from(f"<{size}H", self.data, at + 16)
        here = 0
        while here < size:
            unit = units[here]
            code = unit & 0xFF
            if unit == 0x100:
                here += units[here + 1] * 2 + 4
            elif unit == 0x200:
                here += units[here + 1] * 4 + 2
            elif unit == 0x300:
                here += (units[here + 1] * (units[here + 2] | units[here + 3] << 16) + 1) // 2 + 4
            else:
                if 0x52 <= code <= 0x6D:
                    yield self.field(units[here + 1])
                elif 0x6E <= code <= 0x78 and code != 0x73:
                    yield self.method(units[here + 1])
                elif code in (0x1C, 0x1F, 0x20, 0x22, 0x23):
                    yield self.type(units[here + 1]).lstrip("["), None
                here += SIZES[code]


def main(folder, versions):
    build = json.loads((Path(folder) / "output-metadata.json").read_text())
    oldest = build["minSdkVersionForDexing"]
    platform = read_platform(versions)
    app, uses, asks_version = {}, defaultdict(set), set()
    with zipfile.ZipFile(Path(folder) / build["elements"][0]["outputFile"]) as apk:
        for entry in apk.namelist():
            if not re.fullmatch(r"classes\d*\.dex", entry):
                continue
            dex = Dex(apk.read(entry))
            for name, parents, members, code in dex.read_classes():
                app[name] = parents, members
                if not name.startswith(OWN):
                    continue
                for method, at in code.items():
                    # What is written inside a function is compiled as function$lambda$0 or function$inner.
                    caller = f"{name}.{method.split('(')[0].split('$')[0]}"
                    for owner, member in dex.uses(at) if at else ():
                        if member == "SDK_INT":
                            asks_version.add(caller)
                        if owner.startswith("L"):
                            uses[owner[1:-1], member].add(caller)

    def since(owner, member):
        """The first version with it, or None if there is none."""
        if owner in platform:
            came, parents, members = platform[owner]
            found = [members[member]] if member in members else []
            found += [max(at, inherited) for parent, at in parents if (inherited := since(parent, member))]
            return came if member is None else min(found, default=None)
        parents, members = app.get(owner, ((), ()))
        if member in members or (member is None and owner in app):
            return 1
        return min(filter(None, (since(parent, member) for parent in parents)), default=None)

    def is_guarded(caller):
        return caller in asks_version or caller in GUARDED_BY_ITS_CALLER or re.search(r"\$Api\d+Impl\b", caller)

    failures = []
    for (owner, member), callers in uses.items():
        came = since(owner, member)
        if came is None:
            # The list leaves out the class both builders share, which has always been there.
            if not PLATFORM.match(owner) or owner in ("java/lang/StringBuilder", "java/lang/StringBuffer"):
                continue
        elif came <= oldest:
            continue
        for caller in sorted(callers):
            if not is_guarded(caller):
                failures.append(f"{caller}: {owner}.{member or ''} {f'came with API {came}' if came else 'is not in Android'}")

    own = sum(name.startswith(OWN) for name in app)
    if own == 0 or not platform:
        sys.exit("Nothing was looked at: the APK or the list of versions is not what it was.")
    print(f"{own} classes, {len(uses)} uses, {len(failures)} not in API {oldest}")
    if failures:
        sys.exit("\n".join(sorted(failures)))


if __name__ == "__main__":
    main(*sys.argv[1:])
