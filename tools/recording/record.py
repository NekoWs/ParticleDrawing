"""Capture Minecraft to PNG or MP4 from an inactive Windows desktop."""

import argparse
import math
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time


ROOT = Path(__file__).resolve().parents[2]


def positive(value):
    number = float(value)
    if not math.isfinite(number) or number <= 0:
        raise argparse.ArgumentTypeError("expected a positive, finite number")
    return number


def parse_args():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--world", required=True, type=Path, help="path to a saved world folder")
    parser.add_argument("--setup", type=Path, help="commands to run before recording")
    parser.add_argument("--scene", type=Path, help="commands to run after the pre-roll")
    parser.add_argument("--output", required=True, type=Path, help="new .png or .mp4 path")
    parser.add_argument("--platform", choices=("1.21.1", "26.2", "26.3"), default="26.3",
                        help="Minecraft version for the Gradle development client")
    parser.add_argument("--java-home", type=Path, help="JDK for the client (21 for 1.21.1, 25 for 26.x)")
    parser.add_argument("--instance", type=Path, help="installed game directory or Prism instance directory")
    launch_options = parser.add_mutually_exclusive_group()
    launch_options.add_argument("--version-json", type=Path, help="installed launcher version JSON for this game directory")
    launch_options.add_argument("--launch-args", type=Path, help="JSON array of Java launch arguments for a custom launcher")
    parser.add_argument("--minecraft-root", type=Path, help="launcher data root containing assets, libraries and versions or meta")
    parser.add_argument("--shader-pack", help="select and verify an installed Iris shader pack")
    parser.add_argument("--mod-jar", type=Path, help="replace ParticleDrawing in the temporary instance")
    parser.add_argument("--width", type=int, default=1280)
    parser.add_argument("--height", type=int, default=720)
    parser.add_argument("--seconds", type=positive, default=7, help="seconds after the scene starts")
    parser.add_argument("--preroll", type=positive, default=0.5, help="seconds before the scene starts")
    parser.add_argument("--warmup", type=positive, default=3, help="settling time after setup")
    parser.add_argument("--timeout", type=positive, default=180, help="client startup timeout in seconds")
    parser.add_argument("--offline", action="store_true", help="use cached Gradle dependencies")
    parser.add_argument("--diagnostics", action="store_true", help="log command results and preserve the client log")
    args = parser.parse_args()
    if not (args.world / "level.dat").is_file():
        parser.error("--world must contain level.dat")
    if args.output.suffix.lower() not in {".png", ".mp4"} or args.output.exists():
        parser.error("--output must be a new .png or .mp4 file")
    args.screenshot = args.output.suffix.lower() == ".png"
    if args.output.resolve().is_relative_to(args.world.resolve()):
        parser.error("--output must be outside the source world")
    if any(size < 2 or size % 2 for size in (args.width, args.height)):
        parser.error("--width and --height must be positive even integers")
    if not args.instance and any((args.version_json, args.launch_args, args.minecraft_root, args.shader_pack, args.mod_jar)):
        parser.error("Installed-client options require --instance")
    if args.instance:
        from installed_client import instance_game_dir

        args.instance = args.instance.resolve()
        if not args.instance.is_dir():
            parser.error("--instance must be an existing directory")
        if args.instance.name in {"minecraft", ".minecraft"} and (args.instance.parent / "mmc-pack.json").is_file():
            args.game_dir = args.instance
            args.instance = args.instance.parent
        else:
            args.game_dir = instance_game_dir(args.instance)
        if args.output.resolve().is_relative_to(args.instance):
            parser.error("--output must be outside the source instance")
        for name in ("version_json", "launch_args", "minecraft_root"):
            path = getattr(args, name)
            if path:
                setattr(args, name, path.resolve())
        if args.launch_args and args.minecraft_root:
            parser.error("--launch-args supplies its own asset and library paths")
    if args.shader_pack:
        pack = Path(args.shader_pack)
        if pack.name != args.shader_pack or pack.name in ("", ".", ".."):
            parser.error("--shader-pack must be a name inside the instance's shaderpacks folder")
        if not (args.game_dir / "shaderpacks" / pack).exists():
            parser.error(f"Shader pack not found: {pack}")
    if args.mod_jar and (not args.mod_jar.is_file() or args.mod_jar.suffix.lower() != ".jar"):
        parser.error("--mod-jar must be an existing JAR file")
    return args


def prepare(args, session):
    profile = session / "game"
    save = profile / "saves" / "recording"
    shutil.copytree(args.world, save, ignore=shutil.ignore_patterns("session.lock"))
    options = {
        "enableVsync": "false", "maxFps": "260", "pauseOnLostFocus": "false", "inactivityFpsLimit": '"minimized"',
        "fullscreen": "false", "overrideWidth": "0", "overrideHeight": "0", "soundCategory_master": "0.0",
        "musicToast": '"never"',
    }
    source_options = args.game_dir / "options.txt" if args.instance else None
    previous = source_options.read_text(encoding="utf-8-sig").splitlines() if source_options and source_options.is_file() else []
    lines = [line for line in previous if line.partition(":")[0] not in options]
    lines.extend(f"{key}:{value}" for key, value in options.items())
    (profile / "options.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")
    capture = session / "capture"
    capture.mkdir()
    if args.screenshot:
        commands = [path.read_text(encoding="utf-8-sig") for path in (args.setup, args.scene) if path]
        if commands:
            (capture / "setup.mcfunction").write_text("\n".join(commands), encoding="utf-8")
    else:
        for name in ("setup", "scene"):
            source = getattr(args, name)
            if source:
                shutil.copyfile(source, capture / f"{name}.mcfunction")
    if args.instance:
        from installed_client import prepare_profile
        prepare_profile(args.game_dir, profile, args.shader_pack, args.mod_jar)
    return profile, capture


def wait_for(process, capture, marker, timeout):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        error = capture / "capture.error"
        if error.is_file():
            raise RuntimeError(error.read_text(encoding="utf-8").strip())
        if marker and (capture / marker).is_file():
            return
        code = process.poll()
        if code is not None:
            if marker is None and code == 0:
                return
            raise RuntimeError(f"Client launch exited with code {code} while waiting for {marker or 'shutdown'}")
        time.sleep(0.05)
    raise RuntimeError(f"Timed out waiting for {marker or 'shutdown'}")


def signal_capture(capture, name):
    # Windows 客户端消费标记时会立即删除它，先关闭写入句柄再发布。
    pending = capture / (name + ".pending")
    pending.write_bytes(b"")
    pending.replace(capture / name)


def record(args, profile, capture, log):
    from hidden_desktop import launch

    environment = dict(os.environ, PD_CAPTURE_DIR=str(capture), PD_CAPTURE_AUTOMATION="1",
                       PD_CAPTURE_TIMING="0", PD_CAPTURE_FPS="1" if args.screenshot else "0",
                       PD_CAPTURE_REQUIRE_SHADER="1" if args.shader_pack else "0",
                       PD_CAPTURE_DIAGNOSTICS="1" if args.diagnostics else "0")
    if args.instance:
        from installed_client import java_launch
        executable, command = java_launch(args, profile)
        environment.update(SDL_WINDOW_ACTIVATE_WHEN_SHOWN="0", SDL_WINDOW_ACTIVATE_WHEN_RAISED="0")
    else:
        executable, command = gradle_launch(args, profile, environment)
    with launch(executable, command, profile if args.instance else ROOT, environment, log) as process:
        try:
            print("Waiting for the world on the hidden desktop...", flush=True)
            wait_for(process, capture, "capture.ready", args.timeout)
            if args.shader_pack:
                print(f"Iris is active with {args.shader_pack}", flush=True)
            time.sleep(args.warmup)
            signal_capture(capture, "capture.start")
            wait_for(process, capture, "capture.active", 30)
            if not args.screenshot:
                print("Recording every rendered frame...", flush=True)
                if args.scene:
                    time.sleep(args.preroll)
                    signal_capture(capture, "capture.scene")
                    wait_for(process, capture, "capture.scene-done", 30)
                time.sleep(args.seconds)
            signal_capture(capture, "capture.stop")
            wait_for(process, capture, "frames.meta", 30)
            wait_for(process, capture, None, 45)
        finally:
            if process.poll() is None and (capture / "capture.active").exists():
                signal_capture(capture, "capture.stop")
                deadline = time.monotonic() + 10
                while process.poll() is None and time.monotonic() < deadline:
                    time.sleep(0.05)


def gradle_launch(args, profile, environment):
    environment.update(PD_RECORD_ROOT=str(ROOT), PD_RECORD_PROFILE=str(profile))
    if args.java_home:
        environment["JAVA_HOME"] = str(args.java_home.resolve())
    shell = os.environ.get("COMSPEC", r"C:\Windows\System32\cmd.exe")
    command = (
        f'{subprocess.list2cmdline([shell])} /d /v:off /s /c '
        rf'""%PD_RECORD_ROOT%\gradlew.bat" -p platforms/neoforge-{args.platform} runClient --no-daemon '
        f'--max-workers=2 "-PpdRecordProfile=%PD_RECORD_PROFILE%" -PpdQuickPlay=recording '
        f'-PpdRecordWidth={args.width} -PpdRecordHeight={args.height}'
        + (" --offline" if args.offline else "") + '"'
    )
    return shell, command


def timestamps(capture, count, width, height):
    times = []
    for line in (capture / "frames.index").read_text(encoding="utf-8").splitlines():
        number, stamp, frame_width, frame_height = map(int, line.split())
        if (number, frame_width, frame_height) != (len(times) + 1, width, height):
            raise RuntimeError(f"Invalid frame index: {line}")
        if (not times and stamp != 0) or (times and stamp <= times[-1]):
            raise RuntimeError(f"Invalid frame timestamp: {line}")
        times.append(stamp)
    if len(times) != count or count < 2:
        raise RuntimeError(f"Expected {count} frames, found {len(times)}")
    return times


def run_command(arguments, cwd=None):
    subprocess.run(arguments, cwd=cwd, check=True, creationflags=subprocess.CREATE_NO_WINDOW)


def encode(ffmpeg, ffprobe, capture, output):
    meta = dict(line.split("=", 1) for line in (capture / "frames.meta").read_text(encoding="utf-8").splitlines())
    width, height, count = (int(meta[key]) for key in ("width", "height", "frames"))
    raw = capture / "frames.raw"
    if min(width, height, count) <= 0 or meta["format"] != "rgba" or raw.stat().st_size != width * height * count * 4:
        raise RuntimeError("Raw video size does not match the metadata")
    base = [ffmpeg, "-hide_banner", "-loglevel", "error", "-nostdin"]
    raw_input = ["-f", "rawvideo", "-pixel_format", "rgba", "-video_size", f"{width}x{height}", "-i", str(raw)]
    if output.suffix.lower() == ".png":
        image = capture / "screenshot.png"
        run_command(base + raw_input + ["-frames:v", "1", "-update", "1", str(image)])
        image.rename(output)
        print(f"{output}\n{width}x{height}", flush=True)
        return
    times = timestamps(capture, count, width, height)
    print(f"Encoding {count} frames at {width}x{height}...", flush=True)
    pngs = capture / "images"
    pngs.mkdir()
    run_command(base + raw_input + ["-threads", "4", "-compression_level", "1", str(pngs / "%08d.png")])
    milliseconds = [0]
    for stamp in times[1:]:
        milliseconds.append(max(milliseconds[-1] + 1, (stamp + 500_000) // 1_000_000))
    manifest = pngs / "frames.ffconcat"
    with manifest.open("w", encoding="ascii", newline="\n") as entries:
        entries.write("ffconcat version 1.0\n")
        for i, stamp in enumerate(milliseconds):
            entries.write(f"file {i + 1:08}.png\noption framerate 1000\n")
            if i + 1 < count:
                entries.write(f"duration {(milliseconds[i + 1] - stamp) / 1000:.3f}\n")
    movie = capture / "recording.mp4"
    run_command(base + ["-f", "concat", "-safe", "0", "-i", manifest.name, "-fps_mode", "passthrough",
                        "-c:v", "libx264", "-enc_time_base", "1:1000", "-pix_fmt", "yuv420p", "-crf", "17",
                        "-movflags", "+faststart", str(movie)], cwd=pngs)
    encoded = subprocess.check_output([ffprobe, "-v", "error", "-select_streams", "v:0",
                                       "-show_entries", "stream=nb_frames", "-of", "csv=p=0", str(movie)],
                                      text=True, creationflags=subprocess.CREATE_NO_WINDOW).strip()
    if encoded != str(count):
        raise RuntimeError(f"Encoded {encoded} frames instead of {count}")
    movie.rename(output)
    seconds = times[-1] / 1e9
    print(f"{output}\n{count} frames, {seconds:.2f} s, {(count - 1) / seconds:.1f} measured fps", flush=True)


def main():
    if sys.platform != "win32":
        raise SystemExit("The hidden-desktop launcher requires Windows.")
    args = parse_args()
    ffmpeg, ffprobe = (shutil.which(name) for name in ("ffmpeg", "ffprobe"))
    if not ffmpeg or (not args.screenshot and not ffprobe):
        raise SystemExit("ffmpeg must be on PATH; MP4 recording also requires ffprobe.")
    args.output = args.output.resolve()
    args.output.parent.mkdir(parents=True, exist_ok=True)
    session = Path(tempfile.mkdtemp(prefix="pd-record-", dir=args.output.parent))
    try:
        log = session / "client.log"
        try:
            profile, capture = prepare(args, session)
            record(args, profile, capture, log)
            encode(ffmpeg, ffprobe, capture, args.output)
            if args.diagnostics and log.is_file():
                saved_log = args.output.with_suffix(".log")
                shutil.copyfile(log, saved_log)
                print(f"Client log: {saved_log}")
        except (OSError, RuntimeError, ValueError, subprocess.CalledProcessError) as error:
            if log.is_file():
                with tempfile.NamedTemporaryFile(prefix="pd-record-", suffix=".log", dir=args.output.parent,
                                                 delete=False) as saved_log:
                    with log.open("rb") as source:
                        shutil.copyfileobj(source, saved_log)
                print(f"Client log: {saved_log.name}", file=sys.stderr)
                if args.diagnostics:
                    lines = log.read_text(encoding="utf-8", errors="replace").splitlines()
                    markers = ("[PD-record]", "[PD-command]", "PD recording failed")
                    relevant = [line for line in lines if any(marker in line for marker in markers)]
                    if relevant:
                        print("Recording diagnostics:", file=sys.stderr)
                        for line in relevant[-30:]:
                            print(line, file=sys.stderr)
            raise SystemExit(str(error)) from None
    finally:
        # Windows may keep JIJ/cache JARs mapped briefly after the client exits.
        shutil.rmtree(session, ignore_errors=True)


if __name__ == "__main__":
    main()
