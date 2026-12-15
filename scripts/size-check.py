#!/usr/bin/env python3
"""Compares what two builds of the library add to an R8-minified app.

Reads the six release APKs that scripts/size-check.sh builds (jdk11 and jdk8,
each without the library, with the current one and with the reference one),
prints a Markdown table, and exits 1 if the library grew by more than the
approved percentage or if a self-check shows that the measurement is not
measuring the library.

    python3 scripts/size-check.py [--reference-sha SHA] [--approved PCT]
"""

import argparse
import re
import sys
import zipfile
from pathlib import Path

OUT = Path(__file__).resolve().parent.parent / "size-check" / "build" / "outputs"
JDKS = ("jdk11", "jdk8")
LIBS = ("without", "current", "reference")

# The measured library must be at least this big, or what was measured was
# not the library (for example, its consumer R8 rules were not applied and
# R8 removed most of it).
MIN_ADDED_BYTES = 200_000

LOGGER = b"Lch/qos/logback/classic/Logger;"
LIBRARY_PREFIXES = (b"Lch/qos/logback/", b"Lorg/slf4j/")


def find_apk(jdk, lib):
    apks = sorted((OUT / "apk" / (jdk + lib.capitalize()) / "release").glob("*.apk"))
    if len(apks) != 1:
        raise SystemExit(f"error: expected one release APK for {jdk}/{lib} under {OUT}/apk, found {len(apks)}")
    return apks[0]


def dex_entries(apk):
    """The uncompressed bytes of every classes*.dex in the APK."""
    with zipfile.ZipFile(apk) as z:
        return [(i.filename, z.read(i)) for i in z.infolist() if re.fullmatch(r"classes\d*\.dex", i.filename)]


def pct(growth, limit):
    """The growth with two decimals, or more if two would round it to the limit."""
    for places in (2, 4, 6):
        text = f"{growth:.{places}f}"
        if float(text) > limit:
            break
    return text + "%"


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--reference-sha", default="unknown")
    parser.add_argument("--approved", type=float, required=True, help="approved growth, percent")
    args = parser.parse_args()

    errors = []
    sizes = {}  # (jdk, lib) -> total uncompressed dex bytes
    for jdk in JDKS:
        for lib in LIBS:
            apk = find_apk(jdk, lib)
            entries = dex_entries(apk)
            if not entries:
                errors.append(f"{jdk}/{lib}: {apk.name} contains no classes*.dex")
                sizes[(jdk, lib)] = 0
                continue
            sizes[(jdk, lib)] = sum(len(data) for _, data in entries)

            mapping = OUT / "mapping" / f"{jdk}{lib.capitalize()}Release" / "mapping.txt"
            if not mapping.is_file():
                errors.append(f"{jdk}/{lib}: no R8 mapping.txt at {mapping}; R8 did not run, so the APK is not minified")

            if lib == "without":
                for _, data in entries:
                    for prefix in LIBRARY_PREFIXES:
                        if prefix in data:
                            errors.append(
                                f"{jdk}/without: the DEX contains {prefix.decode()}, so the library leaked "
                                "into the app that is supposed to have none; added() would be too small")
            elif not any(LOGGER in data for _, data in entries):
                errors.append(
                    f"{jdk}/{lib}: the DEX does not contain {LOGGER.decode()}; the library is missing "
                    "from the app (dropped from the build, or R8 removed it)")

    rows = []
    for jdk in JDKS:
        base = sizes[(jdk, "without")]
        added_current = sizes[(jdk, "current")] - base
        added_reference = sizes[(jdk, "reference")] - base
        if added_reference < MIN_ADDED_BYTES:
            errors.append(
                f"{jdk}: the reference library adds only {added_reference:,} bytes, below the floor of "
                f"{MIN_ADDED_BYTES:,}; the library was not measured (were its consumer R8 rules applied?)")
            growth = None
        else:
            growth = (added_current / added_reference - 1) * 100
        rows.append((jdk, base, added_current, added_reference, growth))

    print("## Size of a minified app")
    print()
    print(f"What the library adds to an R8-minified app (uncompressed DEX bytes), against reference `{args.reference_sha}`.")
    print()
    print("| jdk | without library | added by current | added by reference | growth |")
    print("|---|---:|---:|---:|---:|")
    for jdk, base, cur, ref, growth in rows:
        g = "n/a" if growth is None else f"{growth:+.1f}%"
        print(f"| {jdk} | {base:,} | {cur:,} | {ref:,} | {g} |")
    print()
    print(f"Approved growth: {args.approved:g}%.")

    for jdk, _, _, _, growth in rows:
        if growth is not None and growth > args.approved:
            errors.append(f"{jdk}: the library grew by {pct(growth, args.approved)}, more than the approved {args.approved:g}%. "
                          "If that is intended, the owner raises approvedGrowthPct in size-check/reference.properties.")
    if errors:
        print()
        print("**Failed:**")
        print()
        for e in errors:
            print(f"- {e}")
        print("Size check FAILED", file=sys.stderr)
        for e in errors:
            print(f"  {e}", file=sys.stderr)
        return 1
    print()
    print("Within the approved growth.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
