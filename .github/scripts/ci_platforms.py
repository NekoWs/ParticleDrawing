"""Build loader targets sequentially and stage the tested release files."""

from dataclasses import dataclass
from pathlib import Path
import argparse
import os
import re
import shutil
import signal

from ci_gradle import build, exit_on_signal, gradle, server


def properties(path):
    return dict(line.split("=", 1) for line in path.read_text(encoding="utf-8").splitlines()
                if line.strip() and not line.lstrip().startswith("#"))


@dataclass(frozen=True)
class Target:
    loader: str
    minecraft: str
    project: Path

    @property
    def output(self):
        root = self.project / "build"
        return root / self.minecraft if self.loader in ("fabric", "forge") else root

    @property
    def supported_loaders(self):
        if self.loader == "forge" and self.minecraft == "1.20.1":
            return ("forge", "neoforge")
        return (self.loader,)

    @property
    def runtime_files(self):
        files = {"jar": ".jar"}
        # Kotlin for Forge 4 exports all of kotlin.* from the loader module.
        if self.loader in ("forge", "neoforge") and self.minecraft in (
                "1.20", "1.20.1", "1.20.2", "1.20.3", "1.20.4"):
            files["kff"] = "-kff.jar"
        return files

    @property
    def release_suffixes(self):
        return (*self.runtime_files.values(), "-sources.jar")

    def artifact(self, mod):
        return f"{mod['mod_id']}-{self.minecraft}-{self.loader}-{mod['mod_version']}"


def targets(loader):
    if loader == "neoforge":
        descriptors = Path("platforms").glob("neoforge-*/target.properties")
        found = [Target(loader, properties(path)["minecraft_version"], path.parent) for path in descriptors]
    elif loader in ("fabric", "forge"):
        project = Path("platforms") / loader
        # The manual release workflow also reads tags that predate Forge.
        if loader == "forge" and not project.exists():
            return []
        found = [Target(loader, path.parent.name, project) for path in project.glob("targets/*/target.properties")]
    else:
        raise ValueError(f"Unknown loader {loader}")
    if not found or len(found) != len({target.minecraft for target in found}):
        raise ValueError(f"Missing or duplicate {loader} targets")
    return sorted(found, key=lambda target: tuple(map(int, target.minecraft.split("."))))


def build_order(loader, mode):
    # Check new game APIs first. Keep the publishing order in targets() independent.
    ordered = targets(loader)[::-1]
    if mode == "full":
        return ordered
    if loader == "forge":
        # Exercise SimpleChannel, ChannelBuilder, and the non-SRG runtime.
        return [target for target in ordered if target.minecraft in {"1.20.1", "1.20.2", "1.20.6"}]
    # 1.21.11 reuses the 26.2 adapter but renders through the 1.21 OpenGL path.
    versions = {ordered[0].minecraft, "1.21.11", "1.21.1", "1.20.6"}
    versions.update({"1.20.2", "1.20.4"} if loader == "neoforge" else {"1.20.1"})
    # Both loaders compile these adapters. A shared pass must work with each API.
    for target in ordered:
        adapter = Path("platforms") / f"neoforge-{target.minecraft}" / "src/main/kotlin"
        if (adapter / "work/nekow/particledrawing/core/client/SceneParticleGraphics.kt").is_file():
            versions.add(target.minecraft)
    if not any(target.minecraft == "1.21.1" for target in ordered):
        raise ValueError(f"Missing {loader} 1.21.1 baseline target")
    return [target for target in ordered if target.minecraft in versions]


def check_tag(tag, mod):
    if not re.fullmatch(r"v[0-9][0-9A-Za-z.+-]*", tag):
        raise ValueError(f"Invalid version tag {tag!r}")
    if tag != f"v{mod['mod_version']}":
        raise ValueError(f"Tag {tag!r} does not match mod_version {mod['mod_version']!r}")


def version_type(version):
    version = version.upper()
    if "ALPHA" in version:
        return "alpha"
    if "BETA" in version or "RC" in version:
        return "beta"
    return "release"


def staging_directory(value):
    # Gradle's project.uri accepts remote URLs too. Only pass an absolute disk path.
    path = Path(value)
    if not value or value.startswith(("//", "\\\\")) or (not path.is_absolute() and ":" in value):
        raise argparse.ArgumentTypeError("Maven staging needs a local directory")
    return path.resolve()


def shard_targets(found, shard):
    if not re.fullmatch(r"[1-9][0-9]*/[1-9][0-9]*", shard):
        raise ValueError(f"Invalid shard {shard}")
    index, total = map(int, shard.split("/"))
    if not index <= total <= len(found):
        raise ValueError(f"Invalid shard {shard} for {len(found)} targets")
    return found[index - 1::total]


def build_target(target, mode, mod, artifacts, central, staging_init, shared_tested=False):
    print(f"::group::{target.loader} / Minecraft {target.minecraft}", flush=True)
    try:
        tasks = ["compileKotlin", "compileJava", "test"] if mode == "quick" and target.loader != "forge" else ["build"]
        if shared_tested and mode == "full" and target.loader == "neoforge":
            # The prerequisite job already ran the core suite. Keep platform tests
            # on every baseline and any target with its own tests.
            tasks += ["-x", ":pdraw-core:test"]
            if target not in build_order(target.loader, "quick") and not (target.project / "src/test").is_dir():
                tasks += ["-x", ":test"]
        if central:
            tasks += ["--init-script", str(staging_init), f"-PpdCiMavenRepository={central}",
                      "publishMavenPublicationToCiStagingRepository"]
        command = gradle(target.project, target.loader, target.minecraft)
        result = build([*command, "--daemon", *tasks])
        if result:
            print(f"::error::{target.loader} / Minecraft {target.minecraft}: Gradle build or tests failed ({result}).")
            return result
        if mode == "quick":
            return 0
        result = server(target.project, target.loader, target.minecraft)
        if result:
            print(f"::error::{target.loader} / Minecraft {target.minecraft}: server self-test failed ({result}).")
            return result
        # Forge needs its development JAR before the runner frees this target's build directory.
        consumer = Path('tools/loader-consumers') / target.loader
        if ((target.loader, target.minecraft) in {('forge', '1.20.1'), ('fabric', '26.3')}
                and (consumer / 'build.gradle').is_file()):
            result = build([*gradle(consumer, 'consumer'), '--daemon', 'verifyConsumer'])
            if result:
                print(f'::error::{target.loader} / Minecraft {target.minecraft}: consumer failed ({result}).')
                return result
        name = target.artifact(mod)
        for suffix in target.release_suffixes:
            jar = target.output / "libs" / (name + suffix)
            if not jar.is_file() or jar.stat().st_size == 0:
                raise ValueError(f"Missing build artifact {jar}")
            shutil.copy2(jar, artifacts / jar.name)
        return 0
    finally:
        print("::endgroup::", flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("loader", choices=("neoforge", "fabric", "forge"))
    parser.add_argument("mode", choices=("quick", "full"))
    parser.add_argument("--artifacts", type=Path)
    parser.add_argument("--central", type=staging_directory, help="Stage the Maven publication on disk only")
    parser.add_argument("--tag", default="")
    parser.add_argument("--shard", default="1/1")
    parser.add_argument("--shared-tested", action="store_true")
    args = parser.parse_args()
    if args.mode == "full" and args.artifacts is None:
        parser.error("Full builds need an artifact directory")
    if args.central and (args.mode != "full" or args.loader != "neoforge"):
        parser.error("Maven staging needs a full NeoForge build")
    mod = properties(Path("gradle.properties"))
    if args.tag:
        check_tag(args.tag, mod)
    found = shard_targets(build_order(args.loader, args.mode), args.shard)
    if args.artifacts:
        args.artifacts.mkdir(parents=True, exist_ok=True)
    staging_init = Path(__file__).resolve().with_name("maven-staging.init.gradle")
    for index, target in enumerate(found, 1):
        print(f"[{index}/{len(found)}] {target.loader} / Minecraft {target.minecraft} ({args.mode})", flush=True)
        result = build_target(target, args.mode, mod, args.artifacts, args.central, staging_init, args.shared_tested)
        if result:
            return result
        if args.mode == "full" and "GITHUB_ACTIONS" in os.environ:
            # Keep user-home caches while freeing per-version output on the hosted runner.
            shutil.rmtree(target.output)
    return 0


if __name__ == "__main__":
    signal.signal(signal.SIGTERM, exit_on_signal)
    raise SystemExit(main())
