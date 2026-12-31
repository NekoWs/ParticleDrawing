"""Instance buffer traffic shared by the two client benchmarks."""

from statistics import mean


def add_upload_options(parser):
    parser.add_argument("--check-uploads", action="store_true",
                        help="also check texel traffic and reuse (requires both texel counters)")
    parser.add_argument("--backend", choices=("texel", "ubo"),
                        help="require this instance path for direct pages; implies --check-uploads")


def uploads(frames, label, check, backend, *, moving=False, static=False):
    has_draws = hasattr(frames[0], "instance_texel_draws")
    has_bytes = hasattr(frames[0], "instance_texel_bytes")
    if check or backend:
        if not (has_draws and has_bytes):
            raise ValueError("Upload checks require instance_texel_draws and instance_texel_bytes")
        previous = {}
        moving_trials = set()
        uploaded = set()
        for r in frames:
            where = f"{label}, frame {r.frame}"
            draws, texels, size = r.instance_draws, r.instance_texel_draws, r.instance_texel_bytes
            if not 0 <= texels <= draws <= r.instance_count or bool(draws) != bool(r.instance_count):
                raise ValueError(f"{where}: inconsistent instance draws {texels}/{draws}")
            # Direct pages use four RGBA32F texels, general pages eight. Invisible pages submit nothing.
            direct = min(r.direct, r.instance_count)
            limit = direct * 64 + (r.instance_count - direct) * 128
            if not 0 <= size <= limit or size % 64 or (size and not texels):
                raise ValueError(f"{where}: invalid instance_texel_bytes={size}, limit={limit}")
            if (backend == "ubo" and texels) or (backend == "texel" and direct and not texels):
                raise ValueError(f"{where}: expected {backend} backend")
            if not direct or direct != r.instance_count or not texels:
                continue
            if texels != draws or size not in (0, limit):
                raise ValueError(f"{where}: expected all direct pages, upload 0 or {limit}, got {size}")
            trial = getattr(r, "trial", 0)
            tick = r.age if hasattr(r, "age") else r.tick
            if size and trial in previous and (static or previous[trial] == tick):
                raise ValueError(f"{where}: re-uploaded unchanged pages")
            previous[trial] = tick
            if moving:
                moving_trials.add(trial)
            if size:
                uploaded.add(trial)
        if moving_trials - uploaded:
            raise ValueError(f"{label}: no moving texel uploads in trials {sorted(moving_trials - uploaded)}")

    path = "unknown"
    total_texels = None
    if has_draws:
        draws = sum(r.instance_draws for r in frames)
        total_texels = sum(r.instance_texel_draws for r in frames)
        if not draws:
            path = "none"
        elif not total_texels:
            path = "ubo"
        else:
            path = "texel" if draws == total_texels else "mixed"
    sizes = [r.instance_texel_bytes for r in frames] if has_bytes else []
    return {
        "instance_backend": path,
        "texel_draws_total": total_texels,
        "texel_bytes_total": sum(sizes) if sizes else None,
        "texel_bytes_frame": round(mean(sizes), 2) if sizes else None,
        "texel_bytes_peak": max(sizes) if sizes else None,
        "texel_upload_frames": sum(n > 0 for n in sizes) if sizes else None,
        "texel_reuse_frames": sum(r.instance_texel_draws > 0 and r.instance_texel_bytes == 0
                                  for r in frames) if has_draws and has_bytes else None,
    }
