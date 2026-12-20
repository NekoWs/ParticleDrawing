"""Prepare and launch an isolated copy of an installed Minecraft client."""

import json
import os
from pathlib import Path
import platform
import re
import shutil
import subprocess
import sys
from zipfile import BadZipFile, ZipFile

try:
    import tomllib
except ImportError:  # Python 3.9 and 3.10
    tomllib = None

from launcher_profiles import cache_roots, find_version_json, is_neoforge_metadata, launcher_profile, read_json


FEATURES = {"has_custom_resolution", "has_quick_plays_support", "is_quick_play_singleplayer"}
TOML_TEXT = re.compile(
    rb'"""(?:\\[\s\S]|(?!""")[\s\S])*?""""{0,2}'
    rb"|'''(?:(?!''')[\s\S])*?''''{0,2}"
    rb'|"(?:\\.|[^"\\\r\n])*"'
    rb"|'[^'\r\n]*'|#[^\r\n]*"
)
MOD_TABLE = re.compile(rb'''\[\[\s*(?:mods|"mods"|'mods')\s*\]\]''')
MOD_ID = re.compile(rb'''(?:modId|"modId"|'modId')\s*=\s*(?:"particledrawing"|'particledrawing')''')
CAPTURE_CLASS = "work/nekow/particledrawing/dev/RecordingCapture.class"


def declares_particle_drawing(metadata):
    metadata = metadata.removeprefix(b"\xef\xbb\xbf")
    if tomllib is not None:
        try:
            declarations = tomllib.loads(metadata.decode("utf-8")).get("mods", [])
        except (UnicodeError, tomllib.TOMLDecodeError):
            return False
        return isinstance(declarations, list) and any(
            isinstance(mod, dict) and mod.get("modId") == "particledrawing"
            for mod in declarations
        )
    return declares_particle_drawing_legacy(metadata)


def declares_particle_drawing_legacy(metadata):
    # Forge and NeoForge declare each contained mod in a top-level [[mods]] table.
    # Ignore comments and multiline text (which may contain sample metadata).
    # Python 3.9 and 3.10 lack tomllib, so inspect only the loader's declaration tables.
    def without_comment_or_multiline(match):
        token = match.group()
        if token.startswith(b"#"):
            return b""
        if token.startswith((b'"""', b"'''")):
            value = token[3:-3]
            return b'"particledrawing"' if value in (b"particledrawing", b"\nparticledrawing", b"\r\nparticledrawing") else b'""'
        return token

    in_mod_table = False
    value_depth = 0
    for line in TOML_TEXT.sub(without_comment_or_multiline, metadata).splitlines():
        line = line.strip()
        if not value_depth and line.startswith(b"["):
            in_mod_table = MOD_TABLE.fullmatch(line) is not None
        elif not value_depth and in_mod_table and MOD_ID.fullmatch(line):
            return True
        # A field can contain an array spanning multiple lines. Its nested
        # brackets must not be interpreted as a switch to a different table.
        unquoted = TOML_TEXT.sub(b"", line)
        value_depth += unquoted.count(b"[") - unquoted.count(b"]")
    return False


def is_particle_drawing(jar):
    try:
        with ZipFile(jar) as archive:
            for name in ("META-INF/neoforge.mods.toml", "META-INF/mods.toml"):
                if name in archive.namelist() and declares_particle_drawing(archive.read(name)):
                    return True
    except BadZipFile as error:
        raise ValueError(f"Invalid mod JAR: {jar}") from error
    return False


def properties_value(value):
    units = value.encode("utf-16-be")
    escaped = []
    for i in range(0, len(units), 2):
        code = int.from_bytes(units[i:i + 2], "big")
        escaped.append(chr(code) if 33 <= code < 127 and chr(code) != "\\" else f"\\u{code:04x}")
    return "".join(escaped)


def supports_capture(jar):
    with ZipFile(jar) as archive:
        return CAPTURE_CLASS in archive.namelist() and b"capture.ready" in archive.read(CAPTURE_CLASS)


def prepare_profile(instance, profile, shader_pack, mod_jar, build_mod):
    for name in ("config", "defaultconfigs", "resourcepacks", "shaderpacks", "animations", "kubejs", "scripts"):
        source = instance / name
        if source.is_dir():
            shutil.copytree(source, profile / name)

    mods = profile / "mods"
    mods.mkdir()
    installed = []
    for jar in (instance / "mods").glob("*.jar"):
        if is_particle_drawing(jar):
            installed.append(jar)
        else:
            shutil.copy2(jar, mods / jar.name)
    if mod_jar is None and len(installed) > 1:
        raise ValueError("Multiple ParticleDrawing JARs found; choose a replacement with --mod-jar")
    if mod_jar is None:
        mod_jar = installed[0] if installed and supports_capture(installed[0]) else build_mod()
    if not is_particle_drawing(mod_jar) or not supports_capture(mod_jar):
        raise ValueError(f"ParticleDrawing JAR lacks automated capture support: {mod_jar}")
    print(f"ParticleDrawing: {mod_jar}", flush=True)
    shutil.copy2(mod_jar, mods / mod_jar.name)

    if shader_pack:
        configure_shader(profile, shader_pack)


def configure_shader(profile, shader_pack):
    iris = profile / "config" / "iris.properties"
    iris.parent.mkdir(exist_ok=True)
    previous = iris.read_text(encoding="latin-1").splitlines() if iris.is_file() else []
    settings = [line for line in previous if not re.match(r"\s*(enableShaders|shaderPack)(?:\s|=|:)", line)]
    settings.extend(("enableShaders=true", f"shaderPack={properties_value(shader_pack)}"))
    iris.write_text("\n".join(settings) + "\n", encoding="latin-1")


def allowed(rules):
    if not rules:
        return True
    result = False
    machine = platform.machine().lower()
    architectures = {"amd64", "x86_64"} if machine in {"amd64", "x86_64"} else {machine}
    for rule in rules:
        system = rule.get("os", {})
        if system.get("name", "windows") != "windows":
            continue
        if "arch" in system and system["arch"] not in architectures:
            continue
        if "version" in system and not re.search(system["version"], platform.version()):
            continue
        if any((key in FEATURES) != value for key, value in rule.get("features", {}).items()):
            continue
        result = rule["action"] == "allow"
    return result


def metadata_arguments(entries, values):
    for entry in entries:
        if isinstance(entry, str):
            arguments = [entry]
        elif allowed(entry.get("rules")):
            value = entry["value"]
            arguments = [value] if isinstance(value, str) else value
        else:
            continue
        for argument in arguments:
            yield re.sub(r"\$\{([^}]+)\}", lambda match: str(values[match[1]]), argument)


def library_path(libraries, item):
    artifact = item.get("downloads", {}).get("artifact")
    if artifact and "path" in artifact:
        return libraries / artifact["path"]
    coordinate, _, extension = item["name"].partition("@")
    group, name, version, *classifier = coordinate.split(":")
    filename = "-".join([name, version, *classifier]) + "." + (extension or "jar")
    return libraries.joinpath(*group.split("."), name, version, filename)


def merge_metadata(parent, child):
    libraries = {}
    for item in parent.get("libraries", []) + child.get("libraries", []):
        group, name, _, *classifier = item["name"].partition("@")[0].split(":")
        libraries[(group, name, *classifier)] = item
    return {
        **parent, **child, "libraries": list(libraries.values()),
        "arguments": {
            kind: parent.get("arguments", {}).get(kind, []) + child.get("arguments", {}).get(kind, [])
            for kind in ("jvm", "game")
        },
    }


def version_metadata(path, version_dirs, seen=()):
    path = path.resolve()
    if path in seen:
        raise ValueError(f"Circular version inheritance: {path}")
    metadata = read_json(path)
    if parent := metadata.get("inheritsFrom"):
        parents = [folder / parent / f"{parent}.json" for folder in version_dirs]
        installed = next((candidate for candidate in parents if candidate.is_file()), parents[0])
        base, client = version_metadata(installed, version_dirs, (*seen, path))
        return merge_metadata(base, metadata), metadata.get("jar", client)
    return metadata, metadata.get("jar", metadata["id"])


def prism_metadata(instance, home, components):
    if "net.minecraft" not in components or "net.neoforged" not in components:
        raise ValueError("Recording requires an installed NeoForge client.")
    if set(components) - {"net.minecraft", "net.neoforged", "org.lwjgl3"}:
        raise ValueError("This Prism instance has additional launch components beyond Minecraft, LWJGL and NeoForge.")
    patches = {path.stem: read_json(path) for path in (instance / "patches").glob("*.json")}
    if set(patches) - set(components):
        raise ValueError("This Prism instance has additional custom launch components.")
    metadata = {}
    extra_jvm = []
    for uid in ("org.lwjgl3", "net.minecraft"):
        if uid in components:
            component = read_json(home / "meta" / uid / f"{components[uid]}.json")
            patch = patches.get(uid, {})
            extra_jvm.extend(patch.get("+jvmArgs", []))
            component = {**component, **patch,
                         "libraries": patch.get("libraries", component.get("libraries", [])) + patch.get("+libraries", [])}
            metadata = merge_metadata(metadata, component)
    client = library_path(home / "libraries", metadata["mainJar"])
    installer = library_path(home / "libraries", {"name": f'net.neoforged:neoforge:{components["net.neoforged"]}:installer'})
    with ZipFile(installer) as archive:
        loader = json.loads(archive.read("version.json"))
    patch = patches.get("net.neoforged", {})
    if patch.get("minecraftArguments") or patch.get("arguments") or patch.get("mainClass"):
        raise ValueError("The Prism NeoForge patch replaces the installed loader's launch entry point or arguments.")
    loader["libraries"].extend(patch.get("+libraries", []))
    extra_jvm.extend(patch.get("+jvmArgs", []))
    metadata["arguments"] = {
        "jvm": [*extra_jvm, "-Djava.library.path=${natives_directory}", "-cp", "${classpath}"],
        "game": metadata["minecraftArguments"].split(),
    }
    if min(metadata.get("compatibleJavaMajors", [21])) >= 25:
        metadata["arguments"]["jvm"].insert(0, "--enable-native-access=ALL-UNNAMED")
    return merge_metadata(metadata, loader), client


def installed_metadata(args):
    instance = args.instance
    roots = cache_roots(instance, args.game_dir, args.minecraft_root)
    if args.version_json is None and (instance / "mmc-pack.json").is_file():
        pack = read_json(instance / "mmc-pack.json")
        components = {entry["uid"]: entry["version"] for entry in pack["components"]}
        minecraft = f'{components.get("net.minecraft", "")}.json'
        home = next((root for root in roots if (root / "meta/net.minecraft" / minecraft).is_file()),
                    args.minecraft_root or instance.parent.parent)
        metadata, client = prism_metadata(instance, home, components)
        return metadata, client, home, None
    path = args.version_json or find_version_json(instance, args.game_dir, roots)
    version_root = next((parent.parent for parent in path.parents if parent.name == "versions"), None)
    home = args.minecraft_root or (version_root if version_root in roots else next(iter(roots), version_root))
    if home is None:
        raise ValueError("No launcher cache found; use --minecraft-root to point to the installed libraries and assets.")
    version_dirs = list(dict.fromkeys(root / "versions" for root in (version_root, home) if root))
    metadata, client_id = version_metadata(path, version_dirs)
    if not is_neoforge_metadata(metadata):
        raise ValueError(f"Recording requires a NeoForge launch version: {path}")
    clients = [folder / client_id / f"{client_id}.jar" for folder in version_dirs]
    if client_id == path.stem:
        clients.insert(0, path.parent / f"{client_id}.jar")
    client = next((candidate for candidate in clients if candidate.is_file()), clients[0])
    return metadata, client, home, path.parent


def installed_jars(metadata, client, libraries, natives, version_dir):
    jars = []
    if version_dir:
        for name in (version_dir.name + "-natives", "natives"):
            folder = version_dir / name
            if folder.is_dir():
                shutil.copytree(folder, natives, dirs_exist_ok=True)
                break
    for item in metadata["libraries"]:
        if not allowed(item.get("rules")):
            continue
        downloads = item.get("downloads", {})
        classpath = item.get("includeInClasspath", item.get("include_in_classpath", True))
        if classpath and (downloads.get("artifact") or not item.get("natives")):
            jars.append(library_path(libraries, item))
        classifier = item.get("natives", {}).get("windows")
        if classifier:
            bits = "64" if sys.maxsize > 2**32 else "32"
            artifact = downloads.get("classifiers", {}).get(classifier.replace("${arch}", bits))
            if artifact:
                archive_path = libraries / artifact["path"]
                with ZipFile(archive_path) as archive:
                    for member in archive.namelist():
                        if member.lower().endswith(".dll"):
                            (natives / Path(member).name).write_bytes(archive.read(member))
    jars.append(client)
    missing = [path for path in jars if not path.is_file()]
    if missing:
        raise ValueError(f"Missing launch file: {missing[0]} ({len(missing)} total). Launch the instance normally once.")
    return os.pathsep.join(map(str, dict.fromkeys(jars)))


def java_args(args, profile):
    natives = profile / "natives"
    natives.mkdir()
    values = {
        "natives_directory": natives, "game_directory": profile,
        "resolution_width": args.width, "resolution_height": args.height,
        "quickPlaySingleplayer": "recording", "quickPlayPath": profile / "quick-play.json",
        "auth_player_name": "Dev", "auth_uuid": "00000000000000000000000000000001", "auth_access_token": "0",
        "clientid": "0", "auth_xuid": "0", "user_type": "legacy", "user_properties": "{}",
    }
    if args.launch_args:
        entries = read_json(args.launch_args)
        if not isinstance(entries, list) or not entries or not all(isinstance(entry, str) for entry in entries):
            raise ValueError("--launch-args must be a JSON array of Java arguments")
        return recording_arguments(list(metadata_arguments(entries, values)), values)
    metadata, client, home, version_dir = args.installation
    libraries = home / "libraries"
    asset_index = metadata.get("assetIndex", {}).get("id", metadata.get("assets"))
    assets = home / "assets"
    if not (assets / "indexes" / f"{asset_index}.json").is_file():
        raise ValueError(f"Missing installed asset index: {asset_index}")
    values.update({
        "launcher_name": "ParticleDrawing", "launcher_version": "1",
        "classpath": installed_jars(metadata, client, libraries, natives, version_dir), "library_directory": libraries,
        "classpath_separator": os.pathsep, "version_name": metadata["id"],
        "assets_root": assets, "assets_index_name": asset_index, "version_type": metadata.get("type", "release"),
    })
    jvm = list(metadata_arguments(metadata["arguments"]["jvm"], values))
    game = list(metadata_arguments(metadata["arguments"]["game"], values))
    return recording_arguments([*jvm, metadata["mainClass"], *game], values)


def recording_arguments(arguments, values):
    if (arguments.count("--gameDir") != 1
            or arguments[arguments.index("--gameDir") + 1:][:1] != [str(values["game_directory"])]
            or any(arg.startswith("--gameDir=") for arg in arguments)):
        raise ValueError("Launch arguments must use --gameDir ${game_directory} exactly once")
    for flag, key in (("--width", "resolution_width"), ("--height", "resolution_height"),
                      ("--quickPlayPath", "quickPlayPath"), ("--quickPlaySingleplayer", "quickPlaySingleplayer")):
        if any(arg.startswith(flag + "=") for arg in arguments):
            raise ValueError(f"Use separate arguments for {flag} and its value")
        if flag not in arguments:
            arguments.extend((flag, str(values[key])))
        elif arguments.count(flag) != 1 or arguments[arguments.index(flag) + 1:][:1] != [str(values[key])]:
            raise ValueError(f"Use {flag} ${{{key}}} or omit it from launch arguments")
    if any(arg.split("=")[0] in {"--quickPlayMultiplayer", "--quickPlayRealms", "--server", "--port"}
           for arg in arguments):
        raise ValueError("Recording arguments must target the local singleplayer world")
    return ["-Dpd.backgroundCapture=true",
            f'-Dorg.lwjgl.system.SharedLibraryExtractPath={values["natives_directory"] / "lwjgl"}',
            *arguments]


def minecraft_release(installation):
    metadata, client, _, _ = installation
    game = metadata.get("arguments", {}).get("game", [])
    if "--fml.mcVersion" in game:
        return game[game.index("--fml.mcVersion") + 1]
    if client.is_file():
        with ZipFile(client) as archive:
            if "version.json" in archive.namelist():
                return json.loads(archive.read("version.json"))["id"]
    return re.split(r"-neoforge|-forge", metadata["id"])[0]


def java_candidates(args, home):
    if args.java_home:
        yield args.java_home.resolve() / "bin" / "java.exe"
        return
    config = args.instance / "instance.cfg"
    for path in (config, home / "prismlauncher.cfg", home / "multimc.cfg"):
        if path.is_file():
            settings = dict(line.split("=", 1) for line in path.read_text(encoding="utf-8-sig").splitlines() if "=" in line)
            if settings.get("JavaPath") and (path != config or settings.get("OverrideJavaLocation") == "true"):
                yield Path(settings["JavaPath"]).with_name("java.exe")
    profile = launcher_profile(args.instance, args.game_dir, home)
    if profile.get("javaDir"):
        yield Path(profile["javaDir"]).with_name("java.exe")
    for name in ("JAVA_HOME", "JAVA_HOME_21_X64", "JAVA_HOME_25_X64"):
        if os.environ.get(name):
            yield Path(os.environ[name]) / "bin" / "java.exe"
    if java := shutil.which("java.exe"):
        yield Path(java).resolve()
    for root in (home / "java", home / "java_versions", home / "runtime", home.parent / "runtime"):
        if root.is_dir():
            yield from sorted(root.glob("**/bin/java.exe"))
    for name in ("ProgramFiles", "LOCALAPPDATA"):
        if not os.environ.get(name):
            continue
        root = Path(os.environ[name])
        if name == "LOCALAPPDATA":
            root /= "Programs"
        for vendor in ("Zulu", "Java", "Eclipse Adoptium", "Microsoft", "BellSoft"):
            yield from sorted((root / vendor).glob("*/bin/java.exe"))


def java_major(java):
    release = java.parent.parent / "release"
    if release.is_file():
        version = release.read_bytes()
    else:
        try:
            result = subprocess.run([str(java), "-version"], capture_output=True, timeout=5,
                                    creationflags=subprocess.CREATE_NO_WINDOW)
        except (OSError, subprocess.TimeoutExpired):
            return None
        version = result.stderr
    match = re.search(rb'(?:JAVA_VERSION=|version\s+)"(?:1\.)?(\d+)', version)
    return int(match[1]) if match else None


def select_java(args):
    metadata, _, home, _ = args.installation or ({}, None, args.instance, None)
    required = (metadata.get("javaVersion") or {}).get("majorVersion")
    if metadata and not required:
        required = 25 if minecraft_release(args.installation).startswith("26.") else 21
    for path in dict.fromkeys(java_candidates(args, home)):
        if path.is_file() and (args.java_home or not required or java_major(path) == required):
            return path
    version = f" {required}" if required else ""
    raise ValueError(f"No compatible Java{version} found. Install it or specify its directory with --java-home.")


def fallback_mod(args, root):
    if not args.installation:
        raise ValueError("Supply --mod-jar or install a capture-capable ParticleDrawing JAR.")
    minecraft = minecraft_release(args.installation)
    target = root / "platforms" / f"neoforge-{minecraft}"
    if not (target / "target.properties").is_file():
        raise ValueError(f"No ParticleDrawing capture target for Minecraft {minecraft}.")
    pattern = f"particledrawing-{minecraft}-neoforge-*.jar"
    candidates = [jar for jar in (target / "build/libs").glob(pattern)
                  if not jar.name.endswith("-sources.jar") and supports_capture(jar)]
    if candidates:
        return max(candidates, key=lambda jar: (jar.stat().st_mtime_ns, jar.name))
    java = args.java
    if not (java.parent / "javac.exe").is_file():
        java = next((path for path in java_candidates(args, args.installation[2])
                     if (path.parent / "javac.exe").is_file() and java_major(path) == java_major(args.java)), None)
        if java is None:
            raise ValueError(f"A JDK is required to build ParticleDrawing for Minecraft {minecraft}.")
    print(f"Building ParticleDrawing for Minecraft {minecraft}...", flush=True)
    from gradle_job import run_gradle

    command = ["-p", str(target), "jar"]
    if args.offline:
        command.append("--offline")
    result = run_gradle(root, java, command)
    if result:
        raise subprocess.CalledProcessError(result, command)
    candidates = [jar for jar in (target / "build/libs").glob(pattern)
                  if not jar.name.endswith("-sources.jar") and supports_capture(jar)]
    if not candidates:
        raise ValueError(f"Gradle did not produce a capture-capable JAR for Minecraft {minecraft}.")
    return max(candidates, key=lambda jar: (jar.stat().st_mtime_ns, jar.name))


def java_launch(args, profile):
    java = str(args.java)
    launch_file = profile / "recording-java.args"
    try:
        arguments = java_args(args, profile)
    except KeyError as error:
        raise ValueError(f"Unsupported launch metadata field: {error}") from error
    # The Windows Java launcher reads @files in the system code page and interprets quoted backslashes.
    escaped = ['"' + argument.replace("\\", "\\\\").replace('"', '\\"') + '"' for argument in arguments]
    launch_file.write_text("\n".join(escaped) + "\n", encoding="mbcs")
    return java, subprocess.list2cmdline([java, f"@{launch_file}"])
