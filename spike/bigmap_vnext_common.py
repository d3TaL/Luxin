"""Shared pack/frame loaders, SIFT feature variants, and C++-aligned registration gates for vNext offline experiments.

Reuses geometry/mask definitions compatible with:
- tracker/src/bigmap_geometry.cpp
- tracker/src/split_tracker.cpp
- tracker/src/bigmap_detector.cpp
- app/.../diagnostics/BigMapFrameDumpCore.kt
- app/.../tracker/ReferencePackManifest.kt
"""
from __future__ import annotations

import csv
from dataclasses import dataclass, field
import fnmatch
import json
import math
from pathlib import Path
import re
import time
from typing import Any, Dict, Iterable, List, Optional, Sequence, Tuple
import zipfile

try:
    import numpy as np
except ImportError:  # pragma: no cover - optional in sandbox
    np = None  # type: ignore

try:
    import cv2
except ImportError:  # pragma: no cover - optional in sandbox
    cv2 = None  # type: ignore


IMAGE_EXTENSIONS = {".png", ".jpg", ".jpeg", ".webp", ".bmp"}

# Verbatim from tracker/src/bigmap_geometry.cpp (3120x1440 reference space).
UI_MASK_BOXES_3120: Tuple[Tuple[int, int, int, int], ...] = (
    (0, 0, 760, 520),
    (140, 510, 120, 420),
    (1460, 0, 1660, 140),
    (1190, 1270, 1930, 170),
    (140, 1270, 140, 140),
    (2020, 0, 1100, 1440),
)

FRAME_DUMP_CSV_HEADER = [
    "index", "timestampNs", "width", "height", "generation",
    "screenMode", "dropped_before", "has_color", "source_width", "source_height", "scale",
]


def require_cv_numpy() -> None:
    missing = [name for name, mod in (("numpy", np), ("cv2", cv2)) if mod is None]
    if missing:
        raise RuntimeError(f"Missing required Python packages: {', '.join(missing)}")


@dataclass
class ReferenceLayerData:
    index: int
    id: str
    name: str
    space: str
    gray: Any
    active_mask: Any
    context_mask: Any
    units_per_px: float
    origin_x: float
    origin_y: float


@dataclass
class FrameEntry:
    name: str
    path: Path
    image: Any
    gray: Any
    width: int
    height: int
    timestamp_ns: Optional[int] = None
    screen_mode: Optional[str] = None
    source_width: Optional[int] = None
    source_height: Optional[int] = None


@dataclass
class FeatureSet:
    points: Any          # (N, 2) float32 in ORIGINAL frame pixels
    sizes: Any           # (N,) float32 keypoint diameter in ORIGINAL frame pixels
    responses: Any       # (N,) float32
    descriptors: Any     # (N, 128) float32
    raw_count: int
    deduped_count: int
    final_count: int
    timings_ms: Dict[str, float] = field(default_factory=dict)


@dataclass
class RegistrationOutcome:
    mode: str                    # "found" | "ambiguous" | "rejected"
    space: str = ""
    layer_id: str = ""
    layer_name: str = ""
    layer_index: int = -1
    matrix: Any = None           # 2x3 float64: Kongying world units -> original frame pixels
    ref_to_frame: Any = None     # 2x3 float64: reference px -> original frame pixels
    frame_to_ref: Any = None     # 2x3 float64: original frame pixels -> reference px
    inliers: int = 0
    matches: int = 0
    error_px: float = 0.0
    support: float = 0.0
    score: float = 0.0
    scale_1440: float = 0.0      # frame px per Kongying unit, normalized to 1440p height
    timings_ms: Dict[str, float] = field(default_factory=dict)
    query_features: int = 0
    raw_features: int = 0
    candidates_count: int = 0
    reason: str = ""


def parse_bigmap_templates_raw(hpp_path: Optional[Path] = None) -> Tuple[List[int], List[int]]:
    """Parse raw 24x24 (576-byte) plus/minus templates from tracker/src/bigmap_templates.hpp (pure Python)."""
    if hpp_path is None:
        hpp_path = Path(__file__).resolve().parent.parent / "tracker" / "src" / "bigmap_templates.hpp"
    text = hpp_path.read_text(encoding="utf-8")

    def extract_array(name: str) -> List[int]:
        m = re.search(rf"{name}\[24\s*\*\s*24\]\s*=\s*\{{(.*?)\}};", text, re.DOTALL)
        if not m:
            raise ValueError(f"Cannot find {name}[24 * 24] in {hpp_path}")
        vals = [int(x) for x in re.findall(r"\b\d+\b", m.group(1))]
        if len(vals) != 24 * 24:
            raise ValueError(f"Expected 576 values for {name}, got {len(vals)}")
        return vals

    return extract_array("plus"), extract_array("minus")


def parse_bigmap_templates_hpp(hpp_path: Optional[Path] = None) -> Tuple[Any, Any]:
    """Read the 24x24 plus/minus templates directly from tracker/src/bigmap_templates.hpp."""
    require_cv_numpy()
    plus_raw, minus_raw = parse_bigmap_templates_raw(hpp_path)
    return (
        np.array(plus_raw, dtype=np.uint8).reshape(24, 24),
        np.array(minus_raw, dtype=np.uint8).reshape(24, 24),
    )


def bigmap_geometry_mask(width: int, height: int) -> Any:
    """Port of luxin::bigMapGeometryMask(cv::Size) from tracker/src/bigmap_geometry.cpp."""
    require_cv_numpy()
    if width <= 0 or height <= 0:
        raise ValueError(f"Invalid mask dimensions: {width}x{height}")
    mask = np.full((height, width), 255, dtype=np.uint8)
    sx = width / 3120.0
    sy = height / 1440.0
    for bx, by, bw, bh in UI_MASK_BOXES_3120:
        x0 = max(0, min(width, int(math.floor(bx * sx))))
        y0 = max(0, min(height, int(math.floor(by * sy))))
        x1 = max(0, min(width, int(math.ceil((bx + bw) * sx))))
        y1 = max(0, min(height, int(math.ceil((by + bh) * sy))))
        if x1 > x0 and y1 > y0:
            mask[y0:y1, x0:x1] = 0
    return mask


def to_grayscale(image: Any) -> Any:
    require_cv_numpy()
    if image.ndim == 2:
        return image
    if image.shape[2] == 4:
        return cv2.cvtColor(image, cv2.COLOR_BGRA2GRAY)
    if image.shape[2] == 3:
        return cv2.cvtColor(image, cv2.COLOR_BGR2GRAY)
    return image[:, :, 0]


def load_reference_pack(
    pack_path: Path,
    spaces: Optional[Sequence[str]] = None,
    layers: Optional[Sequence[str]] = None,
) -> Tuple[dict, List[ReferenceLayerData]]:
    """Load a Luxin reference pack from a .zip file or an extracted directory."""
    require_cv_numpy()
    space_filter = set(spaces) if spaces else None
    layer_filter = set(layers) if layers else None

    def decode_png_bytes(data: bytes, label: str) -> Any:
        arr = np.frombuffer(data, dtype=np.uint8)
        img = cv2.imdecode(arr, cv2.IMREAD_GRAYSCALE)
        if img is None:
            raise ValueError(f"Failed to decode PNG: {label}")
        return img

    loaded: List[ReferenceLayerData] = []
    if pack_path.is_file():
        with zipfile.ZipFile(pack_path, "r") as zf:
            manifest = json.loads(zf.read("manifest.json").decode("utf-8"))
            if manifest.get("schemaVersion") != 1:
                raise ValueError(f"Unsupported schemaVersion: {manifest.get('schemaVersion')}")
            for idx, item in enumerate(manifest["layers"]):
                if space_filter and item["space"] not in space_filter:
                    continue
                if layer_filter and item["id"] not in layer_filter and item["name"] not in layer_filter:
                    continue
                gray = decode_png_bytes(zf.read(item["image"]), item["image"])
                active = decode_png_bytes(zf.read(item["activeMask"]), item["activeMask"])
                context = decode_png_bytes(zf.read(item["contextMask"]), item["contextMask"])
                loaded.append(
                    ReferenceLayerData(
                        index=idx,
                        id=item["id"],
                        name=item["name"],
                        space=item["space"],
                        gray=gray,
                        active_mask=active,
                        context_mask=context,
                        units_per_px=float(item["unitsPerPx"]),
                        origin_x=float(item["originX"]),
                        origin_y=float(item["originY"]),
                    )
                )
    elif pack_path.is_dir():
        manifest_file = pack_path / "manifest.json"
        if not manifest_file.is_file():
            raise FileNotFoundError(f"No manifest.json in pack directory: {pack_path}")
        manifest = json.loads(manifest_file.read_text(encoding="utf-8"))
        if manifest.get("schemaVersion") != 1:
            raise ValueError(f"Unsupported schemaVersion: {manifest.get('schemaVersion')}")
        for idx, item in enumerate(manifest["layers"]):
            if space_filter and item["space"] not in space_filter:
                continue
            if layer_filter and item["id"] not in layer_filter and item["name"] not in layer_filter:
                continue
            gray = cv2.imread(str(pack_path / item["image"]), cv2.IMREAD_GRAYSCALE)
            active = cv2.imread(str(pack_path / item["activeMask"]), cv2.IMREAD_GRAYSCALE)
            context = cv2.imread(str(pack_path / item["contextMask"]), cv2.IMREAD_GRAYSCALE)
            if gray is None or active is None or context is None:
                raise ValueError(f"Failed to read reference PNGs for layer {item['name']}")
            loaded.append(
                ReferenceLayerData(
                    index=idx,
                    id=item["id"],
                    name=item["name"],
                    space=item["space"],
                    gray=gray,
                    active_mask=active,
                    context_mask=context,
                    units_per_px=float(item["unitsPerPx"]),
                    origin_x=float(item["originX"]),
                    origin_y=float(item["originY"]),
                )
            )
    else:
        raise FileNotFoundError(f"Pack path does not exist: {pack_path}")

    if not loaded:
        raise ValueError(f"No layers matched in pack {pack_path}")
    return manifest, loaded


def matches_frame_filter(name: str, select_patterns: Optional[Sequence[str]]) -> bool:
    if not select_patterns:
        return True
    stem = Path(name).stem
    for raw in select_patterns:
        pat = raw.strip()
        if not pat:
            continue
        if "*" in pat or "?" in pat or "[" in pat:
            if fnmatch.fnmatch(name, pat) or fnmatch.fnmatch(stem, pat):
                return True
        elif pat in name or pat in stem:
            return True
    return False


def parse_select_patterns(select: Optional[Sequence[str]]) -> List[str]:
    out: List[str] = []
    if not select:
        return out
    for item in select:
        for part in str(item).split(","):
            s = part.strip()
            if s:
                out.append(s)
    return out


def parse_dump_manifest(csv_path: Path) -> List[dict]:
    with csv_path.open(newline="", encoding="utf-8") as fh:
        reader = csv.DictReader(fh)
        if reader.fieldnames != FRAME_DUMP_CSV_HEADER:
            raise ValueError(f"Unexpected frames.csv header in {csv_path}: {reader.fieldnames}")
        return list(reader)


def _resolve_dump_frame_file(dump_dir: Path, row: dict, prefer_color: bool) -> Path:
    idx = int(row["index"])
    ns = int(row["timestampNs"])
    has_color = int(row.get("has_color", "0")) == 1
    candidates: List[Path] = []
    if prefer_color and has_color:
        candidates.extend([dump_dir / f"c_{idx:06d}_{ns}.png", dump_dir / f"c_{idx}_{ns}.png"])
    candidates.extend([dump_dir / f"f_{idx:06d}_{ns}.png", dump_dir / f"f_{idx}_{ns}.png"])
    for cand in candidates:
        if cand.is_file():
            return cand
    raise FileNotFoundError(f"Missing frame PNG for dump row index={idx}, timestampNs={ns} in {dump_dir}")


def discover_frame_paths(
    inputs: Sequence[Path],
    select: Optional[Sequence[str]] = None,
    dump_stride: int = 1,
    max_frames: int = 0,
    prefer_color: bool = True,
) -> List[Tuple[Path, dict]]:
    """Discover frame files from PNG paths, screenshot dirs, or BigMapFrameDumpCore dump dirs."""
    if dump_stride < 1:
        raise ValueError("dump_stride must be >= 1")
    patterns = parse_select_patterns(select)
    discovered: List[Tuple[Path, dict]] = []

    for inp in inputs:
        if inp.is_file():
            if matches_frame_filter(inp.name, patterns):
                discovered.append((inp, {}))
        elif inp.is_dir():
            csv_path = inp / "frames.csv"
            if csv_path.is_file():
                rows = parse_dump_manifest(csv_path)[::dump_stride]
                for row in rows:
                    fpath = _resolve_dump_frame_file(inp, row, prefer_color=prefer_color)
                    if matches_frame_filter(fpath.name, patterns):
                        meta = {
                            "timestamp_ns": int(row["timestampNs"]),
                            "screen_mode": row.get("screenMode") or None,
                            "source_width": int(row["source_width"]),
                            "source_height": int(row["source_height"]),
                        }
                        discovered.append((fpath, meta))
            else:
                files = sorted(
                    p for p in inp.iterdir()
                    if p.is_file() and p.suffix.lower() in IMAGE_EXTENSIONS
                )
                if not files:
                    # Also support a parent directory containing sub-dirs of frames/dumps
                    for sub in sorted(d for d in inp.iterdir() if d.is_dir()):
                        sub_csv = sub / "frames.csv"
                        if sub_csv.is_file():
                            for row in parse_dump_manifest(sub_csv)[::dump_stride]:
                                fpath = _resolve_dump_frame_file(sub, row, prefer_color=prefer_color)
                                if matches_frame_filter(fpath.name, patterns):
                                    discovered.append((fpath, {
                                        "timestamp_ns": int(row["timestampNs"]),
                                        "screen_mode": row.get("screenMode") or None,
                                        "source_width": int(row["source_width"]),
                                        "source_height": int(row["source_height"]),
                                    }))
                        else:
                            for p in sorted(sub.iterdir()):
                                if p.is_file() and p.suffix.lower() in IMAGE_EXTENSIONS and matches_frame_filter(p.name, patterns):
                                    discovered.append((p, {}))
                else:
                    for p in files:
                        if matches_frame_filter(p.name, patterns):
                            discovered.append((p, {}))
        else:
            raise FileNotFoundError(f"Frame path does not exist: {inp}")

    if max_frames > 0:
        discovered = discovered[:max_frames]
    return discovered


def load_frames(
    inputs: Sequence[Path],
    select: Optional[Sequence[str]] = None,
    dump_stride: int = 1,
    max_frames: int = 0,
    prefer_color: bool = True,
) -> List[FrameEntry]:
    require_cv_numpy()
    items = discover_frame_paths(
        inputs, select=select, dump_stride=dump_stride, max_frames=max_frames, prefer_color=prefer_color
    )
    frames: List[FrameEntry] = []
    for path, meta in items:
        img = cv2.imread(str(path), cv2.IMREAD_UNCHANGED)
        if img is None:
            raise ValueError(f"Failed to read image: {path}")
        if img.ndim == 3 and img.shape[2] == 4:
            img = cv2.cvtColor(img, cv2.COLOR_BGRA2BGR)
        gray = to_grayscale(img)
        h, w = gray.shape[:2]
        frames.append(
            FrameEntry(
                name=path.name,
                path=path,
                image=img,
                gray=gray,
                width=w,
                height=h,
                timestamp_ns=meta.get("timestamp_ns"),
                screen_mode=meta.get("screen_mode"),
                source_width=meta.get("source_width"),
                source_height=meta.get("source_height"),
            )
        )
    return frames


def to_rootsift(desc: Any) -> Any:
    """Convert SIFT descriptors (N, D) to unit-L2 RootSIFT (Arandjelovic & Zisserman 2012)."""
    require_cv_numpy()
    if desc is None or len(desc) == 0:
        return np.empty((0, 128), dtype=np.float32)
    out = np.asarray(desc, dtype=np.float32).copy()
    np.maximum(out, 0.0, out=out)
    l1 = out.sum(axis=1, keepdims=True)
    out /= np.maximum(l1, 1e-12)
    np.sqrt(out, out=out)
    l2 = np.linalg.norm(out, axis=1, keepdims=True)
    out /= np.maximum(l2, 1e-12)
    return out


def dedupe_upright_keypoints(keypoints: Sequence[Any]) -> List[Any]:
    """Force angle=0 and drop multi-orientation duplicates at identical (x, y, octave, size)."""
    best: Dict[Tuple[int, int, int, int], Any] = {}
    for kp in keypoints:
        key = (
            int(round(kp.pt[0] * 16.0)),
            int(round(kp.pt[1] * 16.0)),
            int(kp.octave),
            int(round(kp.size * 16.0)),
        )
        prev = best.get(key)
        if prev is None or kp.response > prev.response:
            best[key] = kp
    if cv2 is None:
        return list(best.values())
    return [
        cv2.KeyPoint(
            float(kp.pt[0]),
            float(kp.pt[1]),
            float(kp.size),
            0.0,
            float(kp.response),
            int(kp.octave),
            int(kp.class_id),
        )
        for kp in best.values()
    ]


def bucket_keypoints(
    keypoints: Sequence[Any],
    width: int,
    height: int,
    grid_cols: int = 16,
    grid_rows: int = 8,
    max_per_cell: int = 12,
) -> List[Any]:
    """Keep up to max_per_cell strongest keypoints per grid cell."""
    if max_per_cell <= 0 or grid_cols <= 0 or grid_rows <= 0:
        return list(keypoints)
    cells: Dict[Tuple[int, int], List[Any]] = {}
    for kp in keypoints:
        cx = min(grid_cols - 1, max(0, int(kp.pt[0] * grid_cols / width)))
        cy = min(grid_rows - 1, max(0, int(kp.pt[1] * grid_rows / height)))
        cells.setdefault((cy, cx), []).append(kp)
    selected: List[Any] = []
    for cell_key in sorted(cells):
        bucket = cells[cell_key]
        bucket.sort(key=lambda k: (-float(k.response), float(k.pt[0]), float(k.pt[1])))
        selected.extend(bucket[:max_per_cell])
    return selected


def extract_sift_features(
    gray: Any,
    *,
    use_ui_mask: bool = True,
    max_rows: Optional[int] = 1440,
    target_height: Optional[int] = None,
    nfeatures: int = 12000,
    n_octave_layers: int = 3,
    contrast_threshold: float = 0.02,
    upright: bool = False,
    rootsift: bool = False,
    bucket_grid: Optional[Tuple[int, int]] = None,
    max_per_cell: int = 12,
) -> FeatureSet:
    """Extract SIFT features using baseline or candidate configurations, returning coords in input pixels."""
    require_cv_numpy()
    t0 = time.perf_counter()
    orig_h, orig_w = gray.shape[:2]
    if target_height is not None and target_height > 0:
        scale = min(1.0, float(target_height) / float(orig_h))
    elif max_rows is not None and max_rows > 0:
        scale = min(1.0, float(max_rows) / float(orig_h))
    else:
        scale = 1.0

    if scale < 1.0 - 1e-9:
        qw = max(1, int(round(orig_w * scale)))
        qh = max(1, int(round(orig_h * scale)))
        query = cv2.resize(gray, (qw, qh), interpolation=cv2.INTER_AREA)
    else:
        qw, qh = orig_w, orig_h
        query = gray
    mask = bigmap_geometry_mask(qw, qh) if use_ui_mask else None
    t_prep = time.perf_counter()

    sift = cv2.SIFT_create(nfeatures=nfeatures, nOctaveLayers=n_octave_layers, contrastThreshold=contrast_threshold)
    if not upright and bucket_grid is None:
        kps, desc = sift.detectAndCompute(query, mask)
        raw_count = len(kps)
        deduped_count = raw_count
        t_det = time.perf_counter()
        t_bkt = t_det
        if rootsift and desc is not None and len(desc) > 0:
            desc = to_rootsift(desc)
        t_comp = time.perf_counter()
    else:
        # Detect with unlimited/configured nfeatures, then upright/dedupe + bucket BEFORE descriptor computation.
        kps_raw = sift.detect(query, mask)
        raw_count = len(kps_raw)
        t_det = time.perf_counter()
        if upright:
            kps_work = dedupe_upright_keypoints(kps_raw)
        else:
            kps_work = list(kps_raw)
        deduped_count = len(kps_work)
        if bucket_grid is not None:
            kps_work = bucket_keypoints(
                kps_work, qw, qh, grid_cols=bucket_grid[0], grid_rows=bucket_grid[1], max_per_cell=max_per_cell
            )
        t_bkt = time.perf_counter()
        if kps_work:
            kps, desc = sift.compute(query, kps_work)
        else:
            kps, desc = [], np.empty((0, 128), dtype=np.float32)
        if rootsift and desc is not None and len(desc) > 0:
            desc = to_rootsift(desc)
        t_comp = time.perf_counter()

    kx = float(qw) / float(orig_w)
    ky = float(qh) / float(orig_h)
    if kps:
        pts = np.array([[kp.pt[0] / kx, kp.pt[1] / ky] for kp in kps], dtype=np.float32)
        sizes = np.array([kp.size / ky for kp in kps], dtype=np.float32)
        responses = np.array([kp.response for kp in kps], dtype=np.float32)
    else:
        pts = np.empty((0, 2), dtype=np.float32)
        sizes = np.empty((0,), dtype=np.float32)
        responses = np.empty((0,), dtype=np.float32)
    if desc is None or len(desc) == 0:
        desc = np.empty((0, 128), dtype=np.float32)
    else:
        desc = np.asarray(desc, dtype=np.float32)

    timings = {
        "preprocess_ms": (t_prep - t0) * 1000.0,
        "detect_ms": (t_det - t_prep) * 1000.0,
        "bucket_ms": (t_bkt - t_det) * 1000.0,
        "compute_ms": (t_comp - t_bkt) * 1000.0,
        "features_ms": (t_comp - t0) * 1000.0,
    }
    return FeatureSet(
        points=pts,
        sizes=sizes,
        responses=responses,
        descriptors=desc,
        raw_count=raw_count,
        deduped_count=deduped_count,
        final_count=len(pts),
        timings_ms=timings,
    )


def fit_similarity_3dof_lo_ransac(
    src_pts: Any,
    dst_pts: Any,
    thresh_px: float,
    min_scale: float,
    max_scale: float,
    iterations: int = 1000,
    seed: int = 0,
    min_inliers: int = 6,
) -> Tuple[Optional[Any], Any, float]:
    """Fit 3-DoF (scale, tx, ty) similarity src -> dst using LO-RANSAC with error in dst pixels."""
    require_cv_numpy()
    src = np.asarray(src_pts, dtype=np.float64).reshape(-1, 2)
    dst = np.asarray(dst_pts, dtype=np.float64).reshape(-1, 2)
    n = len(src)
    empty_mask = np.zeros(n, dtype=bool)
    if n < min_inliers or len(dst) != n:
        return None, empty_mask, float("inf")

    thresh2 = float(thresh_px) ** 2
    rng = np.random.default_rng(seed)

    # Generate 2-point pairs in vectorized chunks
    batch = min(iterations, 512)
    best_count = 0
    best_cost = float("inf")
    best_mask = empty_mask

    rem = iterations
    while rem > 0:
        cur = min(rem, batch)
        rem -= cur
        i = rng.integers(0, n, size=cur)
        j = (i + rng.integers(1, n, size=cur)) % n
        d_src = src[j] - src[i]
        denom = (d_src ** 2).sum(axis=1)
        valid = denom >= 1e-6
        if not np.any(valid):
            continue
        i = i[valid]
        j = j[valid]
        d_src = d_src[valid]
        denom = denom[valid]
        d_dst = dst[j] - dst[i]
        s = (d_src * d_dst).sum(axis=1) / denom
        s_ok = (s >= min_scale) & (s <= max_scale)
        if not np.any(s_ok):
            continue
        i, j, s = i[s_ok], j[s_ok], s[s_ok]
        t = 0.5 * ((dst[i] + dst[j]) - s[:, None] * (src[i] + src[j]))
        pred = s[:, None, None] * src[None, :, :] + t[:, None, :]
        err2 = ((pred - dst[None, :, :]) ** 2).sum(axis=2)
        inliers = err2 <= thresh2
        counts = inliers.sum(axis=1)
        costs = np.minimum(err2, thresh2).sum(axis=1)
        # Rank by max inliers, then min MSAC cost
        order = np.lexsort((costs, -counts))
        top_idx = int(order[0])
        if counts[top_idx] > best_count or (counts[top_idx] == best_count and costs[top_idx] < best_cost):
            best_count = int(counts[top_idx])
            best_cost = float(costs[top_idx])
            best_mask = inliers[top_idx]

    if best_count < min_inliers:
        return None, empty_mask, float("inf")

    # Local optimization: iterative least-squares refit on inliers
    mask = best_mask.copy()
    best_s = 1.0
    best_t = np.zeros(2, dtype=np.float64)
    for _ in range(4):
        if int(mask.sum()) < min_inliers:
            return None, empty_mask, float("inf")
        sp = src[mask]
        dp = dst[mask]
        sm = sp.mean(axis=0)
        dm = dp.mean(axis=0)
        ds = sp - sm
        dd = dp - dm
        denom = float((ds ** 2).sum())
        if denom <= 1e-12:
            return None, empty_mask, float("inf")
        s = float((ds * dd).sum() / denom)
        if not (min_scale <= s <= max_scale) or not math.isfinite(s):
            return None, empty_mask, float("inf")
        t = dm - s * sm
        err2 = ((s * src + t - dst) ** 2).sum(axis=1)
        new_mask = err2 <= thresh2
        best_s, best_t = s, t
        if np.array_equal(new_mask, mask):
            break
        mask = new_mask

    inlier_count = int(mask.sum())
    if inlier_count < min_inliers:
        return None, empty_mask, float("inf")
    M = np.array([[best_s, 0.0, best_t[0]], [0.0, best_s, best_t[1]]], dtype=np.float64)
    errs = np.sqrt(((best_s * src[mask] + best_t - dst[mask]) ** 2).sum(axis=1))
    med_err = float(np.median(errs)) if len(errs) else float("inf")
    return M, mask, med_err


def deduplicate_ratio_matches(
    pairs: Sequence[Sequence[Any]],
    query_points: Any,
    ref_points: Any,
    upp: float,
    ratio: float = 0.8,
) -> List[Any]:
    """Apply Lowe ratio test + C++ split_tracker 0.5px / 0.5-unit spatial deduplication."""
    good = [p[0] for p in pairs if len(p) == 2 and p[0].distance < ratio * p[1].distance]
    good.sort(key=lambda m: m.distance)
    used_q = set()
    used_r = set()
    unique = []
    for m in good:
        qp = query_points[m.queryIdx]
        rp = ref_points[m.trainIdx]
        qkey = (int(round(float(qp[0]) * 2.0)), int(round(float(qp[1]) * 2.0)))
        rkey = (int(round(float(rp[0]) * upp * 2.0)), int(round(float(rp[1]) * upp * 2.0)))
        if qkey not in used_q and rkey not in used_r:
            unique.append(m)
            used_q.add(qkey)
            used_r.add(rkey)
    return unique


def bigmap_quality_accepted(
    inliers: int,
    matches: int,
    error_px: float,
    hull_area: float,
    visible_pixels: int,
    frame_w: int,
    frame_h: int,
) -> bool:
    return (
        frame_w > 0
        and frame_h > 0
        and inliers >= 12
        and matches >= inliers
        and (inliers / float(matches)) >= 0.30
        and math.isfinite(error_px)
        and 0.0 <= error_px <= 2.5 * frame_h / 1440.0
        and math.isfinite(hull_area)
        and visible_pixels > 0
        and hull_area >= float(frame_w) * frame_h * 0.005
        and (hull_area / float(visible_pixels)) >= 0.05
    )


def world_matrix_from_f2r(M_f2r: Any, ref: ReferenceLayerData) -> Tuple[Optional[Any], Optional[Any]]:
    """Invert frame->ref matrix to ref->frame and convert to Kongying world->frame."""
    require_cv_numpy()
    inv = cv2.invertAffineTransform(M_f2r)
    if inv is None or not np.all(np.isfinite(inv)):
        return None, None
    upp = ref.units_per_px
    ox, oy = ref.origin_x, ref.origin_y
    world_to_frame = inv.copy()
    for row in range(2):
        world_to_frame[row, 0] = inv[row, 0] / upp
        world_to_frame[row, 1] = inv[row, 1] / upp
        world_to_frame[row, 2] = (
            inv[row, 2] - inv[row, 0] * ox / upp - inv[row, 1] * oy / upp
        )
    if not np.all(np.isfinite(world_to_frame)):
        return None, None
    return inv, world_to_frame


def corner_discrepancy_px(mat_a: Any, mat_b: Any, width: int, height: int) -> float:
    """Max corner displacement between two Kongying->frame matrices in original frame pixels."""
    require_cv_numpy()
    inv_a = cv2.invertAffineTransform(mat_a)
    corners = np.array(
        [[0.0, 0.0], [float(width), 0.0], [0.0, float(height)], [float(width), float(height)]],
        dtype=np.float64,
    )
    world = corners @ inv_a[:, :2].T + inv_a[:, 2]
    back = world @ mat_b[:, :2].T + mat_b[:, 2]
    diff = back - corners
    return float(np.max(np.hypot(diff[:, 0], diff[:, 1])))


def equivalent_bigmap_geometry(a: RegistrationOutcome, b: RegistrationOutcome, width: int, height: int) -> bool:
    if not a.space or a.space != b.space or a.matrix is None or b.matrix is None:
        return False
    for m in (a.matrix, b.matrix):
        det = float(m[0, 0] * m[1, 1] - m[0, 1] * m[1, 0])
        if not math.isfinite(det) or det <= 1e-16:
            return False
    err = corner_discrepancy_px(a.matrix, b.matrix, width, height)
    return math.isfinite(err) and err <= 8.0 * height / 1440.0


def pose_agreement(a: RegistrationOutcome, b: RegistrationOutcome, width: int, height: int) -> dict:
    """Compute pose agreement metrics between two found registrations on the same frame."""
    if a.mode != "found" or b.mode != "found" or a.matrix is None or b.matrix is None:
        return {"comparable": False, "same_space": a.space == b.space, "agree": False}
    same_space = a.space == b.space
    if not same_space:
        return {"comparable": True, "same_space": False, "agree": False}
    err_px = corner_discrepancy_px(a.matrix, b.matrix, width, height)
    err_3120 = err_px * (3120.0 / float(width))
    sa = math.hypot(float(a.matrix[0, 0]), float(a.matrix[1, 0]))
    sb = math.hypot(float(b.matrix[0, 0]), float(b.matrix[1, 0]))
    scale_ratio = sb / sa if sa > 0 else float("nan")
    inv_a = cv2.invertAffineTransform(a.matrix)
    center = np.array([[width * 0.5, height * 0.5]], dtype=np.float64)
    world_c = center @ inv_a[:, :2].T + inv_a[:, 2]
    b_c = world_c @ b.matrix[:, :2].T + b.matrix[:, 2]
    cshift_3120 = float(math.hypot(b_c[0, 0] - width * 0.5, b_c[0, 1] - height * 0.5) * 3120.0 / width)
    return {
        "comparable": True,
        "same_space": True,
        "agree": err_px <= 8.0 * height / 1440.0,
        "corner_error_px": err_px,
        "corner_error_3120": err_3120,
        "center_shift_3120": cshift_3120,
        "scale_ratio": scale_ratio,
    }


def register_candidate_correspondences(
    query_pts: Any,
    ref_pts: Any,
    matches: Sequence[Any],
    ref: ReferenceLayerData,
    frame_w: int,
    frame_h: int,
    ui_mask: Any,
    *,
    ransac_mode: str = "frame_px_affine",
    ransac_px_1440: float = 3.0,
    min_scale_ratio: float = 0.1,
    max_scale_ratio: float = 6.0,
) -> Optional[Tuple[RegistrationOutcome, Any, Any, Any]]:
    """Run RANSAC + C++ registerBigMap quality gates on deduplicated matches for one reference layer."""
    require_cv_numpy()
    if len(matches) < 6:
        return None
    src_f = np.array([query_pts[m.queryIdx] for m in matches], dtype=np.float32)
    dst_r = np.array([ref_pts[m.trainIdx] for m in matches], dtype=np.float32)
    unit_scale = frame_h / 1440.0
    thresh_frame_px = ransac_px_1440 * unit_scale

    if ransac_mode == "cpp_map_units":
        M_f2r, inlier_flags = cv2.estimateAffinePartial2D(
            src_f, dst_r, method=cv2.RANSAC, ransacReprojThreshold=3.0 / ref.units_per_px
        )
        if M_f2r is None or inlier_flags is None or M_f2r.shape != (2, 3):
            return None
        mask = inlier_flags.ravel().astype(bool)
    elif ransac_mode == "frame_px_affine":
        M_r2f, inlier_flags = cv2.estimateAffinePartial2D(
            dst_r, src_f, method=cv2.RANSAC, ransacReprojThreshold=thresh_frame_px
        )
        if M_r2f is None or inlier_flags is None or M_r2f.shape != (2, 3):
            return None
        M_f2r = cv2.invertAffineTransform(M_r2f)
        mask = inlier_flags.ravel().astype(bool)
    elif ransac_mode == "frame_px_3dof":
        min_r2f = min_scale_ratio * unit_scale * ref.units_per_px
        max_r2f = max_scale_ratio * unit_scale * ref.units_per_px
        M_r2f, mask, _ = fit_similarity_3dof_lo_ransac(
            dst_r, src_f, thresh_px=thresh_frame_px, min_scale=min_r2f, max_scale=max_r2f
        )
        if M_r2f is None:
            return None
        M_f2r = cv2.invertAffineTransform(M_r2f)
    else:
        raise ValueError(f"Unknown ransac_mode: {ransac_mode}")

    if M_f2r is None or not np.all(np.isfinite(M_f2r)):
        return None
    m00, m10 = float(M_f2r[0, 0]), float(M_f2r[1, 0])
    size = math.hypot(m00, m10)
    if size < 1e-6:
        return None
    scale = 1.0 / (size * ref.units_per_px)
    rotation = math.degrees(math.atan2(m10, m00))
    if abs(rotation) > 2.0 or not (min_scale_ratio <= scale / unit_scale <= max_scale_ratio):
        return None

    inlier_count = int(mask.sum())
    if inlier_count < 12:
        return None
    inlier_pts = src_f[mask]
    proj_r = src_f[mask] @ M_f2r[:, :2].T + M_f2r[:, 2]
    frame_errors = np.hypot(proj_r[:, 0] - dst_r[mask, 0], proj_r[:, 1] - dst_r[mask, 1]) / size
    error_px = float(np.median(frame_errors))
    n_matches = len(matches)
    if not bigmap_quality_accepted(inlier_count, n_matches, error_px, float(frame_w) * frame_h, 1, frame_w, frame_h):
        return None

    hull = cv2.convexHull(inlier_pts.reshape(-1, 1, 2))
    hull_area = float(cv2.contourArea(hull))
    visible = cv2.warpAffine(
        ref.context_mask, M_f2r, (frame_w, frame_h), flags=cv2.INTER_NEAREST | cv2.WARP_INVERSE_MAP
    )
    visible = cv2.bitwise_and(visible, ui_mask)
    visible_pixels = int(cv2.countNonZero(visible))
    if not bigmap_quality_accepted(inlier_count, n_matches, error_px, hull_area, visible_pixels, frame_w, frame_h):
        return None

    coords = np.rint(inlier_pts).astype(int)
    in_bounds = (
        (coords[:, 0] >= 0) & (coords[:, 0] < frame_w)
        & (coords[:, 1] >= 0) & (coords[:, 1] < frame_h)
    )
    coords = coords[in_bounds]
    supported = int(np.count_nonzero(visible[coords[:, 1], coords[:, 0]] > 0)) if len(coords) else 0
    if supported < inlier_count * 0.8:
        return None

    support = min(1.0, hull_area / float(visible_pixels))
    inv_r2f, world_to_frame = world_matrix_from_f2r(M_f2r, ref)
    if world_to_frame is None:
        return None
    score = inlier_count * math.sqrt(support) / (1.0 + error_px)
    outcome = RegistrationOutcome(
        mode="found",
        space=ref.space,
        layer_id=ref.id,
        layer_name=ref.name,
        layer_index=ref.index,
        matrix=world_to_frame,
        ref_to_frame=inv_r2f,
        frame_to_ref=M_f2r.copy(),
        inliers=inlier_count,
        matches=n_matches,
        error_px=error_px,
        support=support,
        score=score,
        scale_1440=scale / unit_scale,
    )
    return outcome, mask, src_f, dst_r


def select_best_candidate(candidates: Sequence[RegistrationOutcome], frame_w: int, frame_h: int) -> RegistrationOutcome:
    if not candidates:
        return RegistrationOutcome(mode="rejected", reason="no_valid_candidates")
    ordered = sorted(candidates, key=lambda c: -c.score)
    best = ordered[0]
    for other in ordered[1:]:
        if other.score >= best.score * 0.8 and not equivalent_bigmap_geometry(best, other, frame_w, frame_h):
            return RegistrationOutcome(
                mode="ambiguous",
                candidates_count=len(ordered),
                reason=f"ambiguous:{best.space}/{best.layer_id}_vs_{other.space}/{other.layer_id}",
            )
    best.candidates_count = len(ordered)
    return best


class PreparedReference:
    """Precomputed SIFT features and matcher for one ReferenceLayerData."""

    def __init__(
        self,
        layer: ReferenceLayerData,
        *,
        upright: bool = False,
        rootsift: bool = False,
        matcher_kind: str = "bf",
    ):
        require_cv_numpy()
        self.layer = layer
        self.upright = upright
        self.rootsift = rootsift
        self.matcher_kind = matcher_kind
        feats = extract_sift_features(
            layer.gray,
            use_ui_mask=False,
            max_rows=None,
            target_height=None,
            nfeatures=0,
            n_octave_layers=3,
            contrast_threshold=0.02,
            upright=upright,
            rootsift=rootsift,
            bucket_grid=None,
        )
        self.points = feats.points
        self.sizes = feats.sizes
        self.descriptors = feats.descriptors
        self.matcher = None
        if len(self.descriptors) >= 2:
            if matcher_kind == "flann":
                self.matcher = cv2.FlannBasedMatcher({"algorithm": 1, "trees": 5}, {"checks": 64})
                self.matcher.add([self.descriptors])
                self.matcher.train()
            elif matcher_kind == "bf":
                self.matcher = cv2.BFMatcher(cv2.NORM_L2)
            else:
                raise ValueError(f"Unknown matcher_kind: {matcher_kind}")

    def knn_match(self, query_desc: Any) -> List[Any]:
        if self.matcher is None or len(query_desc) == 0:
            return []
        if self.matcher_kind == "flann":
            return self.matcher.knnMatch(query_desc, k=2)
        return self.matcher.knnMatch(query_desc, self.descriptors, k=2)


def register_frame_against_refs(
    frame: FrameEntry,
    prepared_refs: Sequence[PreparedReference],
    *,
    feature_cfg: dict,
    ransac_mode: str = "cpp_map_units",
    ransac_px_1440: float = 3.0,
) -> RegistrationOutcome:
    """Run registerBigMap-equivalent global registration for one frame."""
    require_cv_numpy()
    feats = extract_sift_features(frame.gray, **feature_cfg)
    if len(feats.descriptors) == 0:
        return RegistrationOutcome(
            mode="rejected",
            timings_ms={**feats.timings_ms, "matching_ms": 0.0, "validation_ms": 0.0, "total_ms": feats.timings_ms["features_ms"]},
            query_features=0,
            raw_features=feats.raw_count,
            reason="empty_query_descriptors",
        )
    ui_mask = bigmap_geometry_mask(frame.width, frame.height)
    matching_ms = 0.0
    validation_ms = 0.0
    candidates: List[RegistrationOutcome] = []
    for pref in prepared_refs:
        tm0 = time.perf_counter()
        if len(pref.descriptors) < 2 or len(feats.points) < 6:
            matching_ms += (time.perf_counter() - tm0) * 1000.0
            continue
        pairs = pref.knn_match(feats.descriptors)
        unique = deduplicate_ratio_matches(pairs, feats.points, pref.points, pref.layer.units_per_px, ratio=0.8)
        matching_ms += (time.perf_counter() - tm0) * 1000.0
        if len(unique) < 6:
            continue
        tv0 = time.perf_counter()
        res = register_candidate_correspondences(
            feats.points,
            pref.points,
            unique,
            pref.layer,
            frame.width,
            frame.height,
            ui_mask,
            ransac_mode=ransac_mode,
            ransac_px_1440=ransac_px_1440,
        )
        validation_ms += (time.perf_counter() - tv0) * 1000.0
        if res is not None:
            candidates.append(res[0])

    tv_sel = time.perf_counter()
    chosen = select_best_candidate(candidates, frame.width, frame.height)
    validation_ms += (time.perf_counter() - tv_sel) * 1000.0
    chosen.query_features = feats.final_count
    chosen.raw_features = feats.raw_count
    chosen.timings_ms = {
        **feats.timings_ms,
        "matching_ms": matching_ms,
        "validation_ms": validation_ms,
        "total_ms": feats.timings_ms["features_ms"] + matching_ms + validation_ms,
    }
    return chosen


def write_json_and_summary(out_dir: Path, stem: str, payload: dict, summary_text: str) -> Tuple[Path, Path]:
    out_dir.mkdir(parents=True, exist_ok=True)
    json_path = out_dir / f"{stem}.json"
    txt_path = out_dir / f"{stem}_summary.txt"
    json_path.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
    txt_path.write_text(summary_text, encoding="utf-8")
    return json_path, txt_path
