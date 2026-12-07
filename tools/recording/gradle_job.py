"""Run Gradle and its descendants in a Windows job that is closed on exit."""

import argparse
import math
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time

from hidden_desktop import launch


ROOT = Path(__file__).resolve().parents[2]


def run_gradle(root, java, arguments, timeout=1800):
    if not math.isfinite(timeout) or timeout <= 0:
        raise ValueError("The Gradle timeout must be positive and finite.")
    if "--daemon" in arguments:
        raise ValueError("A guarded run cannot use a daemon outside its process tree.")
    java = Path(java).resolve(strict=True)
    log_dir = root / "build" / "guarded-gradle"
    log_dir.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=log_dir, suffix=".log", delete=False) as temporary:
        log = Path(temporary.name)
    command = [
        str(java), "-Xmx64m", "-Xms64m", "-Dfile.encoding=UTF-8", "-Dorg.gradle.appname=gradlew",
        "-jar", str(root / "gradle" / "wrapper" / "gradle-wrapper.jar"), *arguments,
        "--no-daemon", "-Pkotlin.compiler.execution.strategy=in-process",
    ]
    environment = dict(os.environ, JAVA_HOME=str(java.parent.parent))
    print(f"Gradle log: {log}", flush=True)
    with launch(str(java), subprocess.list2cmdline(command), root, environment, log) as process:
        deadline = time.monotonic() + timeout
        with log.open(encoding="utf-8", errors="replace") as output:
            while (status := process.poll()) is None:
                print(output.read(), end="", flush=True)
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise subprocess.TimeoutExpired(command, timeout)
                time.sleep(min(remaining, 0.1))
            print(output.read(), end="", flush=True)
    return status


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java-home", type=Path, help="JDK directory (defaults to JAVA_HOME or PATH)")
    parser.add_argument("--timeout", type=float, default=1800, help="maximum run time in seconds")
    options, arguments = parser.parse_known_args()
    if arguments[:1] == ["--"]:
        arguments = arguments[1:]
    if not arguments:
        parser.error("specify Gradle arguments after --")
    java_home = options.java_home or os.environ.get("JAVA_HOME")
    java = Path(java_home) / "bin" / "java.exe" if java_home else shutil.which("java")
    if not java:
        parser.error("Java was not found. Set JAVA_HOME or pass --java-home.")
    try:
        return run_gradle(ROOT, java, arguments, options.timeout)
    except subprocess.TimeoutExpired:
        print(f"Gradle timed out after {options.timeout:g} seconds. The test process tree was closed.", file=sys.stderr)
        return 124


if __name__ == "__main__":
    sys.stdout.reconfigure(errors="backslashreplace")
    raise SystemExit(main())
