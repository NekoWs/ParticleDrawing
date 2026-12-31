"""Inventory Kotlin/Java source visibility and JVM descriptors. Run at the repo root after building."""
import argparse
import collections
import csv
import os
import re
import subprocess
from pathlib import Path

HERE = Path(__file__).resolve().parent
PREFIX = "work/nekow/particledrawing/"
# File-level rules also cover Kotlin file facades, nested classes, default arguments and generated bridges.
API = {
    "owner": "ClientParticles ParticleManager ParticleActions ParticleBudget LocalParticleWorld",
    "particle": "ParticleHandle ParticleSpawnSpec SpawnResults ParticleBatch ParticleEmitter EmitterHandle",
    "group": "ParticleGroup Oscillation GroupClock GroupProgramCondition ProgramUpdates ParticleMorphSlot ReadableExit ReadableExpression",
    "geometry": "Draw ReadableShapes AdaptiveCurveParameters CurveSampling",
    "sampling": "ClientPointSets PointSets PointSource SampleAsset ParticleSampling ParticleImageSampler ParticleMeshSampler ParticleTextSampler ParticleTerrainSnapshot ClientParticleTerrain",
    "source": "ClientSources ParticleSources SourceLaunch ParticleRecipe ParticleRecipeMode RecipeEmission ClientEntityParticleEffects EntityParticleEffects",
    "field": "ClientForceFields ParticleForceField ParticleForceFields",
    "region": "ParticleRegion RegionField SourceRegion",
    "light": "LightSample ParticleLights",
    "appearance": "ParticleVisual ParticleStyle ParticleTextures ParticleUvGrid ParticleSheets ParticleRenderOptions ParticleSceneMaterial ReadableAppearance SoftFade VelocityStretch ParticleTrailGeometry ParticleTrailStyle",
    "curve": "ParticleCurve ReadableCurves LifeCurveSugar Ease",
    "value": "Units Color GetterProps ExpressionValues MinecraftCoreFactories",
    "playback": "Animation ClientAnimations ClientEffects ClientKeyframes ClientParticleCameras EffectCallbacks EffectOptions EffectRegistry Effects ParticleCameras ParticleKeyframes Anchor",
    "runtime": "ParticleRuntime",
}
BY_FILE = {s: k for k, names in API.items() for s in names.split()}


def family(source, package):
    if source.startswith("tools/") or re.search(r"/src/[^/]*[Tt]est[^/]*/|/selftest/|/dev/", source):
        return "fixtures"
    name = source.rsplit("/", 1)[-1].split(".")[0]
    if package == "api":
        return BY_FILE[name]
    if package in ("api/procedural", "pointset", "animation/program", "animation/morph",
                   "animation/recipe", "animation/script", "animation/emitter"):
        return package
    if package.startswith("command"):
        return "command"
    if package.startswith("core/network"):
        return "wire"
    if package in ("light", "lighting"):
        return "light"
    if package in ("core/runtime", "runtime"):
        return "runtime"
    if package in ("core/easing", "math", "i18n", "util"):
        return "value"
    if package in ("core/client", "core/server", "render", "core", "animation"):
        if re.search("Recipe|ParticleSources|World$|ParticleFields|EntitySearchBatch|SolidSweepBatch", name):
            return "simulation"
        if re.search("Animation|Playback|Camera|Clock|PendingEffects|Effect|Audio|Uv|VelocityIntegral|Pdrawc|TrackPr|Keyframe", name):
            return "playback"
        if re.search("Exit|Program|Morph", name):
            return "group"
        if re.search("Emitter|TickList|Visibility|ParticleStore|ParticleEngine|Budget|ParticleData|ParticleGroupData|ParticleHandler|LocalParticleSession|TrackBuffer|Takeover", name):
            return "ownership"
        return "render"
    # Loader glue, config, mixins, compatibility aliases and diagnostics.
    return "platform"


def compiler_classpath():
    if os.environ.get("PD_AUDIT_TOOLS"):
        return Path(os.environ["PD_AUDIT_TOOLS"]).read_text(encoding="utf8").strip()
    cache = Path(os.environ.get("GRADLE_USER_HOME", Path.home() / ".gradle")) / "caches/modules-2/files-2.1"
    def library(group, artifact, version):
        base = cache / group / artifact / version
        return next(base.glob(f"*/{artifact}-{version}.jar"))
    compiler = ["kotlin-compiler-embeddable", "kotlin-stdlib", "kotlin-script-runtime", "kotlin-metadata-jvm"]
    libs = [library("org.jetbrains.kotlin", a, "2.4.10") for a in compiler] + [
        library("org.jetbrains.kotlin", "kotlin-reflect", "2.2.21"),
        library("org.jetbrains.kotlinx", "kotlinx-coroutines-core-jvm", "1.10.2"),
        library("org.jetbrains", "annotations", "26.0.2"),
    ]
    return os.pathsep.join(map(str, libs))


def scan(out, jars, *, jvm_only=False):
    cp = compiler_classpath()
    run = [str(Path(os.environ["JAVA_HOME"]) / "bin/java"), "-Xmx3g"]
    out.mkdir(parents=True, exist_ok=True)
    if not jvm_only:
        sources = subprocess.check_output(["git", "-c", "core.quotepath=false", "ls-files", "*.java", "*.kt"],
                                          encoding="utf8").splitlines()
        (out / "sources").write_text("\n".join(sources), encoding="utf8")
    ordered = sorted(jars, key=lambda file: file.name)
    if not ordered or len({file.name for file in ordered}) != len(ordered):
        raise ValueError("Expected nonempty JARs with distinct names")
    (out / "jars").write_text("\n".join(map(str, ordered)), encoding="utf8")
    tool = str(out / "scanner.jar")
    subprocess.run([*run, "-cp", cp, "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", "-no-stdlib", "-no-reflect",
                    "-cp", cp, "-d", tool, HERE / "Inventory.kt"], check=True)
    flags = ["--jvm-only"] if jvm_only else []
    subprocess.run([*run, "-cp", cp + os.pathsep + tool, "InventoryKt", out, *flags], check=True)


def rows(path):
    with path.open(encoding="utf8") as stream:
        for line in stream:
            yield line.rstrip("\r\n").split("\t")


def summarize(out):
    groups = collections.defaultdict(collections.Counter)
    sources = {}
    for path in (out / "sources").read_text(encoding="utf8").splitlines():
        package = path.split(PREFIX)[-1].rpartition("/")[0] if PREFIX in path else "-"
        kind = family(path, package)
        sources[path] = kind
        groups[kind]["files"] += 1
    with (out / "declarations.tsv").open("w", encoding="utf8", newline="") as out_file:
        writer = csv.writer(out_file, delimiter="\t")
        for row in rows(out / "source.tsv"):
            kind = sources[row[0]]
            groups[kind][row[2]] += 1
            for flag in row[-1].split(","):
                if flag:
                    groups[kind][flag] += 1
            writer.writerow([kind, *row])
    artifacts = collections.defaultdict(collections.Counter)
    unique = set()
    with (out / "descriptors.tsv").open("w", encoding="utf8", newline="") as out_file:
        writer = csv.writer(out_file, delimiter="\t")
        for row in rows(out / "jvm.tsv"):
            jar, file, owner, typ, name, descriptor, access, owner_vis, member_vis = row
            package = owner.removeprefix(PREFIX).rpartition("/")[0]
            source = owner.rsplit("/", 1)[1].split("$")[0] if "$$inlined$" in owner else file
            kind = family(source, package)
            groups[kind]["raw"] += 1
            artifacts[jar][typ] += 1
            if "INTERNAL" in (owner_vis, member_vis):
                artifacts[jar]["internal"] += 1
            if int(access) & 4096:
                artifacts[jar]["synthetic"] += 1
            key = (owner, typ, name, descriptor, int(access) & 8)
            if key not in unique:
                unique.add(key)
                groups[kind]["unique"] += 1
            writer.writerow([kind, *row])
    for data, filename, cols in [
        (groups, "families", "files public protected internal extension defaults JvmStatic JvmOverloads raw unique"),
        (artifacts, "artifacts", "class field method internal synthetic"),
    ]:
        with (out / (filename + ".tsv")).open("w", newline="", encoding="utf8") as summary:
            writer = csv.writer(summary, delimiter="\t")
            writer.writerow([filename, *cols.split()])
            for name in sorted(data):
                writer.writerow([name, *(data[name][c] for c in cols.split())])
    print(f"{len(sources)} files, {len(artifacts)} JARs, {len(unique)} distinct JVM descriptors")


def built():
    version = re.search(r"(?m)^mod_version=(.*)$", Path("gradle.properties").read_text(encoding="utf8"))[1]
    for path in ("platforms/neoforge-*/build/libs", "platforms/forge/build/*/libs",
                 "platforms/fabric/build/*/libs", "shared/core/build/libs"):
        yield from Path().glob(f"{path}/*-{version}.jar")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("out", type=Path)
    parser.add_argument("--jars", type=Path, help="use a directory of preselected JARs")
    args = parser.parse_args()
    scan(args.out, args.jars.glob("*.jar") if args.jars else built())
    summarize(args.out)
