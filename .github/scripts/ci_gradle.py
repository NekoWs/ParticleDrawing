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
    r"(?:Received status code|HTTP response code:|HTTP status code[: ]*) (?:408|429|5\d\d)\b"
    r"|Failed to download https?://\S+ after \d+ attempts?: "
    r"java\.(?:nio\.channels\.ClosedChannel|net\.(?:Connect|SocketTimeout|UnknownHost)|net\.http\.HttpTimeout)Exception\b"
    r"|(?:Could not (?:GET|HEAD)|Caused by:|java\.(?:net|io)\.).*"
    r"(?:timed out|Connection reset|Connection refused|UnknownHostException|Temporary failure in name resolution"
    r"|Received RST_STREAM: Protocol error|BUFFER_UNDERFLOW with EOF"
    r"|Remote host terminated the handshake|Unexpected end of file from server|No route to host)",
    re.IGNORECASE,
)
FOOJAY_MARKER_UNRESOLVED = re.compile(
    r"^- Plugin Repositories \(could not resolve plugin artifact "
    r"'org\.gradle\.toolchains\.foojay-resolver-convention:"
    r"org\.gradle\.toolchains\.foojay-resolver-convention\.gradle\.plugin:[^']+'\)"
)
LOOM_CLASSPATH = re.compile(
    r"^\s*buildscript of root project '[^']+' > net\.fabricmc\.fabric-loom:"
)
GAME_TEST_PASSED = re.compile(r"\[minecraft/GameTestServer\]: All [1-9][0-9]* required tests passed")
DETERMINISTIC_FAILURE = re.compile(
    r"Compilation (?:error|failed)|There were failing tests"
    r"|^e: (?:file:|.*\.kts?:\d+)|\.java:\d+: error:"
    r"|\[PD-SELFTEST\] FAIL|[1-9][0-9]* tests? (?:completed, .* failed|failed)|AssertionError",
    re.IGNORECASE,
)


def build(command, run=None):
    refresh_dependencies = False
    for attempt in range(3):
        retryable = False
        marker_unresolved = False
        missing_dependency = False
        loom_classpath = False
        deterministic = False

        def record(line):
            nonlocal retryable, marker_unresolved, missing_dependency, loom_classpath, deterministic
            retryable |= bool(TRANSIENT_DOWNLOAD.search(line))
            marker_unresolved |= bool(FOOJAY_MARKER_UNRESOLVED.match(line))
            missing_dependency |= line.lstrip().startswith("> Could not find ")
            loom_classpath |= bool(LOOM_CLASSPATH.match(line))
            deterministic |= bool(DETERMINISTIC_FAILURE.search(line))

        attempt_command = [*command, "--refresh-dependencies"] if refresh_dependencies else command
        result = (run or run_build)(attempt_command, record)
        recheck_metadata = marker_unresolved or (missing_dependency and loom_classpath)
        if not result or deterministic or not (retryable or recheck_metadata) or attempt == 2:
            return result
        # Gradle can report dependencies as missing without showing the HTTP error.
        refresh_dependencies |= recheck_metadata
        delay = 15 * (attempt + 1) + random.randint(0, 10)
        if marker_unresolved:
            reason = "Could not resolve the Foojay plugin marker"
        elif recheck_metadata:
            reason = "Could not resolve a Fabric Loom buildscript dependency"
        else:
            reason = "Transient dependency download error"
        print(f"::warning::{reason}. Retrying in {delay}s.", flush=True)
        sleep(delay)


def run_build(command, record, timeout=1200):
    def read_output(stream):
        for line in stream:
            print(line, end="", flush=True)
            record(line)

    with start_process(command) as process:
        output = Thread(target=read_output, args=(process.stdout,), daemon=True)
        output.start()
        try:
            return process.wait(timeout=timeout)
        except subprocess.TimeoutExpired:
            print(f"::error::Gradle exceeded {timeout}s. Stopping the build.", flush=True)
            return 124
        finally:
            stop_process_tree(process)
            output.join(timeout=5)


def server_output(stream, events, record):
    for line in stream:
        if "/DEBUG]" in line and "Masking access to " in line and "[PD-SELFTEST]" not in line:
            continue
        print(line, end="", flush=True)
        record(line)
        if "[PD-SELFTEST] FAIL" in line:
            events.put("failed")
        elif "[PD-SELFTEST] PASS" in line:
            events.put("self-test")
        elif GAME_TEST_PASSED.search(line):
            events.put("game-test")
        elif "All dimensions are saved" in line:
            events.put("saved")
    events.put("eof")


def start_process(command):
    return subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                            encoding="utf-8", errors="replace", start_new_session=os.name == "posix")


def stop_process_tree(process):
    try:
        if os.name == "posix":
            os.killpg(process.pid, signal.SIGTERM)
        else:
            process.terminate()
        process.wait(timeout=5)
    except (ProcessLookupError, subprocess.TimeoutExpired):
        pass
    # A launcher may exit before a descendant, even when its output stream is closed.
    if os.name == "posix":
        try:
            os.killpg(process.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
    elif process.poll() is None:
        process.kill()
    process.wait()


def check_server(command, game_test, timeout=720, shutdown_grace=30, record=lambda line: None):
    required = {"self-test", "game-test"} if game_test else {"self-test"}
    observed = set()
    deadline = monotonic() + timeout
    exit_deadline = None
    events = Queue()
    with start_process(command) as process:
        output = Thread(target=server_output, args=(process.stdout, events, record), daemon=True)
        output.start()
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
            stop_process_tree(process)
            output.join(timeout=5)


def gradle(project, loader, minecraft=None):
    command = ["bash", "./gradlew", "-p", str(project), "--console=plain", "--max-workers=2",
               "-Dorg.gradle.jvmargs=-Xmx2G", "-Pkotlin.compiler.execution.strategy=in-process"]
    if loader in ("fabric", "forge"):
        command.append(f"-PminecraftVersion={minecraft}")
    return command


def server(project, loader, minecraft):
    game_test = loader == "neoforge" and (
        (project / "src/gameTest").is_dir() or Path("platforms/neoforge-common/src/gameTest").is_dir()
    )
    if not game_test:
        target = project.name if loader == "neoforge" else f"{loader}-{minecraft}"
        run_dir = Path("run") / target / "server"
        run_dir.mkdir(parents=True, exist_ok=True)
        (run_dir / "eula.txt").write_text("eula=true\n", encoding="utf-8")
        (run_dir / "server.properties").write_text("level-type=minecraft:flat\n", encoding="utf-8")
    # The run owns its JVM so the watchdog can stop all of its child processes.
    task = "runGameTestServer" if game_test else "runServer"
    command = gradle(project, loader, minecraft)
    return build([*command, "--no-daemon", task, "-PpdSelfTest"],
                 lambda cmd, record: check_server(cmd, game_test, record=record))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    if os.name != "posix":
        parser.error("This runner uses POSIX process groups. On Windows, use tools/recording/gradle_job.py.")
    parser.add_argument("task", choices=("build", "server"))
    parser.add_argument("loader", choices=("core", "neoforge", "fabric", "forge"))
    parser.add_argument("project", type=Path)
    parser.add_argument("minecraft", nargs="?")
    args = parser.parse_args()
    if args.loader in ("fabric", "forge") and not args.minecraft:
        parser.error(f"{args.loader} builds require a Minecraft version")
    if args.task == "server":
        if args.loader == "core":
            parser.error("The core has no Minecraft server entry point")
        return server(args.project, args.loader, args.minecraft)
    return build([*gradle(args.project, args.loader, args.minecraft), "--daemon", "build"])


def exit_on_signal(signum, _frame):
    raise SystemExit(128 + signum)


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8", errors="backslashreplace")
    signal.signal(signal.SIGTERM, exit_on_signal)
    raise SystemExit(main())
