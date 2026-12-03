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


FEATURES = {"has_custom_resolution", "has_quick_plays_support", "is_quick_play_singleplayer"}
MOD_ID = re.compile(rb'(?m)^\s*modId\s*=\s*["\']particledrawing["\']')
CAPTURE_CLASS = "work/nekow/particledrawing/dev/RecordingCapture.class"


def is_particle_drawing(jar):
    try:
        with ZipFile(jar) as archive:
            for name in ("META-INF/neoforge.mods.toml", "META-INF/mods.toml"):
                if name in archive.namelist() and MOD_ID.search(archive.read(name)):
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


def instance_game_dir(instance):
    if (instance / "mmc-pack.json").is_file():
        for name in ("minecraft", ".minecraft"):
            if (instance / name).is_dir():
                return instance / name
    return instance


def prepare_profile(instance, profile, shader_pack, mod_jar):
    for name in ("config", "defaultconfigs", "resourcepacks", "shaderpacks", "animations", "kubejs", "scripts"):
        source = instance / name
        if source.is_dir():
            shutil.copytree(source, profile / name)

    mods = profile / "mods"
    mods.mkdir()
    capture_mod = None
    for jar in (instance / "mods").glob("*.jar"):
        if is_particle_drawing(jar):
            if mod_jar:
                continue
            if capture_mod:
                raise ValueError("Multiple ParticleDrawing JARs found; choose a replacement with --mod-jar")
            capture_mod = jar
        shutil.copy2(jar, mods / jar.name)
    if mod_jar:
        if not is_particle_drawing(mod_jar):
            raise ValueError("--mod-jar must be a built ParticleDrawing mod JAR")
        shutil.copy2(mod_jar, mods / mod_jar.name)
        capture_mod = mod_jar
    if capture_mod is None:
        raise ValueError("Install a capture-capable ParticleDrawing JAR or supply --mod-jar")
    with ZipFile(capture_mod) as archive:
        if CAPTURE_CLASS not in archive.namelist() or b"capture.ready" not in archive.read(CAPTURE_CLASS):
            raise ValueError(f"ParticleDrawing JAR lacks automated capture support: {capture_mod}. Use --mod-jar.")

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


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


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


def version_metadata(path, versions, seen=()):
    path = path.resolve()
    if path in seen:
        raise ValueError(f"Circular version inheritance: {path}")
    metadata = read_json(path)
    if parent := metadata.get("inheritsFrom"):
        base, client = version_metadata(versions / parent / f"{parent}.json", versions, (*seen, path))
        return merge_metadata(base, metadata), metadata.get("jar", client)
    return metadata, metadata.get("jar", metadata["id"])


def prism_metadata(instance, home):
    if (instance / "patches").is_dir() and any((instance / "patches").glob("*.json")):
        raise ValueError("Prism instances with custom component patches require --launch-args")
    components = {entry["uid"]: entry["version"] for entry in read_json(instance / "mmc-pack.json")["components"]}
    if set(components) - {"net.minecraft", "net.neoforged", "org.lwjgl3"} or "net.neoforged" not in components:
        raise ValueError("This Prism component set requires --launch-args and a capture-capable client")
    metadata = {}
    for uid in ("org.lwjgl3", "net.minecraft"):
        if uid in components:
            component = read_json(home / "meta" / uid / f"{components[uid]}.json")
            metadata = merge_metadata(metadata, component)
    client = library_path(home / "libraries", metadata["mainJar"])
    installer = library_path(home / "libraries", {"name": f'net.neoforged:neoforge:{components["net.neoforged"]}:installer'})
    with ZipFile(installer) as archive:
        loader = json.loads(archive.read("version.json"))
    metadata["arguments"] = {
        "jvm": ["-Djava.library.path=${natives_directory}", "-cp", "${classpath}"],
        "game": metadata["minecraftArguments"].split(),
    }
    if min(metadata.get("compatibleJavaMajors", [21])) >= 25:
        metadata["arguments"]["jvm"].insert(0, "--enable-native-access=ALL-UNNAMED")
    return merge_metadata(metadata, loader), client


def installed_metadata(args):
    instance = args.instance
    if args.version_json is None and (instance / "mmc-pack.json").is_file():
        home = args.minecraft_root or instance.parent.parent
        metadata, client = prism_metadata(instance, home)
        return metadata, client, home, None
    path = args.version_json or instance / f"{instance.name}.json"
    if not path.is_file():
        raise ValueError("No launch metadata found; supply --version-json or --launch-args")
    if args.minecraft_root:
        home = args.minecraft_root
    else:
        home = next((parent.parent for parent in path.parents if parent.name == "versions"), None)
        if home is None:
            raise ValueError("Supply --minecraft-root for version JSON outside a versions directory")
    metadata, client_id = version_metadata(path, home / "versions")
    client = home / "versions" / client_id / f"{client_id}.jar"
    if client_id == path.stem and (path.parent / f"{client_id}.jar").is_file():
        client = path.parent / f"{client_id}.jar"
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
        if downloads.get("artifact") or not item.get("natives"):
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
    metadata, client, home, version_dir = installed_metadata(args)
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


def prism_java(instance):
    if not (instance / "mmc-pack.json").is_file():
        return None
    config = instance / "instance.cfg"
    if config.is_file():
        settings = dict(line.split("=", 1) for line in config.read_text(encoding="utf-8-sig").splitlines() if "=" in line)
        if settings.get("OverrideJavaLocation") == "true" and settings.get("JavaPath"):
            configured = Path(settings["JavaPath"])
            java = configured.with_name("java.exe")
            if java.is_file():
                return str(java)
    return None


def java_launch(args, profile):
    java_home = args.java_home or os.environ.get("JAVA_HOME")
    java = prism_java(args.instance) if not args.java_home else None
    if not java:
        java = str(Path(java_home).resolve() / "bin" / "java.exe") if java_home else shutil.which("java.exe")
    if not java or not Path(java).is_file():
        raise ValueError("Use --java-home to specify a JDK compatible with the installed instance")
    launch_file = profile / "recording-java.args"
    try:
        arguments = java_args(args, profile)
    except KeyError as error:
        raise ValueError(f"Unsupported launch metadata field: {error}") from error
    # The Windows Java launcher reads @files in the system code page and interprets quoted backslashes.
    escaped = ['"' + argument.replace("\\", "\\\\").replace('"', '\\"') + '"' for argument in arguments]
    launch_file.write_text("\n".join(escaped) + "\n", encoding="mbcs")
    return java, subprocess.list2cmdline([java, f"@{launch_file}"])
