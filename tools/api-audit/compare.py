"""Compare two scan.py outputs, retaining Kotlin bridges and default-argument calls."""

import argparse
from collections import Counter
from contextlib import contextmanager
import csv
from itertools import groupby
from pathlib import Path
import sys

HIDDEN = {"INTERNAL", "LOCAL", "PRIVATE", "PRIVATE_TO_THIS", "SYNTHETIC"}
PUBLIC, STATIC, FINAL, INTERFACE, ABSTRACT, SYNTHETIC = 1, 8, 16, 512, 1024, 4096


@contextmanager
def inventory(directory):
    """The scanner writes one contiguous block per JAR. Keep only one pair in memory."""
    with (directory / "descriptors.tsv").open(encoding="utf8", newline="") as stream:
        rows = (row for row in csv.reader(stream, delimiter="\t") if row)
        yield ((name, {tuple(r[3:7]): r for r in group})
               for name, group in groupby(rows, lambda r: r[1]))


def public_candidate(row, classes):
    _, _, _, owner, _, name, _, access, owner_visibility, member_visibility = row
    if owner_visibility in HIDDEN or member_visibility in HIDDEN:
        return False
    # Compiler accessors are separate from API bridges such as copy$default and @JvmStatic.
    if int(access) & SYNTHETIC and name.startswith("access$"):
        return False
    while "$" in owner:
        owner = owner.rsplit("$", 1)[0]
        parent = classes.get((owner, "class", "-", "-"))
        if parent and parent[8] in HIDDEN:
            return False
    return True


def incompatibility(old, new):
    if new is None:
        return "removed"
    a, b = int(old[7]), int(new[7])
    if (a ^ b) & STATIC:
        return "static"
    if a & PUBLIC and not b & PUBLIC:
        return "protected"
    if not a & FINAL and b & FINAL:
        return "final"
    if old[4] != "field":
        if (a ^ b) & INTERFACE:
            return "interface"
        if not a & ABSTRACT and b & ABSTRACT:
            return "abstract"
    return ""


def compare(before, after, out):
    out.mkdir(parents=True, exist_ok=True)
    total = Counter()
    with inventory(before) as old, inventory(after) as new, \
            (out / "compatibility.tsv").open("w", encoding="utf8", newline="") as summary, \
            (out / "changes.tsv").open("w", encoding="utf8", newline="") as report:
        counts = csv.writer(summary, delimiter="\t")
        changes = csv.writer(report, delimiter="\t")
        columns = "old new candidates added hidden_changed review".split()
        counts.writerow(["jar", *columns])
        changes.writerow("scope change family jar source owner kind name descriptor access owner_vis member_vis".split())
        processed = set()
        for name, baseline in old:
            other, current = next(new, (None, None))
            if name != other or name in processed:
                raise ValueError(f"Expected one ordered block for {name}, got {other}")
            processed.add(name)
            stats = Counter(old=len(baseline), new=len(current), added=len(current.keys() - baseline.keys()))
            for signature, row in baseline.items():
                candidate = public_candidate(row, baseline)
                stats["candidates"] += int(candidate)
                now = current.get(signature)
                reason = incompatibility(row, now)
                if not reason and candidate and not public_candidate(now, current):
                    reason = "visibility"
                if reason:
                    scope = "review" if candidate else "hidden_changed"
                    changes.writerow([scope, reason, *row])
                    stats[scope] += 1
            counts.writerow([name, *(stats[c] for c in columns)])
            total.update(stats)
        if not processed or next(new, None) is not None:
            raise ValueError("Empty or inconsistent artifact sets")
    print(f"{len(processed)} artifacts, " + ", ".join(f"{c}={total[c]}" for c in columns))
    return total["review"]


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    parser.add_argument("out", type=Path)
    args = parser.parse_args()
    sys.exit(1 if compare(args.before, args.after, args.out) else 0)
