"""Summarize LocalInstanceBenchmark output. Only Python's standard library is needed."""

import argparse
from collections import namedtuple
import csv
from itertools import chain
from pathlib import Path
import statistics
import struct
import sys

from upload_report import add_upload_options, uploads


# Use stable windows in LocalInstanceBenchmark. Keep birth, release and camera changes separate.
COMMON = {
    "empty": (15, 100),
    "static": (150, 225),
    "motion": (310, 355),
    "impulse": (355, 400),
    "retarget": (400, 450),
    "behind": (460, 480),
    "return": (490, 510),
    "override": (530, 575),
    "reset": (600, 635),
    "recolor": (660, 705),
}
APPEARANCE = {
    **COMMON,
    "identity": (730, 775),
    "dynamic": (795, 830),
}
# A missing version file identifies the original 789-tick benchmark, including its full handoff.
LAYOUTS = {
    1: (789, {**COMMON, "bridged": (730, 775)}),
    2: (909, {**APPEARANCE, "bridged": (865, 895)}),
    3: (1169, {
        **APPEARANCE,
        "mixed": (845, 890),
        "rejoined": (892, 930),
        "delete_direct": (930, 970),
        "mixed_again": (1000, 1025),
        "delete_mixed": (1025, 1065),
        "bridged": (1120, 1155),
    }),
}
COLUMNS = "tick frame stamp bytes active direct instance_count instance_draws core_tick bridge_sync instance_pack"


def read_rows(folder):
    fields = (folder / "instances.names").read_text(encoding="utf-8").split()
    if not set(COLUMNS.split()).issubset(fields):
        raise ValueError("Missing instance counters in instances.names")
    version_file = folder / "instances.version"
    version = int(version_file.read_text(encoding="utf-8")) if version_file.exists() else 1
    if version not in LAYOUTS:
        raise ValueError(f"Unknown benchmark version {version}")
    row = namedtuple("Sample", fields)
    row.version = version
    record = struct.Struct(">" + "q" * len(fields))
    frame = tick = 0
    with (folder / "instances.bin").open("rb") as stream:
        while data := stream.read(record.size):
            if len(data) != record.size:
                raise ValueError("Truncated record in instances.bin")
            item = row._make(record.unpack(data))
            if item.frame == -1:
                tick += 1
            elif item.frame == frame:
                frame += 1
            else:
                raise ValueError(f"Non-consecutive frame number, expected {frame}")
            if item.tick != tick:
                raise ValueError(f"Non-consecutive tick number, expected {tick}")
            yield item
    end = LAYOUTS[version][0]
    if tick != end:
        raise ValueError(f"Expected ticks 1 through {end}, got {tick}. Check the game log.")


def extent(values):
    low, high = min(values), max(values)
    return str(low) if low == high else f"{low}-{high}"


def summarize(rows, check, check_uploads=False, backend=None):
    check = check or check_uploads or backend is not None
    rows = iter(rows)
    first = next(rows, None)
    if first is None:
        raise ValueError("Missing instance samples")
    windows = LAYOUTS[first.version][1]
    samples = {name: [] for name in windows}
    for row in chain((first,), rows):
        for name, (start, stop) in windows.items():
            if start <= row.tick < stop:
                samples[name].append(row)
                break

    for name, records in samples.items():
        frames = [r for r in records if r.frame >= 0]
        ticks = [r for r in records if r.frame == -1]
        if len(frames) < 2 or not ticks:
            raise ValueError(f"{name} has too few samples")
        if check:
            active = 0 if name == "empty" else 100_000
            if name in ("delete_direct", "delete_mixed"):
                active -= 100
            direct = 0 if name == "bridged" else active
            if name in ("mixed", "mixed_again"):
                direct -= 100
            submitted = 0 if name == "behind" else active
            for r in frames:
                counts = (r.active, r.direct, r.instance_count)
                if counts != (active, direct, submitted):
                    raise ValueError(f"{name} frame {r.frame}, unexpected active/direct/submitted {counts}")

        times = [r.stamp / 1e6 for r in frames]
        percentiles = statistics.quantiles(times, n=100, method="inclusive")
        deltas = [b.tick - a.tick for a, b in zip(frames, frames[1:])]
        yield {
            "phase": name,
            "frames": len(frames),
            "fps": round(1000 * len(frames) / sum(times), 2),
            "client_ticks_s": round(1000 * sum(deltas) / sum(times[1:]), 2),
            "multi_tick_frames": sum(delta > 1 for delta in deltas),
            "p50_ms": round(percentiles[49], 3),
            "p95_ms": round(percentiles[94], 3),
            "p99_ms": round(percentiles[98], 3),
            "max_ms": round(max(times), 3),
            "bytes_per_frame": round(statistics.mean(r.bytes for r in frames)),
            "core_ms_per_tick": round(statistics.median(r.core_tick for r in ticks) / 1e6, 3),
            "bridge_ms_per_tick": round(statistics.median(r.bridge_sync for r in ticks) / 1e6, 3),
            "pack_ms_per_frame": round(statistics.median(r.instance_pack for r in frames) / 1e6, 3),
            "active": extent([r.active for r in frames]),
            "direct": extent([r.direct for r in frames]),
            "submitted": extent([r.instance_count for r in frames]),
            "draws": extent([r.instance_draws for r in frames]),
            **uploads(frames, name, check_uploads, backend, moving=name == "motion", static=name == "static"),
        }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--check", action="store_true", help="require full counts and default visibility settings")
    add_upload_options(parser)
    args = parser.parse_args()
    try:
        result = list(summarize(read_rows(args.directory), args.check, args.check_uploads, args.backend))
    except (OSError, ValueError, ZeroDivisionError) as exc:
        parser.error(str(exc))
    writer = csv.DictWriter(sys.stdout, fieldnames=list(result[0]), lineterminator="\n")
    writer.writeheader()
    writer.writerows(result)


if __name__ == "__main__":
    main()
