"""Find launch metadata in the instance and its launcher's shared cache."""

from contextlib import closing
import json
import os
from pathlib import Path
import re
import sqlite3


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def layout(instance):
    if instance.name in {"minecraft", ".minecraft", "game"} and (instance.parent / "mmc-pack.json").is_file():
        return instance.parent, instance
    for name in ("minecraft", ".minecraft", "game"):
        game = instance / name
        if game.is_dir() and ((instance / "mmc-pack.json").is_file()
                              or any((game / folder).is_dir() for folder in ("saves", "mods", "versions"))):
            return instance, game
    return instance, instance


def cache_roots(instance, game, override):
    if override:
        return [override]
    appdata = Path(os.environ["APPDATA"]) if os.environ.get("APPDATA") else None
    roots = []
    for root in dict.fromkeys((game, instance, *instance.parents)):
        roots.extend((root, root / "Install", root / "meta", root / ".minecraft"))
    if appdata:
        roots.extend((appdata / ".minecraft", appdata / "PrismLauncher", appdata / "MultiMC",
                      appdata / "ModrinthApp/meta", appdata / "com.modrinth.theseus/meta"))
    roots.append(Path.home() / "curseforge/minecraft/Install")
    return [root for root in dict.fromkeys(roots)
            if (root / "libraries").is_dir() and (root / "assets").is_dir()]


def launcher_profile(instance, game, root):
    for name in ("launcher_profiles.json", "launcher_profiles_microsoft_store.json"):
        path = root / name
        if not path.is_file():
            continue
        data = read_json(path)
        matching = {key: profile for key, profile in data.get("profiles", {}).items()
                    if (root / (profile.get("gameDir") or "")).resolve() in (instance, game)}
        selected = matching.get(data.get("selectedProfile"))
        if selected:
            return selected
        if matching:
            return max(matching.values(), key=lambda profile: profile.get("lastUsed", ""))
    return {}


def modrinth_version(instance, app_root):
    database = app_root / "app.db"
    if not database.is_file() or instance.parent != app_root / "profiles":
        return None
    queries = (
        """SELECT c.game_version, c.loader_version FROM instances i
           JOIN instance_content_sets c ON c.id = i.applied_content_set_id
           WHERE i.path = ? AND c.loader = 'neoforge'""",
        "SELECT game_version, loader_version FROM profiles WHERE path = ? AND loader = 'neoforge'",
    )
    with closing(sqlite3.connect(database.as_uri() + "?mode=ro", uri=True, timeout=1)) as connection:
        for query in queries:
            try:
                row = connection.execute(query, (instance.name,)).fetchone()
            except sqlite3.OperationalError:
                continue
            if row and all(row):
                return "-".join(row)
    return None


def pack_versions(instance, game):
    for folder in dict.fromkeys((instance, game)):
        curse = folder / "minecraftinstance.json"
        if curse.is_file():
            data = read_json(curse)
            loader = (data.get("baseModLoader") or {}).get("name")
            if loader:
                yield loader
                if data.get("gameVersion"):
                    yield f'{data["gameVersion"]}-{loader}'
        profile = folder / "profile.json"
        if profile.is_file():
            data = read_json(profile).get("metadata", {})
            loader = data.get("loader_version")
            game_version = data.get("game_version")
            if isinstance(loader, dict) and loader.get("id") and game_version:
                yield f'{game_version}-{loader["id"]}'
    modrinth = modrinth_version(instance, instance.parent.parent)
    if modrinth:
        yield modrinth
    log = game / "logs" / "latest.log"
    if log.is_file():
        # Use only version identifiers. Launcher logs can contain session credentials.
        with log.open("rb") as stream:
            content = stream.read(262144).decode("utf-8", errors="replace")
        match = re.search(r"NeoForge mod loading, version ([\w.-]+), for MC ([\w.-]+)", content)
        if match:
            loader, minecraft = match.groups()
        else:
            loader = re.search(r"--fml.neoForgeVersion[ ,=]+([\w.-]+)", content)
            minecraft = re.search(r"--fml.mcVersion[ ,=]+([\w.-]+)", content)
            loader, minecraft = (loader[1] if loader else None), (minecraft[1] if minecraft else None)
        if loader and minecraft:
            yield f"neoforge-{loader}"
            yield f"{minecraft}-neoforge-{loader}"


def find_version_json(instance, game, roots):
    for folder in dict.fromkeys((instance, game)):
        path = folder / f"{folder.name}.json"
        if path.is_file():
            data = read_json(path)
            if isinstance(data, dict) and "id" in data and ("mainClass" in data or "inheritsFrom" in data):
                return path

    local = [path for path in game.glob("*.json") if is_neoforge_json(path)]
    if len(local) == 1:
        return local[0]
    version_ids = tuple(pack_versions(instance, game))
    for root in roots:
        profile = launcher_profile(instance, game, root)
        hints = version_ids or (instance.name, game.name)
        for version_id in (profile.get("lastVersionId"), *hints):
            if not version_id or Path(version_id).name != version_id:
                continue
            path = root / "versions" / version_id / f"{version_id}.json"
            if path.is_file():
                return path
    if version_ids:
        raise ValueError(f"Installed version JSON not found for {version_ids[0]}. Launch the instance normally once.")

    for root in roots:
        candidates = [path for path in (root / "versions").glob("*/*.json")
                      if path.stem == path.parent.name and is_neoforge_json(path)]
        if len(candidates) == 1:
            return candidates[0]
        if len(candidates) > 1:
            break
    raise ValueError("Could not identify a unique installed NeoForge version. Launch the instance once or use --version-json.")


def is_neoforge_json(path):
    try:
        data = read_json(path)
    except (ValueError, OSError):
        return False
    return isinstance(data, dict) and is_neoforge_metadata(data)


def is_neoforge_metadata(data):
    return (str(data.get("mainClass", "")).startswith("net.neoforged.")
            or "--fml.neoForgeVersion" in data.get("arguments", {}).get("game", [])
            or any(item.get("name", "").startswith("net.neoforged:neoforge:") for item in data.get("libraries", [])))
