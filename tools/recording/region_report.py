"""Check LocalRegionBenchmark counters and write per-case percentiles as CSV."""

import argparse
from collections import defaultdict, namedtuple
import csv
from pathlib import Path
from statistics import mean, quantiles
from struct import Struct
import sys

from upload_report import add_upload_options, uploads


MODES = "off legacy once field solid mixed standard".split()


def read_rows(folder):
    fields = (folder / "regions.names").read_text(encoding="utf-8").split()
    required = {"trial", "age", "frame", "round", "moving", "count", "mode", "alive", "direct",
                "ns", "bytes", "tickBytes", "workerBytes", "workers", "actionNs", "candidates", "hits",
                "unresolved", "instance_count", "instance_draws", "core_tick", "bridge_sync"}
    if missing := required.difference(fields):
        raise ValueError(f"Missing columns: {sorted(missing)}")
    row = namedtuple("Sample", fields)
    record = Struct(">" + "q" * len(fields))
    frame = 0
    trial = -1
    age = 0
    with (folder / "regions.bin").open("rb") as stream:
        while data := stream.read(record.size):
            if len(data) != record.size:
                raise ValueError("Truncated record in regions.bin")
            sample = row._make(record.unpack(data))
            if trial != sample.trial:
                if sample.trial != trial + 1:
                    raise ValueError(f"Missing trial after {trial}")
                trial += 1
                age = 0
            if sample.age != age:
                raise ValueError(f"Trial {trial}, expected age {age}, got {sample.age}")
            if sample.frame == -1:
                age += 1
            elif sample.frame == frame:
                frame += 1
            else:
                raise ValueError(f"Missing frame {frame}")
            if sample.round >= 0:
                yield sample


def extent(values):
    low, high = min(values), max(values)
    return str(low) if low == high else f"{low}-{high}"


def times(values, prefix):
    values = [v / 1e6 for v in values]
    percentiles = quantiles(values, n=100, method="inclusive") if len(values) > 1 else (values or [0]) * 99
    return {f"{prefix}_p{k}_ms": round(percentiles[k - 1], 5) for k in (50, 95, 99)}


def summarize(rows, check=False, separate=False, check_uploads=False, backend=None):
    check = check or check_uploads or backend is not None
    cases = defaultdict(list)
    trials = defaultdict(int)
    observed = {}
    trial_hits = defaultdict(int)
    trial_frames = defaultdict(int)
    for row in rows:
        if not 0 <= row.mode < len(MODES) or row.moving not in (0, 1):
            raise ValueError(f"Invalid trial flags {row.mode}, {row.moving}")
        mode = MODES[row.mode]
        key = (row.count, row.moving, mode, row.round if separate else "all")
        if row.workerBytes < 0:
            # An idle worker can time out in older recordings. No worker runs for these cases.
            if row.count and row.moving:
                raise ValueError(f"{key} lost a worker during motion")
            row = row._replace(workerBytes=0)
        identity = (row.count, row.moving, mode, row.round)
        if observed.setdefault(row.trial, identity) != identity:
            raise ValueError(f"Trial {row.trial} changed settings")
        cases[key].append(row)
        if row.frame == -1:
            trials[row.trial] += 1
            trial_hits[row.trial] += row.hits
        else:
            trial_frames[row.trial] += 1
        if check:
            direct = 0 if mode == "standard" else row.count
            if row.alive != row.count or row.direct != direct or row.unresolved:
                raise ValueError(f"{key}, age {row.age}: alive={row.alive}, direct={row.direct}, unresolved={row.unresolved}")
            if row.frame >= 0 and row.instance_count != direct:
                raise ValueError(f"{key}, frame {row.frame}: submitted {row.instance_count}, expected {direct}")
    if not cases or set(trials) != set(observed) or len(set(trials.values())) != 1:
        raise ValueError("Missing or unequal measurement windows")
    if check:
        for trial, (count, _, mode, _) in observed.items():
            if trial_frames[trial] < 2:
                raise ValueError(f"Trial {trial} has too few frames")
            if count and mode in ("once", "field", "solid", "mixed") and not trial_hits[trial]:
                raise ValueError(f"Trial {trial} ({count} {mode}) never hit a particle")
        modes = {item[2] for item in observed.values()}
        expected = MODES[:2] if modes == {"off", "legacy", "standard"} else MODES[:-1]
        rounds = max(item[3] for item in observed.values()) + 1
        complete = {(n, m, mode, r) for n in (0, 100000, 200000)
                    for m in (0, 1) for mode in expected for r in range(rounds)}
        complete.update((1000, 0, "standard", r) for r in range(rounds))
        if set(observed.values()) != complete or len(observed) != len(complete):
            raise ValueError("Incomplete or duplicate benchmark cases")
    for (count, moving, mode, run), group in sorted(cases.items()):
        frames = [r for r in group if r.frame >= 0]
        ticks = [r for r in group if r.frame == -1]
        if len(frames) < 2 or not ticks:
            raise ValueError(f"{count} {moving} {mode} has too few samples")
        if check:
            for t in ticks:
                fired = mode in ("legacy", "once", "mixed") and t.age % 12 == 0
                if fired != (t.actionNs > 0) or not 0 <= t.hits <= t.candidates:
                    raise ValueError(f"Trial {t.trial}, age {t.age}: invalid action counters")
        yield {
            "count": count, "moving": moving, "mode": mode, "round": run,
            "trials": len({r.trial for r in ticks}), "ticks": len(ticks), "frames": len(frames),
            **times((r.ns for r in frames), "frame"),
            **times((r.core_tick for r in ticks), "core"),
            **times((r.bridge_sync for r in ticks), "bridge"),
            **times((r.actionNs for r in ticks if r.actionNs), "kick"),
            "bytes_frame": round(mean(r.bytes for r in frames)),
            "main_bytes_tick": round(mean(r.tickBytes for r in ticks)),
            "worker_bytes_tick": round(mean(r.workerBytes for r in ticks)),
            "workers": extent([r.workers for r in ticks]),
            "candidates": sum(r.candidates for r in ticks), "hits": sum(r.hits for r in ticks),
            "unresolved": sum(r.unresolved for r in ticks),
            "alive": extent([r.alive for r in frames]),
            "direct": extent([r.direct for r in frames]),
            "submitted": extent([r.instance_count for r in frames]),
            "draws": extent([r.instance_draws for r in frames]),
            **uploads(frames, (count, moving, mode, run), check_uploads, backend,
                      moving=bool(moving), static=not moving and mode == "off"),
        }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("--check", action="store_true", help="require full counts, hits and resolved constraints")
    parser.add_argument("--rounds", action="store_true", help="separate repetitions")
    add_upload_options(parser)
    args = parser.parse_args()
    try:
        result = list(summarize(read_rows(args.directory), args.check, args.rounds, args.check_uploads, args.backend))
    except (OSError, ValueError, IndexError) as exc:
        parser.error(str(exc))
    writer = csv.DictWriter(sys.stdout, fieldnames=list(result[0]), lineterminator="\n")
    writer.writeheader()
    writer.writerows(result)


if __name__ == "__main__":
    main()
