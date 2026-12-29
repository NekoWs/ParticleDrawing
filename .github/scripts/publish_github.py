"""Validate and publish the release assets produced by the loader jobs."""

from hashlib import file_digest
import json
from pathlib import Path
import os
import re
import subprocess
import sys
from tempfile import TemporaryDirectory

from ci_platforms import check_tag, properties, targets


def gh(*args):
    return subprocess.check_output(["gh", *args], text=True, encoding="utf-8")


def git(*args):
    return subprocess.check_output(["git", *args], text=True, encoding="utf-8").strip()


def digest(path, algorithm="sha256"):
    with path.open("rb") as stream:
        return file_digest(stream, algorithm).hexdigest()


def upload_missing(tag, release, files):
    published = {asset["name"]: asset for asset in release["assets"]}
    missing = []
    replacements = []
    with TemporaryDirectory(prefix="pdraw-assets-") as temp:
        for path in files:
            asset = published.get(path.name)
            if asset is None:
                missing.append(str(path))
                continue
            if asset["state"] == "starter":
                replacements.append(str(path))
                continue
            sha256 = asset.get("digest")
            if not sha256:
                gh("release", "download", tag, "--pattern", path.name, "--dir", temp)
                sha256 = f"sha256:{digest(Path(temp) / path.name)}"
            if sha256 == f"sha256:{digest(path)}":
                continue
            if not release["isDraft"]:
                raise ValueError(f"Published release file {path.name} differs from the build output")
            replacements.append(str(path))
    if replacements:
        gh("release", "upload", tag, "--clobber", *replacements)
    if missing:
        gh("release", "upload", tag, *missing)


def release_notes(tag):
    # A failed platform build leaves a tag without a release. Include its changes next time.
    published = {row["tagName"] for row in json.loads(gh(
        "release", "list", "--exclude-drafts", "--limit", "100", "--json", "tagName"
    ))}
    history = git("tag", "--merged", f"{tag}^", "--sort=-version:refname", "--list", "v*")
    previous = next((name for name in history.splitlines() if name in published), None)
    revisions = [f"{previous}..{tag}"] if previous else ["-20", tag]
    return git("log", "--no-merges", "--pretty=format:- %s", *revisions) + "\n"


def publish(tag, assets):
    mod = properties(Path("gradle.properties"))
    check_tag(tag, mod)
    expected = sorted(
        target.artifact(mod) + suffix
        for loader in ("neoforge", "fabric", "forge")
        for target in targets(loader)
        for suffix in target.release_suffixes
    )
    if sorted(path.name for path in assets.glob("*.jar")) != expected:
        raise ValueError("The downloaded files do not match the tagged platform targets")
    sums = assets / "SHA256SUMS"
    sums.write_text("".join(f"{digest(assets / name)}  {name}\n" for name in expected), encoding="utf-8")
    notes = assets / "changelog.md"
    notes.write_text(release_notes(tag), encoding="utf-8")

    view = ["release", "view", tag, "--json", "url,body,isDraft,assets"]
    released = subprocess.run(["gh", *view],
                              capture_output=True, text=True, encoding="utf-8")
    if not released.returncode:
        release = json.loads(released.stdout)
    elif "release not found" in released.stderr.lower() or "http 404" in released.stderr.lower():
        prerelease = ["--prerelease", "--latest=false"] if re.search("ALPHA|BETA|RC", tag, re.I) else []
        gh("release", "create", tag, "--verify-tag", "--draft", "--title", f"ParticleDrawing {tag[1:]}",
           "--notes-file", str(notes), *prerelease)
        release = json.loads(gh(*view))
    else:
        raise RuntimeError(released.stderr.strip())
    upload_missing(tag, release, [*(assets / name for name in expected), sums])
    if release["isDraft"]:
        gh("release", "edit", tag, "--draft=false")
        release = json.loads(gh("release", "view", tag, "--json", "url,body"))
    notes.write_text(release["body"], encoding="utf-8")
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
        print(release["url"], file=summary)


if __name__ == "__main__":
    publish(sys.argv[1], Path(sys.argv[2]))
