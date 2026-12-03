"""Create a disposable test world from the installed client's flat-world preset."""

import gzip
import json
from struct import pack
from zipfile import ZipFile


def nbt_string(value):
    data = value.encode("utf-8")
    return pack(">H", len(data)) + data


def nbt_value(value):
    if isinstance(value, dict):
        return 10, b"".join(nbt_tag(key, item) for key, item in value.items()) + b"\0"
    if isinstance(value, str):
        return 8, nbt_string(value)
    if isinstance(value, bool):
        return 1, bytes([value])
    if isinstance(value, int):
        return (3, pack(">i", value)) if -(2**31) <= value < 2**31 else (4, pack(">q", value))
    if isinstance(value, float):
        return 6, pack(">d", value)
    if isinstance(value, list):
        items = [nbt_value(item) for item in value]
        kind = items[0][0] if items else 0
        if any(tag != kind for tag, _ in items):
            raise ValueError("Mixed NBT list in the installed flat-world preset")
        return 9, pack(">Bi", kind, len(items)) + b"".join(data for _, data in items)
    raise ValueError("Unsupported value in the installed flat-world preset")


def nbt_tag(name, value):
    kind, data = nbt_value(value)
    return bytes([kind]) + nbt_string(name) + data


def create_world(save, client):
    with ZipFile(client) as archive:
        try:
            version = json.loads(archive.read("version.json"))
            preset = json.loads(archive.read("data/minecraft/worldgen/world_preset/flat.json"))
        except KeyError as error:
            raise ValueError("The client has no flat-world preset. Supply a saved world with --world.") from error
    data_version = version["world_version"]
    level = {
        "LevelName": "ParticleDrawing test",
        "version": 19133,
        "DataVersion": data_version,
        "Version": {"Name": version["name"], "Id": data_version,
                    "Series": version.get("series_id", "main"), "Snapshot": not version["stable"]},
        "GameType": 1,
        "allowCommands": True,
    }
    settings = {"seed": 2**32, "bonus_chest": False, "dimensions": preset["dimensions"]}
    save.mkdir(parents=True)
    if version["id"].startswith("26."):
        settings["generate_structures"] = False
        path = save / "data" / "minecraft" / "world_gen_settings.dat"
        path.parent.mkdir(parents=True)
        path.write_bytes(gzip.compress(nbt_tag("", {"DataVersion": data_version, "data": settings})))
    else:
        settings["generate_features"] = False
        level["WorldGenSettings"] = settings
    (save / "level.dat").write_bytes(gzip.compress(nbt_tag("", {"Data": level})))
