"""Compare completed LocalDrawingBenchmark runs from separate client logs."""

import argparse
import csv
import math
from pathlib import Path
import re
import sys


PHASES = {"empty": 0, "ordinary": 1024, "local-static": 1024, "local-spin": 1024, "local-spin-x4": 4096}
METRICS = ("p50_ms", "p95_ms", "bytes_frame")
SAMPLE = re.compile(r"\[PD-CLIENT-BENCH] (\S+) particles=(\d+) frames=(\d+) "
                    r"medianMs=(\S+) p95Ms=(\S+) bytesPerFrame=(\d+)\b")


def read_run(path):
    samples = {}
    started = passed = False
    with path.open(encoding="utf-8", errors="replace") as lines:
        for line in lines:
            if "[PD-CLIENT-SELFTEST] START (benchmark)" in line:
                if started:
                    raise ValueError(f"{path}: multiple runs")
                started = True
            if "[PD-CLIENT-SELFTEST] FAIL" in line:
                raise ValueError(f"{path}: client self-test failed")
            if "[PD-CLIENT-SELFTEST] PASS (benchmark)" in line:
                if not started or passed or list(samples) != list(PHASES):
                    raise ValueError(f"{path}: incomplete or out-of-order drawing benchmark")
                passed = True
            match = SAMPLE.search(line)
            if not match:
                continue
            phase, particles, frames, median, p95, allocated = match.groups()
            if not started or passed or phase in samples or PHASES.get(phase) != int(particles) or int(frames) != 600:
                raise ValueError(f"{path}: invalid sample for {phase}")
            median, p95 = float(median), float(p95)
            if not 0 < median <= p95 < math.inf:
                raise ValueError(f"{path}: invalid frame intervals for {phase}")
            samples[phase] = dict(zip(METRICS, (median, p95, int(allocated))))
    if not passed:
        raise ValueError(f"{path}: missing benchmark PASS")
    return samples


def compare(current, baseline=None, limit=None):
    for phase, sample in current.items():
        row = {"phase": phase, "particles": PHASES[phase], "frames": 600, **sample}
        if baseline is not None:
            failures = []
            for metric, value in sample.items():
                before = baseline[phase][metric]
                row[f"base_{metric}"] = before
                row[f"delta_{metric}_pct"] = round(100 * (value - before) / before, 3) if before else None
                if limit is not None and (value - before) * 100 > before * limit:
                    failures.append(metric)
            if limit is not None:
                row["regressions"] = " ".join(failures)
        yield row


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path)
    parser.add_argument("--baseline", type=Path, help="log from the reference build")
    parser.add_argument("--max-regression-pct", type=float, help="fail on a larger increase in any metric")
    args = parser.parse_args()
    limit = args.max_regression_pct
    if limit is not None and (not args.baseline or not math.isfinite(limit) or limit < 0):
        parser.error("--max-regression-pct requires --baseline and a finite non-negative percentage")
    try:
        rows = list(compare(read_run(args.log), read_run(args.baseline) if args.baseline else None, limit))
    except (OSError, ValueError) as exc:
        parser.error(str(exc))
    writer = csv.DictWriter(sys.stdout, fieldnames=list(rows[0]), lineterminator="\n")
    writer.writeheader()
    writer.writerows(rows)
    if any(row.get("regressions") for row in rows):
        sys.exit(1)


if __name__ == "__main__":
    main()
