"""Run CI builds and verify the result of headless Minecraft server checks."""

import argparse
import os
from pathlib import Path
from queue import Empty, Queue
import random
import re
import signal
import subprocess
import sys
from threading import Thread
from time import monotonic, sleep


TRANSIENT_DOWNLOAD = re.compile(
    r"(?:Received status code|HTTP response code:) (?:429|500|502|503|504)\b"
    r"|(?:Could not (?:GET|HEAD)|Caused by:).*"
    r"(?:Read timed out|Connection reset|Temporary failure in name resolution)",
    re.IGNORECASE,
)
GAME_TEST_PASSED = re.compile(r"\[minecraft/GameTestServer\]: All [1-9][0-9]* required tests passed")


def build(command):
    for attempt in range(3):
        retryable = False
        with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                              encoding="utf-8", errors="replace") as process:
            for line in process.stdout:
                print(line, end="", flush=True)
                retryable |= bool(TRANSIENT_DOWNLOAD.search(line))
            result = process.wait()
        if not result or not retryable or attempt == 2:
            return result
        delay = 15 * (attempt + 1) + random.randint(0, 10)
        print(f"::warning::Dependency download failed temporarily. Retrying in {delay}s.", flush=True)
        sleep(delay)


def server_output(stream, events):
    for line in stream:
        print(line, end="", flush=True)
        if "[PD-SELFTEST] FAIL" in line:
            events.put("failed")
        elif "[PD-SELFTEST] PASS" in line:
            events.put("self-test")
        elif GAME_TEST_PASSED.search(line):
            events.put("game-test")
        elif "All dimensions are saved" in line:
            events.put("saved")
    events.put("eof")


def stop_server(process):
    try:
        if os.name == "posix":
            os.killpg(process.pid, signal.SIGTERM)
        else:
            process.terminate()
        process.wait(timeout=5)
    except (ProcessLookupError, subprocess.TimeoutExpired):
        pass
    # The launcher can exit ahead of its server child.
    if os.name == "posix":
        try:
            os.killpg(process.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
    elif process.poll() is None:
        process.kill()
    process.wait()


def check_server(command, game_test, timeout=720, shutdown_grace=30):
    required = {"self-test", "game-test"} if game_test else {"self-test"}
    observed = set()
    deadline = monotonic() + timeout
    exit_deadline = None
    events = Queue()
    with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                          encoding="utf-8", errors="replace", start_new_session=os.name == "posix") as process:
        Thread(target=server_output, args=(process.stdout, events), daemon=True).start()
        try:
            while True:
                try:
                    event = events.get(timeout=0.2)
                    if event != "saved" or "self-test" in observed:
                        observed.add(event)
                except Empty:
                    pass
                passed = required <= observed and "failed" not in observed
                result = process.poll()
                if result:
                    return result
                if result == 0 and "eof" in observed:
                    if not passed:
                        print("::error::The server exited without a passing self-test.", flush=True)
                    return 0 if passed else 1
                now = monotonic()
                if passed and "saved" in observed:
                    if exit_deadline is None:
                        exit_deadline = now + shutdown_grace
                    elif now >= exit_deadline:
                        # The suite passed and Minecraft finished saving. A lingering JVM
                        # or Gradle process must not hold the runner until the job times out.
                        print("::warning::Tests passed and worlds were saved. Stopping the lingering process.",
                              flush=True)
                        return 0
                if now >= deadline:
                    print("::error::The server did not finish its checks and shut down in time.", flush=True)
                    return 1
        finally:
            if process.poll() is None or "eof" not in observed:
                stop_server(process)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("task", choices=("build", "server"))
    parser.add_argument("loader", choices=("neoforge", "fabric"))
    parser.add_argument("project", type=Path)
    parser.add_argument("minecraft", nargs="?")
    args = parser.parse_args()
    command = ["bash", "./gradlew", "-p", str(args.project), "--console=plain"]
    if args.loader == "fabric":
        if not args.minecraft:
            parser.error("Fabric builds require a Minecraft version")
        command.append(f"-PminecraftVersion={args.minecraft}")
    if args.task == "build":
        return build([*command, "build"])

    game_test = args.loader == "neoforge" and (
        (args.project / "src/gameTest").is_dir() or Path("platforms/neoforge-common/src/gameTest").is_dir()
    )
    if not game_test:
        target = args.project.name if args.loader == "neoforge" else f"fabric-{args.minecraft}"
        run_dir = Path("run") / target / "server"
        run_dir.mkdir(parents=True, exist_ok=True)
        (run_dir / "eula.txt").write_text("eula=true\n", encoding="utf-8")
        (run_dir / "server.properties").write_text("level-type=minecraft:flat\n", encoding="utf-8")
    # The run owns its JVM so the watchdog can stop all of its child processes.
    task = "runGameTestServer" if game_test else "runServer"
    return check_server([*command, "--no-daemon", task, "-PpdSelfTest"], game_test)


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8", errors="backslashreplace")
    raise SystemExit(main())
