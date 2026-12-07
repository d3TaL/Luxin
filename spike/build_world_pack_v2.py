"""Build a full-world Luxin Pack v2 covering ALL permanent Genshin Impact regions,
dimensions (spaces), and layered underground maps.

Permanent dimensions included (no temporary summer event maps):
  - twt702: Teyvat surface (all 8 nations: MD, LY, DQ, XM, FD, NT, NDKL, ZD)
      * z11 (upp=4.0): BigMap + outer-margin Minimap fallback
      * z12 (upp=2.0): Minimap (seamless stitched mosaic across all 8 nations)
      * Optional extra HD city layer (e.g. surface_Мондштадт upp=1.0)
  - kzsd2: Temple of Space (Храм пространства, area 55) — z12 BigMap + Minimap
  - cyjy:  The Chasm: Underground Mines (Разлом: шахты, area 4) — z12 BigMap + Minimap
  - yxg:   Enkanomiya (Энканомия, area 15) — z12 BigMap + Minimap
  - jrzh:  Sea of Bygone Eras (Море древности, area 32) — z12 BigMap + Minimap
  - ygss:  Ancient Sacred Mountain (Древняя священная гора, area 48) — z12 BigMap + Minimap
  - moon2: Frostmoon / Nod-Krai dimension (Морозная луна, area 56) — z12 BigMap + Minimap
  - All permanent underground/layered map levels from Kongying overlayConfig (~343 unique levels)
    rendered over dimmed z12 base + dimmed sibling floors (upp=1.0 for tiny caves <=600u, upp=2.0 otherwise).

All network downloads are cached on disk and resumable.
"""
from __future__ import annotations

import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
import gc
import hashlib
import http.client
import json
import math
from pathlib import Path
import sys
import threading
import time
from typing import Dict, List, Optional, Sequence, Tuple
import urllib.error
import urllib.parse
import urllib.request

import cv2
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
import bigmap_vnext_common as common
import build_pack_v2 as pack_v2
import build_regions_pack as brp

TILE = 256
BACKDROP = np.array((38.0, 34.0, 30.0), dtype=np.float32)

SKIP_AREAS = {"A:APPLE:1_6", "A:APPLE:2_8", "A:VELURIYAM:3_8", "A:SIMULANKA:4_8"}

# Extra permanent non-Teyvat dimensions: (space_code, area_code, area_id, ru_name, center)
EXTRA_DIMENSIONS = [
    ("kzsd2", "A:MD:SHENDIAN", 55, "Храм пространства", (3568.0, 6286.0)),
    ("cyjy", "A:LY:CENGYAN_UG", 4, "Разлом · Шахты", (3568.0, 6286.0)),
    ("yxg", "A:DQ:YUANXIAGONG", 15, "Энканомия", (3568.0, 6286.0)),
    ("jrzh", "A:FD:ANCIENT_SEA", 32, "Море древности", (3568.0, 6286.0)),
    ("ygss", "A:NT:NATA4", 48, "Древняя священная гора", (3568.0, 6286.0)),
    ("moon2", "A:NDKL:SY", 56, "Морозная луна", (3568.0, 6286.0)),
]

TWT_NATIONS = ["MD", "LY", "DQ", "XM", "FD", "NT", "NDKL", "ZD"]


def _sanitize_text(text: str, max_len: int) -> str:
    cleaned = "".join(ch for ch in text if not (ord(ch) < 32 or 127 <= ord(ch) <= 159)).strip()
    if not cleaned:
        cleaned = "layer"
    return cleaned[:max_len]


def _encode_url(url: str) -> str:
    parts = urllib.parse.urlsplit(url)
    encoded_path = urllib.parse.quote(urllib.parse.unquote(parts.path), safe="/:@!$&'()*+,;=~.-_")
    return urllib.parse.urlunsplit((parts.scheme, parts.netloc, encoded_path, parts.query, parts.fragment))


_TLS_LOCAL = threading.local()


def _get_https_conn(host: str) -> http.client.HTTPSConnection:
    conns = getattr(_TLS_LOCAL, "conns", None)
    if conns is None:
        conns = {}
        _TLS_LOCAL.conns = conns
    conn = conns.get(host)
    if conn is None:
        conn = http.client.HTTPSConnection(host, timeout=30)
        conns[host] = conn
    return conn


def _drop_https_conn(host: str) -> None:
    conns = getattr(_TLS_LOCAL, "conns", None)
    if conns and host in conns:
        try:
            conns[host].close()
        except Exception:
            pass
        del conns[host]


def _http_get_keepalive(url: str, max_redirects: int = 4) -> Tuple[int, bytes]:
    cur = _encode_url(url)
    for _ in range(max_redirects + 1):
        parts = urllib.parse.urlsplit(cur)
        host = parts.netloc
        path = parts.path or "/"
        if parts.query:
            path += "?" + parts.query
        conn = _get_https_conn(host)
        try:
            conn.request("GET", path, headers={"User-Agent": "LuxinPackBuilder/2.0", "Connection": "keep-alive"})
            resp = conn.getresponse()
            body = resp.read()
            status = resp.status
            loc = resp.getheader("Location")
            if resp.will_close:
                _drop_https_conn(host)
        except Exception:
            _drop_https_conn(host)
            raise
        if status in (301, 302, 303, 307, 308) and loc:
            cur = urllib.parse.urljoin(cur, loc)
            continue
        return status, body
    raise RuntimeError(f"Too many redirects for {url}")


def _fetch_bytes(url: str, dest: Path, allow_404_empty: bool = False) -> Tuple[str, int]:
    if dest.exists():
        return "cached", dest.stat().st_size
    dest.parent.mkdir(parents=True, exist_ok=True)
    tmp = dest.with_suffix(dest.suffix + ".part")
    for attempt in range(5):
        try:
            status, data = _http_get_keepalive(url)
            if status == 200:
                tmp.write_bytes(data)
                tmp.replace(dest)
                return "fetched", len(data)
            if status == 404 and allow_404_empty:
                dest.write_bytes(b"")
                return "empty404", 0
            if attempt == 4:
                raise RuntimeError(f"HTTP {status} for {url}")
            time.sleep(1.5 * (attempt + 1))
        except (ConnectionError, TimeoutError, OSError, http.client.HTTPException) as e:
            if attempt == 4:
                raise RuntimeError(f"Network error for {url}: {e}") from e
            time.sleep(1.5 * (attempt + 1))
    return "failed", 0


def download_many(tasks: List[Tuple[str, Path, bool]], workers: int, label: str) -> Dict[str, int]:
    todo = [(u, p, a404) for u, p, a404 in tasks if not p.exists()]
    stats = {"total": len(tasks), "cached": len(tasks) - len(todo), "fetched": 0, "empty404": 0, "errors": 0}
    if not todo:
        print(f"[{label}] all {len(tasks)} files already cached", flush=True)
        return stats
    print(f"[{label}] downloading {len(todo)}/{len(tasks)} files with {workers} workers...", flush=True)
    t0 = time.perf_counter()
    done = 0
    with ThreadPoolExecutor(max_workers=workers) as ex:
        futs = {ex.submit(_fetch_bytes, u, p, a404): u for u, p, a404 in todo}
        for fut in as_completed(futs):
            done += 1
            try:
                status, _ = fut.result()
                stats[status] = stats.get(status, 0) + 1
            except Exception as e:
                stats["errors"] += 1
                print(f"  WARN [{label}] {futs[fut]}: {e}", file=sys.stderr, flush=True)
            if done % 100 == 0 or done == len(todo):
                dt = time.perf_counter() - t0
                print(f"  [{label}] {done}/{len(todo)} ({dt:.1f}s) fetched={stats['fetched']} 404={stats['empty404']} err={stats['errors']}", flush=True)
    return stats


def ensure_all_markers(markers_cache: Path) -> Dict[str, List[List[float]]]:
    store = json.loads(markers_cache.read_text()) if markers_cache.exists() else {}
    needed_ids: List[int] = []
    for n in TWT_NATIONS:
        for aid, _, _ in brp.NATIONS[n][1]:
            if str(aid) not in store:
                needed_ids.append(aid)
    for _, _, aid, _, _ in EXTRA_DIMENSIONS:
        if str(aid) not in store:
            needed_ids.append(aid)
    if needed_ids:
        print(f"[markers] fetching {len(needed_ids)} missing area IDs from Kongying API: {needed_ids}", flush=True)
        fetched = brp.fetch_positions(needed_ids)
        store.update(fetched)
        markers_cache.parent.mkdir(parents=True, exist_ok=True)
        markers_cache.write_text(json.dumps(store))
        print(f"[markers] updated {markers_cache} ({len(store)} areas)", flush=True)
    else:
        print(f"[markers] all {len(store)} required areas cached in {markers_cache}", flush=True)
    return store


def plan_cells_for_points(
    pts_by_label: Dict[str, np.ndarray],
    center: Tuple[float, float],
    zoom: int,
    cell_tiles: int = 7,
    min_markers: int = 5,
    pad: int = 0,
) -> Dict[Tuple[int, int], Dict[str, int]]:
    span = TILE * (2 ** (13 - zoom))
    c_arr = np.asarray(center, dtype=np.float64)
    counts: Dict[Tuple[int, int], Dict[str, int]] = {}
    for label, pts in pts_by_label.items():
        if len(pts) == 0:
            continue
        cells = np.floor((pts + c_arr) / span / cell_tiles).astype(np.int64)
        uniq, n = np.unique(cells, axis=0, return_counts=True)
        for (cx, cy), c in zip(uniq.tolist(), n.tolist()):
            counts.setdefault((cx, cy), {})[label] = c
    keep = {c for c, per in counts.items() if sum(per.values()) >= min_markers}
    for _ in range(pad):
        keep |= {(x + dx, y + dy) for x, y in keep for dx in (-1, 0, 1) for dy in (-1, 0, 1)}
    return {c: counts.get(c, {}) for c in sorted(keep)}


def tile_path(tiles_root: Path, code: str, zoom: int, tx: int, ty: int) -> Path:
    return tiles_root / code / str(zoom) / f"{tx}_{ty}.bin"


def tile_url(code: str, zoom: int, tx: int, ty: int) -> str:
    return f"https://assets.yuanshen.site/tiles_{code}/{zoom}/{tx}_{ty}.png"


def stitch_tiles_window(
    tiles_root: Path,
    code: str,
    center: Tuple[float, float],
    zoom: int,
    xmin: float,
    ymin: float,
    xmax: float,
    ymax: float,
) -> Tuple[np.ndarray, float, float, float]:
    """Stitch cached tiles covering [xmin, xmax] x [ymin, ymax] in world coords."""
    upp = float(2 ** (13 - zoom))
    span = TILE * upp
    tx0 = int(math.floor((xmin + center[0]) / span))
    tx1 = int(math.floor((xmax + center[0]) / span))
    ty0 = int(math.floor((ymin + center[1]) / span))
    ty1 = int(math.floor((ymax + center[1]) / span))
    w = (tx1 - tx0 + 1) * TILE
    h = (ty1 - ty0 + 1) * TILE
    mosaic = np.zeros((h, w, 3), dtype=np.uint8)
    for ty in range(ty0, ty1 + 1):
        for tx in range(tx0, tx1 + 1):
            p = tile_path(tiles_root, code, zoom, tx, ty)
            if not p.exists():
                continue
            data = p.read_bytes()
            if not data:
                continue
            img = cv2.imdecode(np.frombuffer(data, np.uint8), cv2.IMREAD_COLOR)
            if img is None or img.shape[:2] != (TILE, TILE):
                continue
            y0 = (ty - ty0) * TILE
            x0 = (tx - tx0) * TILE
            mosaic[y0:y0 + TILE, x0:x0 + TILE] = img
    ox = tx0 * span - center[0]
    oy = ty0 * span - center[1]
    return mosaic, ox, oy, upp


def resolve_tile_space(cfg: dict, area_code: str) -> Tuple[Optional[str], Optional[Tuple[float, float]]]:
    t = cfg["tiles"].get(area_code)
    if not t:
        return None, None
    code = t.get("code")
    center = t.get("center")
    ext = t.get("extend")
    while ext and (not code or not center):
        b = cfg["tiles"][ext]
        code = code or b.get("code")
        center = center or b.get("center")
        ext = b.get("extend")
    return code, (float(center[0]), float(center[1])) if center else None


def resolve_overlay_url(oc: dict, g: dict, item: dict, chunk: dict) -> str:
    u = chunk.get("url") or item.get("url") or g.get("url")
    if u:
        return u
    tpl = item.get("urlTemplate") or g.get("urlTemplate") or oc.get("urlTemplate") or ""
    if not tpl:
        return ""
    vals = {
        "groupLabel": str(g.get("label", "")),
        "groupValue": str(g.get("value", "")),
        "itemLabel": str(item.get("label", "")),
        "itemValue": str(item.get("value", "")),
        "chunkLabel": str(chunk.get("label", "")),
        "chunkValue": str(chunk.get("value", "")),
    }
    for k, v in vals.items():
        tpl = tpl.replace("{{" + k + "}}", v)
    return tpl


def overlay_cache_path(overlay_cache: Path, url: str) -> Path:
    h = hashlib.sha1(url.encode("utf-8")).hexdigest()[:12]
    stem = Path(urllib.parse.unquote(urllib.parse.urlsplit(url).path)).name
    safe = "".join(c if c.isalnum() or c in "._-" else "_" for c in stem)[:64]
    return overlay_cache / f"{h}_{safe}"


def collect_underground_groups(cfg: dict, ru_names: Optional[Dict[str, str]] = None) -> List[dict]:
    """Merge Kongying overlay groups by (space, group_value) and deduplicate levels across sub-areas."""
    groups_map: Dict[Tuple[str, str], dict] = {}
    level_owner: Dict[Tuple[str, str], Tuple[str, str]] = {}
    ru_map = ru_names or {}

    for area, p in sorted(cfg.get("plugins", {}).items()):
        if area in SKIP_AREAS:
            continue
        space, center = resolve_tile_space(cfg, area)
        if not space or not center:
            continue
        oc = p.get("overlayConfig") or {}
        for g in (oc.get("overlays") or []):
            if g.get("role") == "tile":
                continue
            gval = str(g.get("value") or g.get("label") or "group")
            glabel = str(g.get("label") or gval)
            gkey = (space, gval)
            grp = groups_map.setdefault(gkey, {
                "space": space,
                "center": center,
                "group_value": gval,
                "group_label": glabel,
                "levels": {},  # lid -> {"name": str, "chunks": [(url, bounds), ...]}
            })
            for item in (g.get("children") or []):
                lid = str(item.get("value") or "").strip()
                if not lid:
                    continue
                ilabel = str(item.get("label") or lid)
                chunks_raw = item.get("chunks") or [item]
                valid_chunks: List[Tuple[str, Tuple[Tuple[float, float], Tuple[float, float]]]] = []
                for ch in chunks_raw:
                    u = resolve_overlay_url(oc, g, item, ch)
                    b = ch.get("bounds") or item.get("bounds") or g.get("bounds")
                    if not u or "Placeholder" in u:
                        continue
                    if not b or b[1][0] <= b[0][0] or b[1][1] <= b[0][1]:
                        continue
                    norm_b = ((float(b[0][0]), float(b[0][1])), (float(b[1][0]), float(b[1][1])))
                    valid_chunks.append((u, norm_b))
                if not valid_chunks:
                    continue
                # If this (space, lid) already belongs to an earlier group, merge chunks into that group
                target_gkey = level_owner.get((space, lid), gkey)
                level_owner[(space, lid)] = target_gkey
                tgrp = groups_map[target_gkey]
                ru_label = ru_map.get(f"{space}:{lid}") or ru_map.get(lid)
                disp_name = ru_label if ru_label else f"{tgrp['group_label']} · {ilabel}"
                lev = tgrp["levels"].setdefault(lid, {
                    "name": _sanitize_text(disp_name, 256),
                    "chunks": [],
                    "_seen": set(),
                })
                for u, norm_b in valid_chunks:
                    ck = (u, norm_b)
                    if ck not in lev["_seen"]:
                        lev["_seen"].add(ck)
                        lev["chunks"].append((u, norm_b))

    out = [g for g in groups_map.values() if g["levels"]]
    return out


def paint_scaled(
    canvas: np.ndarray,
    origin_x: float,
    origin_y: float,
    upp: float,
    overlay_rgba: np.ndarray,
    bounds: Tuple[Tuple[float, float], Tuple[float, float]],
    brightness: float,
) -> None:
    (xmin, ymin), (xmax, ymax) = bounds
    w = max(1, int(round((xmax - xmin) / upp)))
    h = max(1, int(round((ymax - ymin) / upp)))
    x = int(round((xmin - origin_x) / upp))
    y = int(round((ymin - origin_y) / upp))
    x0, y0 = max(0, x), max(0, y)
    x1, y1 = min(canvas.shape[1], x + w), min(canvas.shape[0], y + h)
    if x0 >= x1 or y0 >= y1:
        return
    interp = cv2.INTER_AREA if (w < overlay_rgba.shape[1] or h < overlay_rgba.shape[0]) else cv2.INTER_CUBIC
    img = cv2.resize(overlay_rgba, (w, h), interpolation=interp).astype(np.float32)
    img = img[y0 - y:y1 - y, x0 - x:x1 - x]
    alpha = img[..., 3:4] / 255.0
    roi = canvas[y0:y1, x0:x1]
    roi[:] = roi * (1.0 - alpha) + img[..., :3] * brightness * alpha


def coverage_mask_scaled(
    shape: Tuple[int, int],
    origin_x: float,
    origin_y: float,
    upp: float,
    chunks: List[Tuple[np.ndarray, Tuple[Tuple[float, float], Tuple[float, float]]]],
) -> np.ndarray:
    mask = np.zeros(shape, dtype=np.uint8)
    for overlay_rgba, bounds in chunks:
        (xmin, ymin), (xmax, ymax) = bounds
        w = max(1, int(round((xmax - xmin) / upp)))
        h = max(1, int(round((ymax - ymin) / upp)))
        x = int(round((xmin - origin_x) / upp))
        y = int(round((ymin - origin_y) / upp))
        x0, y0 = max(0, x), max(0, y)
        x1, y1 = min(shape[1], x + w), min(shape[0], y + h)
        if x0 >= x1 or y0 >= y1:
            continue
        alpha = cv2.resize(overlay_rgba[..., 3], (w, h), interpolation=cv2.INTER_LINEAR)
        alpha = alpha[y0 - y:y1 - y, x0 - x:x1 - x]
        mask[y0:y1, x0:x1] = np.maximum(mask[y0:y1, x0:x1], alpha)
    return np.where(mask > 127, 255, 0).astype(np.uint8)


def render_underground_group(
    grp: dict,
    tiles_root: Path,
    overlay_cache: Path,
    pad_units: float = 250.0,
    small_upp1_threshold: float = 600.0,
    base_dim: float = 0.18,
    context_dim: float = 0.45,
) -> List[pack_v2.LayerInput]:
    floors_decoded: Dict[str, List[Tuple[np.ndarray, Tuple[Tuple[float, float], Tuple[float, float]]]]] = {}
    all_bounds: List[Tuple[Tuple[float, float], Tuple[float, float]]] = []
    for lid, lev in grp["levels"].items():
        dec_list = []
        for u, b in lev["chunks"]:
            p = overlay_cache_path(overlay_cache, u)
            if not p.exists():
                continue
            raw = p.read_bytes()
            if not raw:
                continue
            im = cv2.imdecode(np.frombuffer(raw, np.uint8), cv2.IMREAD_UNCHANGED)
            if im is None:
                continue
            if im.ndim == 2:
                im = cv2.cvtColor(im, cv2.COLOR_GRAY2BGRA)
            elif im.shape[2] == 3:
                im = cv2.cvtColor(im, cv2.COLOR_BGR2BGRA)
            dec_list.append((im, b))
            all_bounds.append(b)
        if dec_list:
            floors_decoded[lid] = dec_list

    if not floors_decoded or not all_bounds:
        return []

    xmin = min(b[0][0] for b in all_bounds)
    ymin = min(b[0][1] for b in all_bounds)
    xmax = max(b[1][0] for b in all_bounds)
    ymax = max(b[1][1] for b in all_bounds)
    span_w = xmax - xmin
    span_h = ymax - ymin

    upp = 1.0 if max(span_w, span_h) <= small_upp1_threshold else 2.0
    ox = xmin - pad_units
    oy = ymin - pad_units
    ex = xmax + pad_units
    ey = ymax + pad_units
    w_px = max(32, int(round((ex - ox) / upp)))
    h_px = max(32, int(round((ey - oy) / upp)))
    if max(w_px, h_px) > 4096:
        scale_up = math.ceil(max(w_px, h_px) / 4096.0)
        upp *= scale_up
        w_px = max(32, int(round((ex - ox) / upp)))
        h_px = max(32, int(round((ey - oy) / upp)))

    # Stitch dimmed z12 base map
    base_mosaic, bm_ox, bm_oy, bm_upp = stitch_tiles_window(
        tiles_root, grp["space"], grp["center"], 12, ox, oy, ex, ey
    )
    s = upp / bm_upp
    M = np.float32([[s, 0.0, (ox - bm_ox) / bm_upp], [0.0, s, (oy - bm_oy) / bm_upp]])
    warped = cv2.warpAffine(base_mosaic, M, (w_px, h_px), flags=cv2.INTER_LINEAR | cv2.WARP_INVERSE_MAP)
    base_canvas = warped.astype(np.float32) * base_dim + BACKDROP * (1.0 - base_dim)

    all_chunks = [c for chs in floors_decoded.values() for c in chs]
    context_mask = coverage_mask_scaled((h_px, w_px), ox, oy, upp, all_chunks)
    if int((context_mask > 0).sum()) < 64:
        return []

    out_layers: List[pack_v2.LayerInput] = []
    for lid, active_chunks in floors_decoded.items():
        active_mask = coverage_mask_scaled((h_px, w_px), ox, oy, upp, active_chunks)
        if int((active_mask > 0).sum()) < 32:
            continue
        canvas = base_canvas.copy()
        for other_lid, other_chunks in floors_decoded.items():
            if other_lid != lid:
                for ov, b in other_chunks:
                    paint_scaled(canvas, ox, oy, upp, ov, b, context_dim)
        for ov, b in active_chunks:
            paint_scaled(canvas, ox, oy, upp, ov, b, 1.0)
        bgr = np.clip(canvas, 0, 255).astype(np.uint8)
        gray = cv2.cvtColor(bgr, cv2.COLOR_BGR2GRAY)
        layer = common.ReferenceLayerData(
            index=0,
            id=_sanitize_text(lid, 128),
            name=grp["levels"][lid]["name"],
            space=grp["space"],
            gray=gray,
            active_mask=active_mask,
            context_mask=context_mask,
            units_per_px=float(upp),
            origin_x=float(ox),
            origin_y=float(oy),
        )
        out_layers.append(pack_v2.LayerInput(layer=layer, flags=pack_v2.LAYER_FLAG_BIGMAP | pack_v2.LAYER_FLAG_MINIMAP))
    return out_layers


def main(argv: Optional[Sequence[str]] = None) -> int:
    ap = argparse.ArgumentParser(description="Build full-world Genshin Pack v2 (7 dimensions + all permanent underground maps)")
    ap.add_argument("--out", default="spike/out/luxin-world-full-v2.zip")
    ap.add_argument("--system-json", default="research/samples/config/system.json")
    ap.add_argument("--markers-cache", default="spike/out/markers.json")
    ap.add_argument("--tiles-cache", default="spike/out/tiles")
    ap.add_argument("--overlay-cache", default="spike/out/world_cache/overlays")
    ap.add_argument("--extra-hd-zip", default="", help="Optional extra v1 ZIP (e.g. all-locations-v1.zip) to copy surface_* HD layers from")
    ap.add_argument("--ru-names", default=str(Path(__file__).resolve().parent / "underground_names_ru.json"),
                    help="JSON map of 'space:id' -> localized Russian underground layer name")
    ap.add_argument("--workers", type=int, default=6)
    ap.add_argument("--nlist", type=int, default=512)
    ap.add_argument("--thumb-max", type=int, default=128)
    ap.add_argument("--prune-coarse-inset", type=float, default=300.0)
    ap.add_argument("--no-mm-ivf", action="store_true", help="Disable optional minimap global IVF index")
    ap.add_argument("--download-only", action="store_true")
    args = ap.parse_args(argv)

    cv2.setNumThreads(1)
    t_start = time.perf_counter()
    cfg = json.loads(Path(args.system_json).read_text())
    markers_store = ensure_all_markers(Path(args.markers_cache))
    tiles_root = Path(args.tiles_cache)
    overlay_cache = Path(args.overlay_cache)

    # 1. Plan Teyvat (twt702) z11 (BigMap + fallback Minimap) and z12 (Minimap) across all 8 nations
    twt_pos: Dict[str, np.ndarray] = {}
    for n in TWT_NATIONS:
        arrs = [np.asarray(markers_store[str(aid)], dtype=np.float64).reshape(-1, 2) for aid, _, _ in brp.NATIONS[n][1]]
        twt_pos[n] = np.concatenate(arrs) if arrs else np.zeros((0, 2))
    twt_z11_cells = plan_cells_for_points(twt_pos, brp.CENTER, zoom=11, cell_tiles=7, min_markers=5)
    twt_z12_cells = plan_cells_for_points(twt_pos, brp.CENTER, zoom=12, cell_tiles=7, min_markers=5)
    print(f"[plan] twt702: z11={len(twt_z11_cells)} cells, z12={len(twt_z12_cells)} cells", flush=True)

    # 2. Plan 6 permanent non-Teyvat dimensions at z12 (BigMap + Minimap)
    dim_plans = []
    for code, area_code, aid, ru_name, center in EXTRA_DIMENSIONS:
        pts = np.asarray(markers_store[str(aid)], dtype=np.float64).reshape(-1, 2)
        cells = plan_cells_for_points({code: pts}, center, zoom=12, cell_tiles=7, min_markers=5)
        dim_plans.append((code, ru_name, center, cells))
        print(f"[plan] {code:6s} ({ru_name}): z12={len(cells)} cells ({len(pts)} markers)", flush=True)

    # 3. Collect all permanent underground groups (~343 unique levels across all 7 dimensions)
    ru_names: Dict[str, str] = {}
    if args.ru_names and Path(args.ru_names).exists():
        ru_names = json.loads(Path(args.ru_names).read_text(encoding="utf-8"))
        print(f"[l10n] loaded {len(ru_names)} Russian underground level names from {args.ru_names}", flush=True)
    ug_groups = collect_underground_groups(cfg, ru_names=ru_names)
    total_ug_levels = sum(len(g["levels"]) for g in ug_groups)
    print(f"[plan] underground: {len(ug_groups)} merged groups, {total_ug_levels} unique levels", flush=True)

    # 4. Build download queue: surface tiles + base z12 tiles needed by underground groups + overlay PNGs
    tile_tasks_map: Dict[Path, Tuple[str, Path, bool]] = {}

    def queue_cell_tiles(code: str, zoom: int, cells: Dict[Tuple[int, int], dict], k: int = 7) -> None:
        for cx, cy in cells:
            for j in range(k):
                for i in range(k):
                    tx, ty = cx * k + i, cy * k + j
                    p = tile_path(tiles_root, code, zoom, tx, ty)
                    if p not in tile_tasks_map:
                        tile_tasks_map[p] = (tile_url(code, zoom, tx, ty), p, True)

    queue_cell_tiles("twt702", 11, twt_z11_cells, 7)
    queue_cell_tiles("twt702", 12, twt_z12_cells, 7)
    for code, _, _, cells in dim_plans:
        queue_cell_tiles(code, 12, cells, 7)

    # Also ensure z12 base tiles under every underground group (in case a cave extends slightly outside planned cells)
    for grp in ug_groups:
        bs = [b for lev in grp["levels"].values() for _, b in lev["chunks"]]
        if not bs:
            continue
        ox = min(b[0][0] for b in bs) - 250.0
        oy = min(b[0][1] for b in bs) - 250.0
        ex = max(b[1][0] for b in bs) + 250.0
        ey = max(b[1][1] for b in bs) + 250.0
        span = TILE * 2.0  # z12
        tx0 = int(math.floor((ox + grp["center"][0]) / span))
        tx1 = int(math.floor((ex + grp["center"][0]) / span))
        ty0 = int(math.floor((oy + grp["center"][1]) / span))
        ty1 = int(math.floor((ey + grp["center"][1]) / span))
        for ty in range(ty0, ty1 + 1):
            for tx in range(tx0, tx1 + 1):
                p = tile_path(tiles_root, grp["space"], 12, tx, ty)
                if p not in tile_tasks_map:
                    tile_tasks_map[p] = (tile_url(grp["space"], 12, tx, ty), p, True)

    overlay_tasks_map: Dict[Path, Tuple[str, Path, bool]] = {}
    for grp in ug_groups:
        for lev in grp["levels"].values():
            for u, _ in lev["chunks"]:
                p = overlay_cache_path(overlay_cache, u)
                if p not in overlay_tasks_map:
                    overlay_tasks_map[p] = (u, p, False)

    download_many(list(tile_tasks_map.values()), args.workers, "tiles")
    download_many(list(overlay_tasks_map.values()), args.workers, "overlays")
    if args.download_only:
        print(f"Download finished in {time.perf_counter() - t_start:.1f}s")
        return 0

    # 5. Assemble LayerInputs
    items: List[pack_v2.LayerInput] = []
    seen_keys = set()
    full_mask_1792 = np.full((7 * TILE, 7 * TILE), 255, dtype=np.uint8)

    def add_surface_cells(
        code: str,
        zoom: int,
        center: Tuple[float, float],
        cells: Dict[Tuple[int, int], Dict[str, int]],
        flags: int,
        default_label: str,
        nation_names: Optional[Dict[str, str]] = None,
    ) -> int:
        k = 7
        upp = float(2 ** (13 - zoom))
        span = TILE * upp
        added = 0
        for cell, per in cells.items():
            mosaic = np.zeros((k * TILE, k * TILE, 3), dtype=np.uint8)
            for j in range(k):
                for i in range(k):
                    p = tile_path(tiles_root, code, zoom, cell[0] * k + i, cell[1] * k + j)
                    if not p.exists():
                        continue
                    data = p.read_bytes()
                    if not data:
                        continue
                    im = cv2.imdecode(np.frombuffer(data, np.uint8), cv2.IMREAD_COLOR)
                    if im is not None and im.shape[:2] == (TILE, TILE):
                        mosaic[j * TILE:(j + 1) * TILE, i * TILE:(i + 1) * TILE] = im
            if (mosaic.max(axis=2) > 0).mean() < 0.05:
                continue
            gray = cv2.cvtColor(mosaic, cv2.COLOR_BGR2GRAY)
            lid = f"surface_z{zoom}_{cell[0]}_{cell[1]}"
            if (code, lid) in seen_keys:
                continue
            seen_keys.add((code, lid))
            if nation_names and per:
                main_k = max(per, key=per.get)
                label = nation_names.get(main_k, default_label)
            else:
                label = default_label
            layer = common.ReferenceLayerData(
                index=len(items),
                id=lid,
                name=_sanitize_text(f"Поверхность · {label} · z{zoom} {cell[0]}_{cell[1]}", 256),
                space=code,
                gray=gray,
                active_mask=full_mask_1792,
                context_mask=full_mask_1792,
                units_per_px=upp,
                origin_x=float(cell[0] * k * span - center[0]),
                origin_y=float(cell[1] * k * span - center[1]),
            )
            items.append(pack_v2.LayerInput(layer=layer, flags=flags))
            added += 1
        return added

    nation_ru = {k: v[0] for k, v in brp.NATIONS.items()}
    n_twt11 = add_surface_cells("twt702", 11, brp.CENTER, twt_z11_cells,
                                pack_v2.LAYER_FLAG_BIGMAP | pack_v2.LAYER_FLAG_MINIMAP,
                                "Тейват", nation_ru)
    n_twt12 = add_surface_cells("twt702", 12, brp.CENTER, twt_z12_cells,
                                pack_v2.LAYER_FLAG_MINIMAP,
                                "Тейват", nation_ru)
    print(f"[layers] twt702 surface: z11={n_twt11}, z12={n_twt12}", flush=True)

    for code, ru_name, center, cells in dim_plans:
        n_dim = add_surface_cells(code, 12, center, cells,
                                  pack_v2.LAYER_FLAG_BIGMAP | pack_v2.LAYER_FLAG_MINIMAP,
                                  ru_name)
        print(f"[layers] {code:6s} surface z12={n_dim}", flush=True)

    # Optional extra HD surface layer (e.g. surface_Мондштадт upp=1.0 from all-locations-v1.zip)
    if args.extra_hd_zip and Path(args.extra_hd_zip).exists():
        _, extra_layers = common.load_reference_pack(Path(args.extra_hd_zip))
        n_hd = 0
        for l in extra_layers:
            if not l.id.startswith("surface_"):
                continue
            if (l.space, l.id) in seen_keys:
                continue
            seen_keys.add((l.space, l.id))
            items.append(pack_v2.LayerInput(layer=l, flags=pack_v2.LAYER_FLAG_MINIMAP))
            n_hd += 1
        print(f"[layers] extra HD surface from {args.extra_hd_zip}: {n_hd}", flush=True)

    # Render all permanent underground groups
    n_ug_added = 0
    for gi, grp in enumerate(ug_groups, 1):
        ug_layers = render_underground_group(grp, tiles_root, overlay_cache)
        for li in ug_layers:
            key = (li.layer.space, li.layer.id)
            if key in seen_keys:
                continue
            seen_keys.add(key)
            items.append(li)
            n_ug_added += 1
        if gi % 25 == 0 or gi == len(ug_groups):
            print(f"[layers] rendered underground groups {gi}/{len(ug_groups)} -> {n_ug_added} levels", flush=True)
            gc.collect()

    print(f"[build] total layers={len(items)}; running build_pack_v2 (nlist={args.nlist}, thumb={args.thumb_max})...", flush=True)
    summary = pack_v2.build_pack_v2(
        items,
        Path(args.out),
        pack_id="luxin-world-full-v2",
        pack_title="Весь Genshin · 7 измерений + подземелья (z12 v2)",
        pack_mode="layered",
        nlist=args.nlist,
        chunk_size_units=4096,
        thumb_max_side=args.thumb_max,
        prune_coarse_inset_units=args.prune_coarse_inset,
        build_mm_ivf=not args.no_mm_ivf,
    )
    print(json.dumps(summary, ensure_ascii=False, indent=2), flush=True)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
