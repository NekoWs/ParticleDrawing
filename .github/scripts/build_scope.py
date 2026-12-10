"""Skip the branch side of a version-only release push."""

import json
import os
from pathlib import Path
import re
import subprocess
import sys


def is_version_bump(before):
    parent = subprocess.run(["git", "rev-parse", "HEAD^"], capture_output=True, text=True)
    if not before or parent.returncode or before != parent.stdout.strip():
        return False
    files = subprocess.check_output(["git", "diff", "--name-only", before, "HEAD"], text=True)
    if files.splitlines() != ["gradle.properties"]:
        return False
    diff = subprocess.check_output(["git", "diff", "--no-ext-diff", "--unified=0", before, "HEAD"], text=True)
    changed = [line for line in diff.splitlines() if line.startswith(("+", "-"))][2:]
    version = r"mod_version=[0-9][0-9A-Za-z.+-]*"
    return (len(changed) == 2 and re.fullmatch("-" + version, changed[0]) is not None
            and re.fullmatch(r"\+" + version, changed[1]) is not None)


def check_recording():
    directory = Path("tools/recording")
    for script in directory.rglob("*.py"):
        compile(script.read_bytes(), str(script), "exec")
    if (directory / "record.py").is_file():
        subprocess.run(
            [sys.executable, "-B", "-c",
             "import sys; sys.path.insert(0, 'tools/recording'); from record import parse_args; parse_args()",
             "--help"], check=True,
        )


if __name__ == "__main__":
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes())
    release_bump = os.environ["GITHUB_EVENT_NAME"] == "push" and is_version_bump(event.get("before"))
    if release_bump:
        print("Version-only push. The matching release tag runs the full checks.")
    else:
        check_recording()
    with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
        print(f"build={str(not release_bump).lower()}", file=output)
