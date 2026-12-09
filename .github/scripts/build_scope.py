"""Select Build jobs from the changes since the last verified revision."""

import json
import os
from pathlib import Path, PurePosixPath
import re
import subprocess
import sys
from urllib.parse import urlencode
from urllib.request import Request, urlopen


def is_ancestor(base, head):
    if not re.fullmatch(r"[0-9a-f]{40}", base):
        return False
    return subprocess.run(
        ["git", "merge-base", "--is-ancestor", base, head],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
    ).returncode == 0


def successful_pushes(branch):
    query = urlencode({"branch": branch, "event": "push", "status": "success", "per_page": 30})
    repository = os.environ["GITHUB_REPOSITORY"]
    request = Request(
        f"{os.environ['GITHUB_API_URL']}/repos/{repository}/actions/workflows/build.yml/runs?{query}",
        headers={
            "Accept": "application/vnd.github+json",
            "Authorization": f"Bearer {os.environ['GH_TOKEN']}",
        },
    )
    with urlopen(request, timeout=10) as response:
        return json.load(response)["workflow_runs"]


def comparison_base(event, head):
    if os.environ["GITHUB_EVENT_NAME"] == "pull_request":
        base = event["pull_request"]["base"]["sha"]
        return base if is_ancestor(base, head) else None

    ref = event.get("ref", "")
    if os.environ["GITHUB_EVENT_NAME"] != "push" or not ref.startswith("refs/heads/"):
        return None

    # A canceled or failed push cannot serve as a baseline for the next push.
    branch = ref.removeprefix("refs/heads/")
    default_branch = event["repository"]["default_branch"]
    try:
        for name in dict.fromkeys((branch, default_branch)):
            for run in successful_pushes(name):
                if str(run["id"]) != os.environ["GITHUB_RUN_ID"] and is_ancestor(run["head_sha"], head):
                    return run["head_sha"]
    except (OSError, ValueError, KeyError):
        print("Could not read Build history from GitHub. Running the full matrix.")
    return None


def is_documentation(path):
    return path.parts[0] == "doc" or path.as_posix() in {"README.md", "README.zh-CN.md"}


def is_recording_tool(path):
    return path.is_relative_to("tools/recording")


def target_properties(directory):
    descriptor = Path(directory / "target.properties")
    return dict(
        line.split("=", 1) for line in descriptor.read_text(encoding="utf-8").splitlines()
        if line.strip() and not line.startswith("#")
    )


def target_inputs(directory):
    properties = target_properties(directory)
    inputs = [directory]
    if "minecraft_adapter" in properties:
        native = PurePosixPath("platforms", properties["minecraft_adapter"])
        inputs.extend((native / "src", native / "target.properties"))
        if directory.is_relative_to("platforms/fabric/targets"):
            # Fabric can build a game adapter on top of an earlier NeoForge source tree.
            inherited_adapter = target_properties(native).get("minecraft_adapter")
            if inherited_adapter:
                inherited = PurePosixPath("platforms", inherited_adapter)
                inputs.extend((inherited / "src", inherited / "target.properties"))
    inputs.extend(PurePosixPath(path.strip()) for path in properties.get("source_overlays", "").split(",") if path.strip())
    return inputs


def plan(changes, neoforge, fabric):
    if changes is None:
        return neoforge, fabric, True

    platform_changes = [path for path in changes if not (is_documentation(path) or is_recording_tool(path))]
    if not platform_changes:
        return [], [], False

    neo_dirs = [PurePosixPath("platforms", target["target"]) for target in neoforge]
    fabric_dirs = [PurePosixPath("platforms/fabric/targets", version) for version in fabric]
    directories = neo_dirs + fabric_dirs
    if any(not any(path.is_relative_to(directory) for directory in directories) for path in platform_changes):
        return neoforge, fabric, True

    def affected(directory):
        return any(path.is_relative_to(source) for source in target_inputs(directory) for path in platform_changes)

    return (
        [target for target, directory in zip(neoforge, neo_dirs) if affected(directory)],
        [version for version, directory in zip(fabric, fabric_dirs) if affected(directory)],
        False,
    )


def check_recording():
    print("Checking recording tools")
    directory = Path("tools/recording")
    for script in sorted(directory.rglob("*.py")):
        compile(script.read_bytes(), str(script), "exec")
    if (directory / "record.py").is_file():
        # The argument parser can run without launching a Windows recording session.
        subprocess.run(
            [sys.executable, "-B", "-c",
             "import sys; sys.path.insert(0, 'tools/recording'); from record import parse_args; parse_args()",
             "--help"],
            check=True,
        )


def select(neoforge, fabric):
    head = os.environ["GITHUB_SHA"]
    event = json.loads(Path(os.environ["GITHUB_EVENT_PATH"]).read_bytes())
    release_tag = re.fullmatch(r"refs/tags/v[0-9][0-9A-Za-z.+-]*", event.get("ref", ""))
    if release_tag and os.environ["GITHUB_EVENT_NAME"] == "push":
        # release.yml validates every platform while producing the release artifacts.
        check_recording()
        print("Release tag: checking the standalone core here and platforms in Publish GitHub Release.")
        return [], [], True
    base = comparison_base(event, head)
    changes = None
    if base:
        print(f"Checking changes from {base} to {head}")
        # Treat a rename as a deletion and an addition so both sides affect selection.
        changed = subprocess.check_output(["git", "diff", "--no-renames", "--name-only", "-z", base, head])
        changes = [PurePosixPath(os.fsdecode(path)) for path in changed.split(b"\0") if path]
        if any(map(is_documentation, changes)):
            subprocess.run(["git", "diff", "--check", base, head, "--", "doc", "README.md", "README.zh-CN.md"], check=True)
    else:
        print("No build baseline selected. Running the full matrix.")

    if changes is None or any(map(is_recording_tool, changes)):
        check_recording()

    selected_neo, selected_fabric, core = plan(changes, neoforge, fabric)
    print(f"Selected {len(selected_neo)} NeoForge and {len(selected_fabric)} Fabric targets, core={core}.")
    return selected_neo, selected_fabric, core
