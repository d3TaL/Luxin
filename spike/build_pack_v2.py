"""Offline Pack v2 builder: compiles v1 PNG reference pack(s) into a schemaVersion=2
binary archive (index_v2.bin + spatial chunk_XXXX.bin) for zero-SIFT mmap loading on Android.

Features stored per pack:
  - Big-map global IVF index: upright deduped RootSIFT -> PCA-64 -> int8 (in index_v2.bin)
  - Spatial binary chunks (chunk_XXXX.bin) by (space, floor(world_x/chunk_size), floor(world_y/chunk_size)):
      * Big-map int8[64] descriptors + (x_ref, y_ref, layer_id) for fast top-5 verification & Stage 4 local search
      * Minimap lossless uint8[128] oriented SIFT descriptors + (x_ref, y_ref, layer_id) for zero-SIFT SplitTracker
  - Compact grayscale + active/context mask thumbnails inside index_v2.bin (no full-res PNGs needed on phone)

Usage:
  .venv/bin/python spike/build_pack_v2.py --input /storage/emulated/0/Logs/regions-v1.zip --out /tmp/regions-v2.zip
  .venv/bin/python spike/build_pack_v2.py --input regions-v1.zip --minimap-extra all-locations-v1.zip --out /tmp/combined-v2.zip
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass
import json
import math
from pathlib import Path
import struct
import sys
import time
from typing import Dict, List, Optional, Sequence, Tuple
import zipfile

import cv2
import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent))
import bigmap_vnext_common as common  # noqa: E402
import eval_h2_global_index as h2  # noqa: E402

INDEX_MAGIC = b"LXNV2IDX"
CHUNK_MAGIC = b"LXNV2CHK"
MM_IVF_MAGIC = b"LXNMMIVF"
BINARY_VERSION = 1

LAYER_FLAG_BIGMAP = 1 << 0
LAYER_FLAG_MINIMAP = 1 << 1
INDEX_FLAG_HAS_MM_IVF = 1 << 0

# Exact packed little-endian struct formats matching tracker/include/luxin/pack_v2.hpp
# magic(8s) + 8*u32(32) + float(4) + u32(4) = 48 bytes; + 14*u64(112) + 4*u64(32) = 192 bytes
INDEX_HEADER_FMT = "<8s8IfI14Q4Q"
MM_IVF_HEADER_FMT = "<8s3If7Q2Q"    # 8 + 12 + 4 + 56 + 16 = 96 bytes
LAYER_RECORD_FMT = "<4I3d4I3Q4I"    # 16 + 24 + 16 + 24 + 16 = 96 bytes
CHUNK_DIR_FMT = "<4I2i2I4d"         # 16 + 8 + 8 + 32 = 64 bytes
CHUNK_HEADER_FMT = "<8s2I2i4I4d7Q"  # 8 + 8 + 8 + 16 + 32 + 56 = 128 bytes

assert struct.calcsize(INDEX_HEADER_FMT) == 192
assert struct.calcsize(MM_IVF_HEADER_FMT) == 96
assert struct.calcsize(LAYER_RECORD_FMT) == 96
assert struct.calcsize(CHUNK_DIR_FMT) == 64
assert struct.calcsize(CHUNK_HEADER_FMT) == 128


def align64(n: int) -> int:
    return (n + 63) & ~63


def pad64(buf: bytearray) -> int:
    rem = len(buf) & 63
    if rem:
        buf.extend(b"\x00" * (64 - rem))
    return len(buf)


class StringTable:
    def __init__(self) -> None:
        self._buf = bytearray(b"\x00")
        self._offsets: Dict[str, int] = {"": 0}

    def add(self, text: str) -> int:
        if text in self._offsets:
            return self._offsets[text]
        off = len(self._buf)
        self._buf.extend(text.encode("utf-8"))
        self._buf.append(0)
        self._offsets[text] = off
        return off

    def to_bytes(self) -> bytes:
        return bytes(self._buf)


@dataclass
class LayerInput:
    layer: common.ReferenceLayerData
    flags: int


def make_thumbnail(img: np.ndarray, max_side: int, is_mask: bool) -> np.ndarray:
    h, w = img.shape[:2]
    if max(h, w) <= max_side:
        out = img.copy()
    else:
        scale = float(max_side) / float(max(h, w))
        nw = max(1, int(round(w * scale)))
        nh = max(1, int(round(h * scale)))
        interp = cv2.INTER_NEAREST if is_mask else cv2.INTER_AREA
        out = cv2.resize(img, (nw, nh), interpolation=interp)
    if is_mask:
        out = np.where(out > 127, 255, 0).astype(np.uint8)
    else:
        out = out.astype(np.uint8, copy=False)
    return np.ascontiguousarray(out)


def extract_minimap_sift(layer: common.ReferenceLayerData) -> Tuple[np.ndarray, np.ndarray]:
    """Extract standard oriented SIFT descriptors under context_mask matching C++ LayerReference."""
    sift = cv2.SIFT_create(0, 3, 0.02)
    mask = layer.context_mask if layer.context_mask is not None else np.full(layer.gray.shape, 255, dtype=np.uint8)
    kps, desc = sift.detectAndCompute(layer.gray, mask)
    if not kps or desc is None or len(kps) == 0:
        return np.empty((0, 2), dtype=np.float32), np.empty((0, 128), dtype=np.uint8)
    pts = np.array([[kp.pt[0], kp.pt[1]] for kp in kps], dtype=np.float32)
    # OpenCV SIFT descriptors are integer-valued floats in [0, 255]; clip+rint is lossless.
    desc_u8 = np.clip(np.rint(desc), 0, 255).astype(np.uint8)
    return pts, desc_u8


def extract_bigmap_upright_rootsift(layer: common.ReferenceLayerData) -> Tuple[np.ndarray, np.ndarray, np.ndarray]:
    """Extract upright deduped RootSIFT matching C++ LayerReference::prepareBigMapIndex."""
    mask = layer.context_mask if layer.context_mask is not None else np.full(layer.gray.shape, 255, dtype=np.uint8)
    sift = cv2.SIFT_create(0, 3, 0.02)
    raw_kps = sift.detect(layer.gray, mask)
    if not raw_kps:
        return (
            np.empty((0, 2), dtype=np.float32),
            np.empty((0,), dtype=np.float32),
            np.empty((0, 128), dtype=np.float32),
        )
    # Deduplicate upright keypoints identically to C++ dedupeUprightKeypoints
    best_by_key: Dict[Tuple[int, int, int, int], Tuple[int, cv2.KeyPoint]] = {}
    for idx, kp in enumerate(raw_kps):
        key = (
            int(round(kp.pt[0] * 16.0)),
            int(round(kp.pt[1] * 16.0)),
            int(kp.octave),
            int(round(kp.size * 16.0)),
        )
        prev = best_by_key.get(key)
        if prev is None or kp.response > prev[1].response:
            best_by_key[key] = (idx, kp)
    winners = sorted(best_by_key.values(), key=lambda t: t[0])
    upright_kps: List[cv2.KeyPoint] = []
    for _, kp in winners:
        ukp = cv2.KeyPoint(kp.pt[0], kp.pt[1], kp.size, 0.0, kp.response, kp.octave, kp.class_id)
        upright_kps.append(ukp)
    computed_kps, desc = sift.compute(layer.gray, upright_kps)
    if not computed_kps or desc is None or len(computed_kps) == 0:
        return (
            np.empty((0, 2), dtype=np.float32),
            np.empty((0,), dtype=np.float32),
            np.empty((0, 128), dtype=np.float32),
        )
    pts = np.array([[kp.pt[0], kp.pt[1]] for kp in computed_kps], dtype=np.float32)
    sizes = np.array([kp.size for kp in computed_kps], dtype=np.float32)
    desc = common.to_rootsift(desc)
    return pts, sizes, desc


def _prune_coarse_surface_mm_features(
    layer_inputs: Sequence[LayerInput],
    mm_pts_per_layer: List[np.ndarray],
    mm_desc_per_layer: List[np.ndarray],
    inset_units: float,
) -> int:
    """Drop coarse surface_* minimap features strictly inside finer surface_* coverage.

    Uses an eroded union mask (padded beyond the coarse tile's bounds) so internal seams
    between adjacent finer tiles are NOT treated as outer boundaries, while a border band
    of `inset_units` around the outer edge of the finer region is kept for seamless handoff.
    """
    if inset_units < 0.0:
        return 0
    surface_indices = [
        i for i, it in enumerate(layer_inputs)
        if (it.flags & LAYER_FLAG_MINIMAP) and it.layer.id.startswith("surface_")
    ]
    pruned_total = 0
    step = 16.0
    inset_px = int(math.ceil(inset_units / step))

    for lid in surface_indices:
        pts = mm_pts_per_layer[lid]
        if len(pts) == 0:
            continue
        coarse = layer_inputs[lid].layer
        finer = [
            layer_inputs[j].layer for j in surface_indices
            if j != lid
            and layer_inputs[j].layer.space == coarse.space
            and layer_inputs[j].layer.units_per_px < coarse.units_per_px - 1e-6
        ]
        if not finer:
            continue

        ch, cw = coarse.gray.shape[:2]
        pad_u = (inset_px + 2) * step
        gx0 = coarse.origin_x - pad_u
        gy0 = coarse.origin_y - pad_u
        gx1 = coarse.origin_x + cw * coarse.units_per_px + pad_u
        gy1 = coarse.origin_y + ch * coarse.units_per_px + pad_u
        gw = max(1, int(math.ceil((gx1 - gx0) / step)))
        gh = max(1, int(math.ceil((gy1 - gy0) / step)))
        union_mask = np.zeros((gh, gw), dtype=np.uint8)

        any_overlap = False
        for fl in finer:
            fh, fw = fl.gray.shape[:2]
            fx0 = fl.origin_x
            fy0 = fl.origin_y
            fx1 = fx0 + fw * fl.units_per_px
            fy1 = fy0 + fh * fl.units_per_px
            ix0 = max(gx0, fx0)
            iy0 = max(gy0, fy0)
            ix1 = min(gx1, fx1)
            iy1 = min(gy1, fy1)
            if ix1 <= ix0 or iy1 <= iy0:
                continue
            any_overlap = True
            # Project finer context_mask (where >0) onto union_mask grid
            ux0 = max(0, int(math.floor((ix0 - gx0) / step)))
            uy0 = max(0, int(math.floor((iy0 - gy0) / step)))
            ux1 = min(gw, int(math.ceil((ix1 - gx0) / step)))
            uy1 = min(gh, int(math.ceil((iy1 - gy0) / step)))
            if ux1 <= ux0 or uy1 <= uy0:
                continue
            xs = gx0 + (np.arange(ux0, ux1, dtype=np.float64) + 0.5) * step
            ys = gy0 + (np.arange(uy0, uy1, dtype=np.float64) + 0.5) * step
            fxs = np.floor((xs - fx0) / fl.units_per_px).astype(np.int32)
            fys = np.floor((ys - fy0) / fl.units_per_px).astype(np.int32)
            valid_x = (fxs >= 0) & (fxs < fw)
            valid_y = (fys >= 0) & (fys < fh)
            if not (valid_x.any() and valid_y.any()):
                continue
            fxs_c = np.clip(fxs, 0, fw - 1)
            fys_c = np.clip(fys, 0, fh - 1)
            ctx = fl.context_mask if fl.context_mask is not None else np.full((fh, fw), 255, dtype=np.uint8)
            sampled = (ctx[np.ix_(fys_c, fxs_c)] > 127) & np.outer(valid_y, valid_x)
            union_mask[uy0:uy1, ux0:ux1][sampled] = 255

        if not any_overlap or not union_mask.any():
            continue
        if inset_px > 0:
            ksize = 2 * inset_px + 1
            kernel = cv2.getStructuringElement(cv2.MORPH_ELLIPSE, (ksize, ksize))
            eroded = cv2.erode(union_mask, kernel)
        else:
            eroded = union_mask
        if not eroded.any():
            continue

        wx = pts[:, 0].astype(np.float64) * coarse.units_per_px + coarse.origin_x
        wy = pts[:, 1].astype(np.float64) * coarse.units_per_px + coarse.origin_y
        gxs = np.clip(np.floor((wx - gx0) / step).astype(np.int32), 0, gw - 1)
        gys = np.clip(np.floor((wy - gy0) / step).astype(np.int32), 0, gh - 1)
        drop = eroded[gys, gxs] > 0
        n_drop = int(drop.sum())
        if n_drop > 0:
            keep = ~drop
            mm_pts_per_layer[lid] = np.ascontiguousarray(pts[keep], dtype=np.float32)
            mm_desc_per_layer[lid] = np.ascontiguousarray(mm_desc_per_layer[lid][keep], dtype=np.uint8)
            pruned_total += n_drop
    return pruned_total


def build_pack_v2(
    layer_inputs: Sequence[LayerInput],
    out_zip: Path,
    *,
    pack_id: str,
    pack_title: str,
    pack_mode: str = "layered",
    pca_dim: int = 64,
    nlist: int = 256,
    chunk_size_units: int = 4096,
    thumb_max_side: int = 256,
    seed: int = 42,
    prune_coarse_inset_units: float = 300.0,
    build_mm_ivf: bool = True,
) -> dict:
    if not layer_inputs:
        raise ValueError("No input layers provided")
    if pca_dim != 64:
        raise ValueError("Only pca_dim=64 is currently supported by binary format v1")

    t0 = time.perf_counter()
    # Validate unique (space, id)
    seen_ids = set()
    for item in layer_inputs:
        key = (item.layer.space, item.layer.id)
        if key in seen_ids:
            raise ValueError(f"Duplicate (space, id): {key}")
        seen_ids.add(key)

    bm_pts_all: List[np.ndarray] = []
    bm_sizes_all: List[np.ndarray] = []
    bm_layers_all: List[np.ndarray] = []
    bm_desc_all: List[np.ndarray] = []

    mm_pts_per_layer: List[np.ndarray] = []
    mm_desc_per_layer: List[np.ndarray] = []
    bm_counts: List[int] = []
    mm_counts: List[int] = []

    thumbs: List[Tuple[np.ndarray, np.ndarray, np.ndarray]] = []

    for lid, item in enumerate(layer_inputs):
        layer = item.layer
        t_gray = make_thumbnail(layer.gray, thumb_max_side, is_mask=False)
        t_act = make_thumbnail(layer.active_mask, thumb_max_side, is_mask=True)
        t_ctx = make_thumbnail(layer.context_mask, thumb_max_side, is_mask=True)
        thumbs.append((t_gray, t_act, t_ctx))

        if item.flags & LAYER_FLAG_BIGMAP:
            pts, sizes, desc = extract_bigmap_upright_rootsift(layer)
            n_bm = len(pts)
            bm_counts.append(n_bm)
            if n_bm > 0:
                bm_pts_all.append(pts)
                bm_sizes_all.append(sizes)
                bm_layers_all.append(np.full(n_bm, lid, dtype=np.uint16))
                bm_desc_all.append(desc)
        else:
            bm_counts.append(0)

        if item.flags & LAYER_FLAG_MINIMAP:
            m_pts, m_desc = extract_minimap_sift(layer)
            mm_counts.append(len(m_pts))
            mm_pts_per_layer.append(m_pts)
            mm_desc_per_layer.append(m_desc)
        else:
            mm_counts.append(0)
            mm_pts_per_layer.append(np.empty((0, 2), dtype=np.float32))
            mm_desc_per_layer.append(np.empty((0, 128), dtype=np.uint8))

    pruned_coarse_mm = _prune_coarse_surface_mm_features(
        layer_inputs, mm_pts_per_layer, mm_desc_per_layer, prune_coarse_inset_units
    )
    mm_counts = [len(p) for p in mm_pts_per_layer]

    t_feat = time.perf_counter()

    if not bm_desc_all:
        raise ValueError("Zero big-map features extracted across all layers")

    raw_bm_pts = np.concatenate(bm_pts_all, axis=0)
    raw_bm_sizes = np.concatenate(bm_sizes_all, axis=0)
    raw_bm_layers = np.concatenate(bm_layers_all, axis=0)
    raw_bm_desc = np.concatenate(bm_desc_all, axis=0)
    num_bm = len(raw_bm_pts)

    # Fit PCA-64 and quantize to int8
    pca = h2.fit_pca_model(raw_bm_desc, out_dim=pca_dim, seed=seed)
    pca_vecs = pca.transform(raw_bm_desc)
    bm_i8, q_scale = h2.quantize_int8(pca_vecs)

    # Fit coarse IVF centroids on unit-normalized PCA vectors
    eff_nlist = min(max(1, nlist), max(1, num_bm // 16))
    ivf_centroids, assign = h2.kmeans_numpy(
        pca_vecs, eff_nlist, iters=12, seed=seed, normalize_centroids=True
    )
    eff_nlist = int(len(ivf_centroids))
    order = np.argsort(assign, kind="mergesort")
    counts = np.bincount(assign, minlength=eff_nlist)
    ivf_offsets = np.zeros(eff_nlist + 1, dtype=np.uint32)
    np.cumsum(counts, out=ivf_offsets[1:])

    ivf_pts_size = np.empty((num_bm, 3), dtype=np.float32)
    ivf_pts_size[:, :2] = raw_bm_pts[order]
    ivf_pts_size[:, 2] = raw_bm_sizes[order]
    ivf_layers = raw_bm_layers[order].astype(np.uint16, copy=False)
    ivf_desc = bm_i8[order].astype(np.int8, copy=False)

    t_index = time.perf_counter()

    # Partition BigMap & Minimap features into spatial chunks by (space, cell_x, cell_y)
    chunk_bm_lists: Dict[Tuple[str, int, int], List[Tuple[np.ndarray, np.ndarray, np.ndarray]]] = {}
    chunk_mm_lists: Dict[Tuple[str, int, int], List[Tuple[np.ndarray, np.ndarray, np.ndarray]]] = {}
    chunk_bounds: Dict[Tuple[str, int, int], List[float]] = {}

    def update_bounds(ckey: Tuple[str, int, int], wx: np.ndarray, wy: np.ndarray) -> None:
        if len(wx) == 0:
            return
        x0, x1 = float(wx.min()), float(wx.max())
        y0, y1 = float(wy.min()), float(wy.max())
        b = chunk_bounds.get(ckey)
        if b is None:
            chunk_bounds[ckey] = [x0, y0, x1, y1]
        else:
            if x0 < b[0]: b[0] = x0
            if y0 < b[1]: b[1] = y0
            if x1 > b[2]: b[2] = x1
            if y1 > b[3]: b[3] = y1

    # Split big-map features by layer then spatial cell
    bm_cursor = 0
    for lid, item in enumerate(layer_inputs):
        n_bm_l = bm_counts[lid]
        if n_bm_l == 0:
            continue
        layer = item.layer
        pts = raw_bm_pts[bm_cursor:bm_cursor + n_bm_l]
        desc = bm_i8[bm_cursor:bm_cursor + n_bm_l]
        bm_cursor += n_bm_l

        wx = pts[:, 0].astype(np.float64) * layer.units_per_px + layer.origin_x
        wy = pts[:, 1].astype(np.float64) * layer.units_per_px + layer.origin_y
        cxs = np.floor(wx / float(chunk_size_units)).astype(np.int32)
        cys = np.floor(wy / float(chunk_size_units)).astype(np.int32)
        for cx_val, cy_val in sorted(set(zip(cxs.tolist(), cys.tolist()))):
            sel = (cxs == cx_val) & (cys == cy_val)
            ckey = (layer.space, int(cx_val), int(cy_val))
            chunk_bm_lists.setdefault(ckey, []).append(
                (pts[sel], np.full(int(sel.sum()), lid, dtype=np.uint16), desc[sel])
            )
            update_bounds(ckey, wx[sel], wy[sel])

    # Split minimap features by layer then spatial cell
    for lid, item in enumerate(layer_inputs):
        m_pts = mm_pts_per_layer[lid]
        if len(m_pts) == 0:
            continue
        layer = item.layer
        m_desc = mm_desc_per_layer[lid]
        wx = m_pts[:, 0].astype(np.float64) * layer.units_per_px + layer.origin_x
        wy = m_pts[:, 1].astype(np.float64) * layer.units_per_px + layer.origin_y
        cxs = np.floor(wx / float(chunk_size_units)).astype(np.int32)
        cys = np.floor(wy / float(chunk_size_units)).astype(np.int32)
        for cx_val, cy_val in sorted(set(zip(cxs.tolist(), cys.tolist()))):
            sel = (cxs == cx_val) & (cys == cy_val)
            ckey = (layer.space, int(cx_val), int(cy_val))
            chunk_mm_lists.setdefault(ckey, []).append(
                (m_pts[sel], np.full(int(sel.sum()), lid, dtype=np.uint16), m_desc[sel])
            )
            update_bounds(ckey, wx[sel], wy[sel])

    all_chunk_keys = sorted(set(chunk_bm_lists.keys()) | set(chunk_mm_lists.keys()))
    if not all_chunk_keys:
        raise ValueError("No spatial chunks created")

    # Serialize chunk files
    chunk_files: List[Tuple[str, bytes, Tuple[str, int, int], int, int, List[float]]] = []
    for cid, ckey in enumerate(all_chunk_keys):
        space, cx, cy = ckey
        fname = f"chunk_{cid:04d}.bin"
        bm_parts = chunk_bm_lists.get(ckey, [])
        mm_parts = chunk_mm_lists.get(ckey, [])
        if bm_parts:
            c_bm_pts = np.ascontiguousarray(np.concatenate([p[0] for p in bm_parts], axis=0), dtype=np.float32)
            c_bm_lay = np.ascontiguousarray(np.concatenate([p[1] for p in bm_parts], axis=0), dtype=np.uint16)
            c_bm_dsc = np.ascontiguousarray(np.concatenate([p[2] for p in bm_parts], axis=0), dtype=np.int8)
        else:
            c_bm_pts = np.empty((0, 2), dtype=np.float32)
            c_bm_lay = np.empty((0,), dtype=np.uint16)
            c_bm_dsc = np.empty((0, pca_dim), dtype=np.int8)
        if mm_parts:
            c_mm_pts = np.ascontiguousarray(np.concatenate([p[0] for p in mm_parts], axis=0), dtype=np.float32)
            c_mm_lay = np.ascontiguousarray(np.concatenate([p[1] for p in mm_parts], axis=0), dtype=np.uint16)
            c_mm_dsc = np.ascontiguousarray(np.concatenate([p[2] for p in mm_parts], axis=0), dtype=np.uint8)
        else:
            c_mm_pts = np.empty((0, 2), dtype=np.float32)
            c_mm_lay = np.empty((0,), dtype=np.uint16)
            c_mm_dsc = np.empty((0, 128), dtype=np.uint8)

        bounds = chunk_bounds[ckey]
        cbuf = bytearray(struct.calcsize(CHUNK_HEADER_FMT))
        pad64(cbuf)
        bm_pts_off = len(cbuf); cbuf.extend(c_bm_pts.tobytes()); pad64(cbuf)
        bm_lay_off = len(cbuf); cbuf.extend(c_bm_lay.tobytes()); pad64(cbuf)
        bm_dsc_off = len(cbuf); cbuf.extend(c_bm_dsc.tobytes()); pad64(cbuf)
        mm_pts_off = len(cbuf); cbuf.extend(c_mm_pts.tobytes()); pad64(cbuf)
        mm_lay_off = len(cbuf); cbuf.extend(c_mm_lay.tobytes()); pad64(cbuf)
        mm_dsc_off = len(cbuf); cbuf.extend(c_mm_dsc.tobytes()); pad64(cbuf)
        total_chunk_bytes = len(cbuf)

        hdr = struct.pack(
            CHUNK_HEADER_FMT,
            CHUNK_MAGIC,
            BINARY_VERSION,
            cid,
            cx,
            cy,
            pca_dim,
            len(c_bm_pts),
            len(c_mm_pts),
            0,
            bounds[0], bounds[1], bounds[2], bounds[3],
            bm_pts_off, bm_lay_off, bm_dsc_off,
            mm_pts_off, mm_lay_off, mm_dsc_off,
            total_chunk_bytes,
        )
        cbuf[:len(hdr)] = hdr
        chunk_files.append((fname, bytes(cbuf), ckey, len(c_bm_pts), len(c_mm_pts), bounds))

    # Build string table + thumbnail blob + layer records + chunk directory records
    strings = StringTable()
    thumbs_blob = bytearray()
    layer_records = bytearray()
    manifest_layers = []

    for lid, item in enumerate(layer_inputs):
        layer = item.layer
        t_gray, t_act, t_ctx = thumbs[lid]
        th, tw = t_gray.shape[:2]
        gray_off = len(thumbs_blob); thumbs_blob.extend(t_gray.tobytes())
        act_off = len(thumbs_blob); thumbs_blob.extend(t_act.tobytes())
        ctx_off = len(thumbs_blob); thumbs_blob.extend(t_ctx.tobytes())

        id_off = strings.add(layer.id)
        name_off = strings.add(layer.name)
        space_off = strings.add(layer.space)

        layer_records.extend(struct.pack(
            LAYER_RECORD_FMT,
            id_off, name_off, space_off, 0,
            float(layer.units_per_px), float(layer.origin_x), float(layer.origin_y),
            int(layer.gray.shape[1]), int(layer.gray.shape[0]), int(tw), int(th),
            gray_off, act_off, ctx_off,
            bm_counts[lid], mm_counts[lid], item.flags, 0,
        ))
        manifest_layers.append({
            "id": layer.id,
            "name": layer.name,
            "space": layer.space,
            "unitsPerPx": float(layer.units_per_px),
            "originX": float(layer.origin_x),
            "originY": float(layer.origin_y),
            "width": int(layer.gray.shape[1]),
            "height": int(layer.gray.shape[0]),
        })

    chunk_dir_records = bytearray()
    manifest_chunks = []
    for cid, (fname, _, (space, cx, cy), n_bm_c, n_mm_c, bounds) in enumerate(chunk_files):
        fn_off = strings.add(fname)
        sp_off = strings.add(space)
        chunk_dir_records.extend(struct.pack(
            CHUNK_DIR_FMT,
            cid, fn_off, sp_off, 0,
            cx, cy,
            n_bm_c, n_mm_c,
            bounds[0], bounds[1], bounds[2], bounds[3],
        ))
        manifest_chunks.append(fname)

    # Assemble index_v2.bin
    str_bytes = strings.to_bytes()
    ibuf = bytearray(struct.calcsize(INDEX_HEADER_FMT))
    pad64(ibuf)
    strings_off = len(ibuf); ibuf.extend(str_bytes); pad64(ibuf)
    layers_off = len(ibuf); ibuf.extend(layer_records); pad64(ibuf)
    chunks_off = len(ibuf); ibuf.extend(chunk_dir_records); pad64(ibuf)
    pca_mean_off = len(ibuf); ibuf.extend(np.ascontiguousarray(pca.mean, dtype=np.float32).tobytes()); pad64(ibuf)
    pca_comp_off = len(ibuf); ibuf.extend(np.ascontiguousarray(pca.components, dtype=np.float32).tobytes()); pad64(ibuf)
    ivf_cent_off = len(ibuf); ibuf.extend(np.ascontiguousarray(ivf_centroids, dtype=np.float32).tobytes()); pad64(ibuf)
    ivf_offs_off = len(ibuf); ibuf.extend(np.ascontiguousarray(ivf_offsets, dtype=np.uint32).tobytes()); pad64(ibuf)
    ivf_pts_off = len(ibuf); ibuf.extend(np.ascontiguousarray(ivf_pts_size, dtype=np.float32).tobytes()); pad64(ibuf)
    ivf_lay_off = len(ibuf); ibuf.extend(np.ascontiguousarray(ivf_layers, dtype=np.uint16).tobytes()); pad64(ibuf)
    ivf_dsc_off = len(ibuf); ibuf.extend(np.ascontiguousarray(ivf_desc, dtype=np.int8).tobytes()); pad64(ibuf)
    thumbs_off = len(ibuf); ibuf.extend(thumbs_blob); pad64(ibuf)

    # Optional minimap global IVF index (PCA-64 int8) for fast cold global minimap localization
    index_flags = 0
    mm_ivf_off = 0
    mm_ivf_size = 0
    eff_mm_nlist = 0
    mm_q_scale = 0.0
    total_mm = int(sum(mm_counts))
    if build_mm_ivf and total_mm > 0:
        mm_wxy_parts: List[np.ndarray] = []
        mm_lay_parts: List[np.ndarray] = []
        mm_u8_parts: List[np.ndarray] = []
        for lid, item in enumerate(layer_inputs):
            m_pts = mm_pts_per_layer[lid]
            if len(m_pts) == 0:
                continue
            layer = item.layer
            wxy = np.empty((len(m_pts), 2), dtype=np.float32)
            wxy[:, 0] = (m_pts[:, 0].astype(np.float64) * layer.units_per_px + layer.origin_x).astype(np.float32)
            wxy[:, 1] = (m_pts[:, 1].astype(np.float64) * layer.units_per_px + layer.origin_y).astype(np.float32)
            mm_wxy_parts.append(wxy)
            mm_lay_parts.append(np.full(len(m_pts), lid, dtype=np.uint16))
            mm_u8_parts.append(mm_desc_per_layer[lid])

        raw_mm_wxy = np.concatenate(mm_wxy_parts, axis=0)
        raw_mm_lay = np.concatenate(mm_lay_parts, axis=0)
        raw_mm_u8 = np.concatenate(mm_u8_parts, axis=0)
        del mm_wxy_parts, mm_lay_parts, mm_u8_parts

        rng = np.random.default_rng(seed + 101)
        fit_n = min(total_mm, 60000)
        fit_idx = rng.choice(total_mm, size=fit_n, replace=False) if total_mm > fit_n else np.arange(total_mm)
        sample_rs = common.to_rootsift(raw_mm_u8[fit_idx].astype(np.float32))
        mm_pca = h2.fit_pca_model(sample_rs, out_dim=pca_dim, seed=seed + 101)
        del sample_rs

        mm_pca_vecs = np.empty((total_mm, pca_dim), dtype=np.float32)
        for s in range(0, total_mm, 65536):
            e = min(total_mm, s + 65536)
            batch_rs = common.to_rootsift(raw_mm_u8[s:e].astype(np.float32))
            mm_pca_vecs[s:e] = mm_pca.transform(batch_rs)
        del raw_mm_u8

        mm_i8, mm_q_scale = h2.quantize_int8(mm_pca_vecs)
        eff_mm_nlist = min(max(1, nlist), max(1, total_mm // 16))
        mm_centroids, mm_assign = h2.kmeans_numpy(
            mm_pca_vecs, eff_mm_nlist, iters=12, seed=seed + 101, normalize_centroids=True
        )
        del mm_pca_vecs

        eff_mm_nlist = int(len(mm_centroids))
        mm_order = np.argsort(mm_assign, kind="mergesort")
        mm_bin_counts = np.bincount(mm_assign, minlength=eff_mm_nlist)
        mm_ivf_offsets = np.zeros(eff_mm_nlist + 1, dtype=np.uint32)
        np.cumsum(mm_bin_counts, out=mm_ivf_offsets[1:])
        mm_ivf_wxy = np.ascontiguousarray(raw_mm_wxy[mm_order], dtype=np.float32)
        mm_ivf_lay = np.ascontiguousarray(raw_mm_lay[mm_order], dtype=np.uint16)
        mm_ivf_dsc = np.ascontiguousarray(mm_i8[mm_order], dtype=np.int8)
        del raw_mm_wxy, raw_mm_lay, mm_i8, mm_order, mm_assign

        mm_ivf_off = len(ibuf)
        ibuf.extend(b"\x00" * struct.calcsize(MM_IVF_HEADER_FMT))
        pad64(ibuf)
        mm_pca_mean_off = len(ibuf); ibuf.extend(np.ascontiguousarray(mm_pca.mean, dtype=np.float32).tobytes()); pad64(ibuf)
        mm_pca_comp_off = len(ibuf); ibuf.extend(np.ascontiguousarray(mm_pca.components, dtype=np.float32).tobytes()); pad64(ibuf)
        mm_cent_off = len(ibuf); ibuf.extend(np.ascontiguousarray(mm_centroids, dtype=np.float32).tobytes()); pad64(ibuf)
        mm_offs_off = len(ibuf); ibuf.extend(np.ascontiguousarray(mm_ivf_offsets, dtype=np.uint32).tobytes()); pad64(ibuf)
        mm_wxy_off = len(ibuf); ibuf.extend(mm_ivf_wxy.tobytes()); pad64(ibuf)
        mm_lay_off = len(ibuf); ibuf.extend(mm_ivf_lay.tobytes()); pad64(ibuf)
        mm_dsc_off = len(ibuf); ibuf.extend(mm_ivf_dsc.tobytes()); pad64(ibuf)
        mm_ivf_size = len(ibuf) - mm_ivf_off
        mm_hdr = struct.pack(
            MM_IVF_HEADER_FMT,
            MM_IVF_MAGIC,
            pca_dim,
            eff_mm_nlist,
            total_mm,
            float(mm_q_scale),
            mm_pca_mean_off,
            mm_pca_comp_off,
            mm_cent_off,
            mm_offs_off,
            mm_wxy_off,
            mm_lay_off,
            mm_dsc_off,
            0, 0,
        )
        ibuf[mm_ivf_off:mm_ivf_off + len(mm_hdr)] = mm_hdr
        index_flags |= INDEX_FLAG_HAS_MM_IVF

    total_index_bytes = len(ibuf)

    idx_hdr = struct.pack(
        INDEX_HEADER_FMT,
        INDEX_MAGIC,
        BINARY_VERSION,
        pca_dim,
        128,
        eff_nlist,
        len(layer_inputs),
        len(chunk_files),
        num_bm,
        int(chunk_size_units),
        float(q_scale),
        index_flags,
        strings_off, len(str_bytes),
        layers_off,
        chunks_off,
        pca_mean_off,
        pca_comp_off,
        ivf_cent_off,
        ivf_offs_off,
        ivf_pts_off,
        ivf_lay_off,
        ivf_dsc_off,
        thumbs_off, len(thumbs_blob),
        total_index_bytes,
        mm_ivf_off, mm_ivf_size, 0, 0,
    )
    ibuf[:len(idx_hdr)] = idx_hdr

    manifest = {
        "schemaVersion": 2,
        "id": pack_id,
        "title": pack_title,
        "mode": pack_mode,
        "indexFile": "index_v2.bin",
        "chunks": manifest_chunks,
        "layers": manifest_layers,
    }
    manifest_bytes = json.dumps(manifest, ensure_ascii=False, indent=2).encode("utf-8")

    out_zip.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(out_zip, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
        zf.writestr("manifest.json", manifest_bytes)
        zf.writestr("index_v2.bin", bytes(ibuf))
        for fname, cbytes, *_ in chunk_files:
            zf.writestr(fname, cbytes)

    t_done = time.perf_counter()
    total_chunks_bytes = sum(len(c[1]) for c in chunk_files)
    return {
        "out_zip": str(out_zip),
        "zip_bytes": out_zip.stat().st_size,
        "index_bytes": total_index_bytes,
        "chunks_bytes": total_chunks_bytes,
        "extracted_bytes": len(manifest_bytes) + total_index_bytes + total_chunks_bytes,
        "num_layers": len(layer_inputs),
        "num_chunks": len(chunk_files),
        "num_bm_features": num_bm,
        "num_mm_features": sum(mm_counts),
        "pruned_coarse_mm_features": pruned_coarse_mm,
        "nlist": eff_nlist,
        "q_scale": float(q_scale),
        "has_mm_ivf": bool(index_flags & INDEX_FLAG_HAS_MM_IVF),
        "mm_ivf_nlist": eff_mm_nlist,
        "mm_ivf_bytes": mm_ivf_size,
        "mm_q_scale": float(mm_q_scale),
        "timings_ms": {
            "features_ms": round((t_feat - t0) * 1000.0, 1),
            "index_ms": round((t_index - t_feat) * 1000.0, 1),
            "write_ms": round((t_done - t_index) * 1000.0, 1),
            "total_ms": round((t_done - t0) * 1000.0, 1),
        },
    }


def _load_v1_inputs(paths: Sequence[str], flags: int, id_prefix: str = "") -> List[LayerInput]:
    out: List[LayerInput] = []
    for p in paths:
        _, layers = common.load_reference_pack(Path(p))
        for l in layers:
            if id_prefix:
                l = common.ReferenceLayerData(
                    index=l.index,
                    id=f"{id_prefix}{l.id}",
                    name=l.name,
                    space=l.space,
                    gray=l.gray,
                    active_mask=l.active_mask,
                    context_mask=l.context_mask,
                    units_per_px=l.units_per_px,
                    origin_x=l.origin_x,
                    origin_y=l.origin_y,
                )
            out.append(LayerInput(layer=l, flags=flags))
    return out


def main(argv: Optional[Sequence[str]] = None) -> int:
    ap = argparse.ArgumentParser(description="Build offline Luxin Pack v2 (binary mmap + spatial chunks)")
    ap.add_argument("--input", nargs="+", required=True, help="v1 pack ZIP or directory path(s) (bigmap + minimap)")
    ap.add_argument("--minimap-extra", nargs="*", default=[], help="Optional extra v1 pack(s) added for minimap only (e.g., high-res z13 cities)")
    ap.add_argument("--out", required=True, help="Output Pack v2 ZIP path")
    ap.add_argument("--id", default="", help="Pack ID override")
    ap.add_argument("--title", default="", help="Pack title override")
    ap.add_argument("--mode", default="layered", choices=["layered", "position_only", "composite"])
    ap.add_argument("--nlist", type=int, default=256)
    ap.add_argument("--chunk-size", type=int, default=4096)
    ap.add_argument("--thumb-max", type=int, default=256)
    ap.add_argument("--prune-coarse-inset", type=float, default=300.0,
                    help="Prune coarse surface_* minimap features >= this many world units inside finer surface_* coverage (<0 disables)")
    ap.add_argument("--no-mm-ivf", action="store_true", help="Disable optional minimap global IVF index")
    args = ap.parse_args(argv)

    cv2.setNumThreads(1)
    first_meta, _ = common.load_reference_pack(Path(args.input[0]))
    pack_id = args.id or f"{first_meta.get('id', 'luxin-pack')}-v2"
    pack_title = args.title or f"{first_meta.get('title', 'Luxin Pack')} (v2)"

    items = _load_v1_inputs(args.input, LAYER_FLAG_BIGMAP | LAYER_FLAG_MINIMAP)
    if args.minimap_extra:
        existing_keys = {(it.layer.space, it.layer.id) for it in items}
        for extra in _load_v1_inputs(args.minimap_extra, LAYER_FLAG_MINIMAP):
            if (extra.layer.space, extra.layer.id) in existing_keys:
                continue  # Avoid duplicating identical layers (e.g., shared dungeons)
            existing_keys.add((extra.layer.space, extra.layer.id))
            items.append(extra)

    summary = build_pack_v2(
        items,
        Path(args.out),
        pack_id=pack_id,
        pack_title=pack_title,
        pack_mode=args.mode,
        nlist=args.nlist,
        chunk_size_units=args.chunk_size,
        thumb_max_side=args.thumb_max,
        prune_coarse_inset_units=args.prune_coarse_inset,
        build_mm_ivf=not args.no_mm_ivf,
    )
    print(json.dumps(summary, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
