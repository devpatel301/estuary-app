#!/usr/bin/env python3
"""Checks that Android can load every class of an APK: no class may extend, or implement, a
package-private class or interface of another package. Android refuses such a class
(IllegalAccessError) and the app crashes when it's first used. R8 made one in 0.3.0 (it moved
part of Kotlin's StringsKt to another package), which crashed at start.

Reads `dexdump` output (without -d) of the APK's classes*.dex files:

    ci/check-apk.py classes.txt classes2.txt …

Exits 1, listing the classes, if it finds any.
"""
import re
import sys

DESCRIPTOR = re.compile(r"^\s*Class descriptor\s*:\s*'L([^;]+);'")
FLAGS = re.compile(r"^\s*Access flags\s*:\s*0x([0-9a-f]+)")
SUPERCLASS = re.compile(r"^\s*Superclass\s*:\s*'L([^;]+);'")
INTERFACE = re.compile(r"^\s*#\d+\s*:\s*'L([^;]+);'\s*$")
ACC_PUBLIC = 0x1


def read(paths):
    """Each class's access flags and superclass, and the interfaces each class implements."""
    classes = {}
    interfaces = {}
    for path in paths:
        name = access = None
        in_interfaces = False
        with open(path, encoding="utf-8", errors="replace") as dump:
            for line in dump:
                match = DESCRIPTOR.match(line)
                if match:
                    name, access, in_interfaces = match.group(1), None, False
                    continue
                if name is None:
                    continue
                match = FLAGS.match(line)
                if match and access is None:
                    access = int(match.group(1), 16)
                    continue
                match = SUPERCLASS.match(line)
                if match:
                    classes[name] = (access or 0, match.group(1))
                    continue
                if line.strip().startswith("Interfaces"):
                    in_interfaces = True
                    continue
                if in_interfaces:
                    match = INTERFACE.match(line)
                    if match:
                        interfaces.setdefault(name, []).append(match.group(1))
                        continue
                    in_interfaces = False
                    name = None
    return classes, interfaces


def package(name):
    return name.rsplit("/", 1)[0] if "/" in name else ""


def inaccessible(classes, interfaces):
    """(class, parent) pairs whose parent is package-private in another package."""
    found = []
    parents = [(cls, parent) for cls, (_, parent) in classes.items()]
    parents += [(cls, parent) for cls, names in interfaces.items() for parent in names]
    for cls, parent in parents:
        # Classes outside the APK (the Android framework) are public.
        if parent in classes and not classes[parent][0] & ACC_PUBLIC and package(cls) != package(parent):
            found.append((cls, parent))
    return sorted(found)


def main():
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    classes, interfaces = read(sys.argv[1:])
    if not classes:
        sys.exit("no classes found: is this dexdump output?")
    found = inaccessible(classes, interfaces)
    print(f"{len(classes)} classes checked")
    if found:
        print("Android can't load these classes (their parent is package-private elsewhere):")
        for cls, parent in found:
            print(f"  {cls.replace('/', '.')} extends {parent.replace('/', '.')}")
        sys.exit(1)


if __name__ == "__main__":
    main()
