"""Publish verified GitHub Release jars to Modrinth."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import sys

from ci_platforms import check_tag, properties, targets, version_type
from release_http import HttpError, request, retry_request, with_retry


API = "https://api.modrinth.com/v2"
PROJECT_ID = "bHnfm1ou"
PROJECT_URL = f"{API}/project/{PROJECT_ID}"
VERSION_LIST = f"{PROJECT_URL}/version"
LOADER_NAMES = {"fabric": "Fabric", "neoforge": "NeoForge", "forge": "Forge"}


def read_checksums(path):
    checksums = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        match = re.fullmatch(r"([a-fA-F0-9]{64}) [ *](.+)", line)
        if not match:
            raise ValueError(f"Invalid checksum entry in {path}")
        digest, name = match.groups()
        if name in checksums:
            raise ValueError(f"Duplicate checksum for {name} in {path}")
        checksums[name] = digest.lower()
    return checksums


def verify_artifact(path, checksums):
    expected = checksums.get(path.name)
    if not expected:
        raise ValueError(f"Missing SHA256SUMS entry for {path.name}")
    with path.open("rb") as artifact:
        actual = hashlib.file_digest(artifact, "sha256").hexdigest()
    if actual != expected:
        raise ValueError(f"SHA256 checksum mismatch for {path.name}")


def metadata(target, version, changelog):
    loader = target.loader
    minecraft = target.minecraft
    label = " / ".join(LOADER_NAMES[name] for name in target.supported_loaders)
    return {
        "project_id": PROJECT_ID,
        "name": f"ParticleDrawing {version} ({label}, Minecraft {minecraft})",
        "version_number": f"{version}+mc{minecraft}-{loader}",
        "version_type": version_type(version),
        "changelog": changelog,
        "loaders": list(target.supported_loaders),
        "game_versions": [minecraft],
        "dependencies": [{"project_id": "P7dR8mSH", "dependency_type": "required"}]
        if loader == "fabric" else [],
        "featured": True,
        "file_parts": list(target.runtime_files),
        "primary_file": "jar",
    }


def version_index(body):
    versions = json.loads(body)
    if not isinstance(versions, list):
        raise ValueError("Unexpected Modrinth version list response")
    return {version_key(version): version for version in versions}


def version_key(version):
    return version["version_number"], tuple(sorted(version["loaders"])), tuple(version["game_versions"])


def existing_id(existing, data):
    version = existing.get(version_key(data))
    if version is None:
        return None
    if version["version_type"] != data["version_type"]:
        raise ValueError(f"Modrinth version type does not match {data['version_number']}")
    return version["id"]


def upload(paths, data, headers):
    number = data["version_number"]
    forms = []
    for part in data["file_parts"]:
        path = str(paths[part].resolve()).replace("\\", "\\\\").replace('"', '\\"')
        forms.extend(["--form", f'{part}=@"{path}";type=application/java-archive'])
    attempted = False

    def publish():
        nonlocal attempted
        if attempted:
            # A timed-out or failed response may still have created the version.
            existing = version_index(request(VERSION_LIST, *headers))
            if found := existing_id(existing, data):
                return found
        attempted = True
        result = request(
            f"{API}/version", *headers,
            "--form-string", f"data={json.dumps(data)}",
            *forms,
        )
        return json.loads(result)["id"]

    try:
        return with_retry(publish, f"Publish Modrinth version {number}")
    except HttpError as error:
        if error.transient:
            existing = version_index(retry_request(VERSION_LIST, *headers))
            if found := existing_id(existing, data):
                return found
        raise


def publish_release(tag, assets, loader, sync_readme, token):
    mod = properties(Path("gradle.properties"))
    check_tag(tag, mod)

    # Some builds serve two loaders. Selecting either must include that file only once.
    selected = [target for name in LOADER_NAMES for target in targets(name)
                if loader == "all" or loader in target.supported_loaders]
    if not selected:
        raise ValueError(f"No {loader} builds in {tag}")
    checksums = read_checksums(assets / "SHA256SUMS")
    changelog = (assets / "changelog.md").read_bytes().decode("utf-8")
    readme = Path("README.md").read_bytes().decode("utf-8") if sync_readme else None
    headers = (
        "--header", f"Authorization: {token}",
        "--header", "User-Agent: NekoWs/ParticleDrawing (GitHub Actions)",
        "--header", "Cache-Control: no-cache",
    )
    existing = version_index(retry_request(VERSION_LIST, *headers))
    pending = []
    for target in selected:
        data = metadata(target, mod["mod_version"], changelog)
        if existing_id(existing, data):
            print(f"Already published: {data['version_number']}", flush=True)
            continue
        paths = {part: assets / (target.artifact(mod) + suffix)
                 for part, suffix in target.runtime_files.items()}
        for path in paths.values():
            verify_artifact(path, checksums)
        pending.append((paths, data))

    for paths, data in pending:
        version_id = upload(paths, data, headers)
        url = f"https://modrinth.com/mod/particledrawing/version/{version_id}"
        print(f"Published {data['version_number']}: {url}", flush=True)
        if summary := os.environ.get("GITHUB_STEP_SUMMARY"):
            with open(summary, "a", encoding="utf-8") as output:
                print(url, file=output)

    if readme is not None:
        retry_request(
            PROJECT_URL, *headers, "--request", "PATCH",
            "--header", "Content-Type: application/json",
            "--data-binary", json.dumps({"body": readme}),
        )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tag")
    parser.add_argument("assets", type=Path)
    parser.add_argument("--loader", choices=("all", *LOADER_NAMES), required=True)
    parser.add_argument("--sync-readme", action="store_true")
    args = parser.parse_args()
    token = os.environ.get("MODRINTH_TOKEN")
    if not token:
        parser.error("MODRINTH_TOKEN is required")
    try:
        publish_release(args.tag, args.assets, args.loader, args.sync_readme, token)
    except (HttpError, KeyError, OSError, TypeError, ValueError) as error:
        print(f"Modrinth publish failed: {error}", file=sys.stderr, flush=True)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
