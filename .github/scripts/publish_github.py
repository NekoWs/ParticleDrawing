"""Validate and publish the release assets produced by the loader jobs."""

from hashlib import file_digest
import json
from pathlib import Path
import os
import re
import subprocess
import sys
from tempfile import TemporaryDirectory

from ci_platforms import check_tag, properties, targets, version_type


NETWORK = "platforms/neoforge-common/src/main/kotlin/work/nekow/particledrawing/core/network"
HANDLER = f"{NETWORK}/NetworkHandler.kt"
CODEC = f"{NETWORK}/ParticleAnimationCodec.kt"
READER = "shared/core/src/main/kotlin/work/nekow/particledrawing/animation/PdrawcReader.kt"
GUIDES = {
    "doc/compatibility.md": "兼容与升级指引",
    "doc/getting-started.md": "安装与依赖",
    "doc/formula-migration.md": "公式迁移",
    "doc/shader-compatibility.md": "渲染兼容性",
    "doc/known-issues.md": "已知限制",
    "SUPPORT.md": "支持政策",
}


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


def changelog_section(text, tag):
    # Prefer an explicitly released section over newer work in Unreleased.
    sections = re.split(r"(?m)^##[ \t]+(.+)$", text)
    unreleased = ""
    for title, body in zip(sections[1::2], sections[2::2]):
        key = title.strip().partition(" ")[0].strip("[]")
        if key in (tag, tag[1:]):
            return body.strip()
        if key.lower() == "unreleased":
            unreleased = body.strip()
    return unreleased


def version_constant(source, name):
    # Do not mistake comments, similarly named constants or expressions for literals.
    match = re.search(rf'(?m)^\s*(?:private\s+)?const val {name}\s*=\s*("?)(\d+)\1[ \t]*(?://.*)?$', source)
    return match[2] if match else None


def tagged_notes(tag):
    # The workflow may run newer helper scripts against an older release tag.
    ref = f"refs/tags/{tag}"
    paths = git("ls-tree", "-r", "--name-only", ref, "--",
                HANDLER, CODEC, READER, "CHANGELOG.md", *GUIDES).splitlines()
    repo = os.environ.get("GITHUB_REPOSITORY", "NekoWs/ParticleDrawing")
    base = f"https://github.com/{repo}/blob/{tag}/"

    def source(path):
        return git("show", f"{ref}:{path}") if path in paths else ""

    changes = changelog_section(source("CHANGELOG.md"), tag)
    sections = []
    if changes:
        # Release bodies also go to Modrinth, where repository-relative links break.
        changes = re.sub(r"\]\((?:\./)?(?=doc/|[\w.-]+\.md\b)", f"]({base}", changes)
        sections.append(f"## 本版变更\n\n{changes}")

    protocol = version_constant(source(HANDLER), "PROTOCOL")
    codec = version_constant(source(CODEC), "VERSION")
    reader = source(READER)
    minimum = version_constant(reader, "MIN_VERSION")
    maximum = version_constant(reader, "VERSION")
    script = version_constant(reader, "SCRIPT_MEMBER_VERSION")
    details = []
    if protocol:
        details.append(f"- [联机协议]({base}{HANDLER})：`{protocol}`。共享效果要求协议一致，"
                       "请按 Minecraft 版本和加载器选包，同时更新服务端和客户端。")
    if codec:
        details.append(f"- [代码动画网络编码]({base}{CODEC})：`{codec}`，与 `.pdrawc` 文件版本无关。")
    if minimum and maximum:
        formats = f"- [`.pdrawc` 读取范围]({base}{READER})：v{minimum}–v{maximum}。"
        if script:
            formats += f"含函数对象或 UV 公式的动画至少需要 v{script}，请从编辑器工程迁移并重新导出旧文件。"
        details.append(formats)
    if "## 仅客户端安装" in source("doc/known-issues.md"):
        details.append("- 仅客户端安装时，本机效果不会同步给其他玩家，服务器也不会提供 `/pdraw` 世界命令。")
    links = [f"[{label}]({base}{path})" for path, label in GUIDES.items() if path in paths]
    if links:
        details.append("- " + " · ".join(links))
    if details:
        sections.append("## 升级与兼容\n\n" + "\n".join(details))
    return "\n\n".join(sections)


def release_notes(tag):
    # A failed platform build leaves a tag without a release. Include its changes next time.
    published = {row["tagName"] for row in json.loads(gh(
        "release", "list", "--exclude-drafts", "--limit", "100", "--json", "tagName"
    ))}
    history = git("tag", "--merged", f"{tag}^", "--sort=-version:refname", "--list", "v*")
    previous = next((name for name in history.splitlines() if name in published), None)
    revisions = [f"{previous}..{tag}"] if previous else ["-20", tag]
    guide = tagged_notes(tag)
    commits = git("log", "--no-merges", "--pretty=format:- %s", *revisions)
    return (f"{guide}\n\n## 提交记录\n\n" if guide else "") + commits + "\n"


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

    prerelease = version_type(mod["mod_version"]) != "release"
    view = ["release", "view", tag, "--json", "url,body,isDraft,isPrerelease,assets"]
    released = subprocess.run(["gh", *view],
                              capture_output=True, text=True, encoding="utf-8")
    if not released.returncode:
        release = json.loads(released.stdout)
    elif "release not found" in released.stderr.lower() or "http 404" in released.stderr.lower():
        flags = ["--prerelease", "--latest=false"] if prerelease else []
        gh("release", "create", tag, "--verify-tag", "--draft", "--title", f"ParticleDrawing {tag[1:]}",
           "--notes-file", str(notes), *flags)
        release = json.loads(gh(*view))
    else:
        raise RuntimeError(released.stderr.strip())
    if release["isPrerelease"] != prerelease:
        raise ValueError(f"GitHub prerelease flag does not match {tag}")
    upload_missing(tag, release, [*(assets / name for name in expected), sums])
    if release["isDraft"]:
        gh("release", "edit", tag, "--draft=false")
        release = json.loads(gh("release", "view", tag, "--json", "url,body"))
    notes.write_text(release["body"], encoding="utf-8")
    with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as summary:
        print(release["url"], file=summary)


if __name__ == "__main__":
    publish(sys.argv[1], Path(sys.argv[2]))
