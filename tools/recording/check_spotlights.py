"""Check the fixed 1152x648 Photon test room recorded with spotlights.mcfunction."""

import argparse
import subprocess
from pathlib import Path


def pillar_mean(frame, row):
    start = row * 452 + 92
    return sum(sum(frame[i:i + 16]) for i in range(start, start + 16 * 452, 452)) / 256


def samples(video):
    size = subprocess.check_output([
        "ffprobe", "-v", "error", "-select_streams", "v:0", "-show_entries", "stream=width,height",
        "-of", "csv=p=0:s=x", str(video),
    ], text=True).strip()
    if size != "1152x648":
        raise ValueError(f"Expected 1152x648, got {size}")

    # Keep real adjacent frames, including variable frame times from record.py.
    command = [
        "ffmpeg", "-v", "error", "-i", str(video), "-vf", "crop=452:220:340:240",
        "-fps_mode", "passthrough", "-pix_fmt", "gray", "-f", "rawvideo", "-",
    ]
    with subprocess.Popen(command, stdout=subprocess.PIPE) as process:
        while frame := process.stdout.read(452 * 220):
            if len(frame) != 452 * 220:
                raise ValueError("Incomplete frame")
            # Floor (340,380)..(792,460) and two 16x16 areas on the pillar's front.
            floor = sum(frame[452 * 140:]) / (452 * 80)
            yield floor, pillar_mean(frame, 0), pillar_mean(frame, 32)
        if process.wait():
            raise subprocess.CalledProcessError(process.returncode, command)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("video", type=Path)
    parser.add_argument("--sweep", action="store_true", help="Expect the full two-lamp sweep")
    args = parser.parse_args()
    frames = list(samples(args.video))
    if len(frames) < 60:
        parser.error("Record at least 60 frames")
    floor, top, lower = zip(*frames)
    changes = [abs(a - b) for a, b in zip(floor, floor[1:])]
    jumps = sum(delta > 2.0 for delta in changes)
    peak = max(abs(a - b) for area in (top, lower) for a, b in zip(area, area[1:]))
    print(f"{args.video.name}: {len(frames)} frames, floor jumps {jumps}/{len(changes)}, "
          f"floor peak {max(changes):.3f}, pillar peak {peak:.3f}", flush=True)
    if jumps or peak > 25:
        parser.exit(1, "Abrupt change in the floor or pillar lighting.\n")
    # Guard against a missing light, a blank recording, or a stationary sweep.
    lit = min(floor) > 33 and lower[0] > 70 and lower[-1] > 70
    motion = max(floor) - min(floor) > 3 and min(top) < 50 and max(top) > 95
    if not lit or (args.sweep and not motion):
        parser.exit(1, "The expected lighting or lamp movement was missing. Check the scene and settings.\n")


if __name__ == "__main__":
    main()
