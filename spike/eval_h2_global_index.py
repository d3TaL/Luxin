"""H2 offline experiment: combined multi-region global index (RootSIFT -> PCA-64 -> int8/PQ16x8 -> IVF -> 1-pt Hough -> top-5 3-DoF LO-RANSAC).

Implements PCA, int8 quantization, optional PQ16x8, and coarse IVF k-means in pure NumPy
(with optional faiss acceleration only if importable).

Usage:
  python3 spike/eval_h2_global_index.py --frames PATH [PATH ...] --pack PACK_OR_DIR --out OUT_DIR
      [--select 183953,184124,185915] [--nlist 256] [--nprobe 12] [--topk 4] [--pq] [--labels-json labels.json] [--poses-json out/h1_query_quality.json]
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass
import json
import math
from pathlib import Path
import statistics
import sys
import time
from typing import Any, Dict, List, Optional, Sequence, Tuple

try:
    import numpy as np
except ImportError:  # pragma: no cover
    np = None  # type: ignore

try:  # Optional acceleration only; pure NumPy path is always complete.
    import faiss  # type: ignore
except ImportError:  # pragma: no cover
    faiss = None  # type: ignore

sys.path.insert(0, str(Path(__file__).resolve().parent))
import bigmap_vnext_common as common  # noqa: E402


def _require_np() -> None:
    if np is None:
        raise RuntimeError("numpy is required for eval_h2_global_index.py")


@dataclass
class PCAModel:
    mean: Any        # (D,) float32
    components: Any  # (out_dim, D) float32

    def transform(self, x: Any) -> Any:
        _require_np()
        x32 = np.asarray(x, dtype=np.float32)
        if len(x32) == 0:
            return np.empty((0, self.components.shape[0]), dtype=np.float32)
        proj = (x32 - self.mean) @ self.components.T
        norms = np.linalg.norm(proj, axis=1, keepdims=True)
        proj /= np.maximum(norms, 1e-12)
        return proj.astype(np.float32)

    def nbytes(self) -> int:
        return int(self.mean.nbytes + self.components.nbytes)


def fit_pca_model(x: Any, out_dim: int = 64, max_fit_samples: int = 60000, seed: int = 42) -> PCAModel:
    _require_np()
    arr = np.asarray(x, dtype=np.float32)
    n, d = arr.shape
    if n == 0:
        raise ValueError("Cannot fit PCA on empty descriptor array")
    if n > max_fit_samples:
        rng = np.random.default_rng(seed)
        idx = rng.choice(n, size=max_fit_samples, replace=False)
        fit_x = arr[idx]
    else:
        fit_x = arr
    mean = fit_x.mean(axis=0).astype(np.float32)
    centered = (fit_x - mean).astype(np.float64)
    cov = (centered.T @ centered) / max(1, len(fit_x) - 1)
    _, eigvecs = np.linalg.eigh(cov)
    dim = min(out_dim, d)
    comps = eigvecs[:, ::-1][:, :dim].T.astype(np.float32)
    return PCAModel(mean=mean, components=comps)


def quantize_int8(vectors: Any, q_scale: Optional[float] = None) -> Tuple[Any, float]:
    """Quantize unit-L2 PCA vectors to int8 with a global scale factor."""
    _require_np()
    v = np.asarray(vectors, dtype=np.float32)
    if len(v) == 0:
        return np.empty((0, v.shape[1] if v.ndim == 2 else 64), dtype=np.int8), float(q_scale or 127.0)
    if q_scale is None:
        p999 = float(np.percentile(np.abs(v), 99.9))
        q_scale = min(254.0, 127.0 / max(1e-4, p999))
    q = np.clip(np.rint(v * q_scale), -127, 127).astype(np.int8)
    return q, float(q_scale)


def dequantize_int8(q_vectors: Any, q_scale: float) -> Any:
    _require_np()
    return q_vectors.astype(np.float32) / float(q_scale)


def kmeans_numpy(
    x: Any,
    k: int,
    *,
    iters: int = 12,
    max_train: int = 50000,
    seed: int = 42,
    normalize_centroids: bool = True,
) -> Tuple[Any, Any]:
    """Pure-NumPy k-means (k-means++ init + Lloyd iterations)."""
    _require_np()
    arr = np.asarray(x, dtype=np.float32)
    n, d = arr.shape
    if n == 0 or k < 1:
        raise ValueError("Invalid k-means input")
    k = min(k, n)
    rng = np.random.default_rng(seed)
    if n > max_train:
        train = arr[rng.choice(n, size=max_train, replace=False)]
    else:
        train = arr

    # Greedy k-means++ initialization on training subset
    centroids = np.empty((k, d), dtype=np.float32)
    first = int(rng.integers(0, len(train)))
    centroids[0] = train[first]
    train_norm2 = (train ** 2).sum(axis=1)
    c0_norm2 = float((centroids[0] ** 2).sum())
    min_d2 = np.maximum(0.0, train_norm2 + c0_norm2 - 2.0 * (train @ centroids[0]))
    n_local_trials = 2 + int(np.log(max(k, 2)))
    for ci in range(1, k):
        total = float(min_d2.sum())
        if total <= 1e-12:
            centroids[ci] = train[int(rng.integers(0, len(train)))]
            c_norm2 = float((centroids[ci] ** 2).sum())
            d2 = np.maximum(0.0, train_norm2 + c_norm2 - 2.0 * (train @ centroids[ci]))
            np.minimum(min_d2, d2, out=min_d2)
        else:
            probs = min_d2.astype(np.float64)
            probs /= probs.sum()
            candidates = rng.choice(len(train), size=n_local_trials, p=probs)
            cand_vecs = train[candidates]
            cand_norm2 = (cand_vecs ** 2).sum(axis=1)[:, None]
            cand_d2 = np.maximum(0.0, cand_norm2 + train_norm2[None, :] - 2.0 * (cand_vecs @ train.T))
            cand_min_d2 = np.minimum(min_d2[None, :], cand_d2)
            best_idx = int(np.argmin(cand_min_d2.sum(axis=1)))
            centroids[ci] = cand_vecs[best_idx]
            min_d2 = cand_min_d2[best_idx]

    for _ in range(iters):
        c_norm2 = (centroids ** 2).sum(axis=1)
        dists = train_norm2[:, None] + c_norm2[None, :] - 2.0 * (train @ centroids.T)
        labels = np.argmin(dists, axis=1)
        counts = np.bincount(labels, minlength=k)
        new_c = np.zeros((k, d), dtype=np.float32)
        np.add.at(new_c, labels, train)
        non_empty = counts > 0
        new_c[non_empty] /= counts[non_empty, None]
        if not np.all(non_empty):
            pt_dist = dists[np.arange(len(train)), labels].copy()
            for empty_id in np.flatnonzero(~non_empty):
                far_idx = int(np.argmax(pt_dist))
                new_c[empty_id] = train[far_idx]
                pt_dist[far_idx] = -1.0
        if normalize_centroids:
            norms = np.linalg.norm(new_c, axis=1, keepdims=True)
            new_c /= np.maximum(norms, 1e-12)
        centroids = new_c

    # Assign ALL vectors in chunks to bound temporary memory
    assign = np.empty(n, dtype=np.int32)
    c_norm2 = (centroids ** 2).sum(axis=1)
    chunk = 16384
    for start in range(0, n, chunk):
        sub = arr[start:start + chunk]
        s_norm2 = (sub ** 2).sum(axis=1, keepdims=True)
        dists = s_norm2 + c_norm2[None, :] - 2.0 * (sub @ centroids.T)
        assign[start:start + chunk] = np.argmin(dists, axis=1)
    return centroids, assign


@dataclass
class PQ16x8:
    centroids: Any  # (M, K, d_sub) float32, M=16, K<=256, d_sub=4

    @property
    def m(self) -> int:
        return int(self.centroids.shape[0])

    @property
    def k(self) -> int:
        return int(self.centroids.shape[1])

    @property
    def d_sub(self) -> int:
        return int(self.centroids.shape[2])

    @classmethod
    def fit(cls, vectors: Any, m: int = 16, k: int = 256, iters: int = 10, seed: int = 42) -> "PQ16x8":
        _require_np()
        v = np.asarray(vectors, dtype=np.float32)
        n, d = v.shape
        if d % m != 0:
            raise ValueError(f"Vector dim {d} must be divisible by M={m}")
        d_sub = d // m
        k_eff = min(k, max(1, n))
        books = np.zeros((m, k_eff, d_sub), dtype=np.float32)
        for sub_idx in range(m):
            sub_v = v[:, sub_idx * d_sub:(sub_idx + 1) * d_sub]
            c, _ = kmeans_numpy(sub_v, k_eff, iters=iters, seed=seed + sub_idx, normalize_centroids=False)
            books[sub_idx, :len(c)] = c
        return cls(centroids=books)

    def encode(self, vectors: Any) -> Any:
        _require_np()
        v = np.asarray(vectors, dtype=np.float32)
        n = len(v)
        codes = np.empty((n, self.m), dtype=np.uint8)
        for sub_idx in range(self.m):
            sub_v = v[:, sub_idx * self.d_sub:(sub_idx + 1) * self.d_sub]
            c = self.centroids[sub_idx]
            s2 = (sub_v ** 2).sum(axis=1, keepdims=True)
            c2 = (c ** 2).sum(axis=1)[None, :]
            d2 = s2 + c2 - 2.0 * (sub_v @ c.T)
            codes[:, sub_idx] = np.argmin(d2, axis=1).astype(np.uint8)
        return codes

    def build_lut(self, queries: Any) -> Any:
        """Compute ADC squared-L2 lookup table (n_q, M, K)."""
        _require_np()
        q = np.asarray(queries, dtype=np.float32)
        n_q = len(q)
        lut = np.empty((n_q, self.m, self.k), dtype=np.float32)
        for sub_idx in range(self.m):
            sub_q = q[:, sub_idx * self.d_sub:(sub_idx + 1) * self.d_sub]
            c = self.centroids[sub_idx]
            q2 = (sub_q ** 2).sum(axis=1, keepdims=True)
            c2 = (c ** 2).sum(axis=1)[None, :]
            lut[:, sub_idx, :] = np.maximum(0.0, q2 + c2 - 2.0 * (sub_q @ c.T))
        return lut

    def nbytes(self) -> int:
        return int(self.centroids.nbytes)


class GlobalHoughIndex:
    """Combined multi-layer IVF + (int8 or PQ16x8) + 1-point Hough + local 3-DoF verification index."""

    def __init__(
        self,
        layers: Sequence[common.ReferenceLayerData],
        *,
        upright: bool = True,
        pca_dim: int = 64,
        nlist: int = 256,
        use_pq: bool = False,
        pq_k: int = 256,
        use_faiss: bool = False,
    ):
        _require_np()
        common.require_cv_numpy()
        self.layers = list(layers)
        self.upright = upright
        self.pca_dim = pca_dim
        self.use_pq = use_pq
        self.backend = "faiss" if (use_faiss and faiss is not None) else "numpy"

        t0 = time.perf_counter()
        all_pts: List[Any] = []
        all_sizes: List[Any] = []
        all_layers: List[Any] = []
        all_desc: List[Any] = []

        self.layer_local_slices: Dict[int, Tuple[int, int]] = {}
        cursor = 0
        for lid, layer in enumerate(self.layers):
            feats = common.extract_sift_features(
                layer.gray,
                use_ui_mask=False,
                max_rows=None,
                target_height=None,
                nfeatures=0,
                n_octave_layers=3,
                contrast_threshold=0.02,
                upright=upright,
                rootsift=True,
                bucket_grid=None,
            )
            n_f = len(feats.points)
            self.layer_local_slices[lid] = (cursor, cursor + n_f)
            cursor += n_f
            if n_f > 0:
                all_pts.append(feats.points.astype(np.float32))
                all_sizes.append(feats.sizes.astype(np.float32))
                all_layers.append(np.full(n_f, lid, dtype=np.uint16))
                all_desc.append(feats.descriptors.astype(np.float32))

        t_feat = time.perf_counter()
        if cursor == 0:
            raise ValueError("Zero reference features extracted across pack")

        raw_pts = np.concatenate(all_pts, axis=0)
        raw_sizes = np.concatenate(all_sizes, axis=0)
        raw_layers = np.concatenate(all_layers, axis=0)
        raw_desc = np.concatenate(all_desc, axis=0)
        self.raw_float32_desc_bytes = int(raw_desc.nbytes)

        # PCA-64 fit + projection
        self.pca = fit_pca_model(raw_desc, out_dim=pca_dim)
        pca_vecs = self.pca.transform(raw_desc)
        t_pca = time.perf_counter()

        # Keep layer-contiguous int8 descriptors for fast local ratio verification on top-5 candidates
        self.local_int8, self.q_scale = quantize_int8(pca_vecs)
        self.local_pts = raw_pts

        # Coarse IVF clustering
        eff_nlist = min(max(1, nlist), max(1, len(pca_vecs) // 8))
        if self.backend == "faiss":
            km = faiss.Kmeans(pca_vecs.shape[1], eff_nlist, niter=12, verbose=False, seed=42)
            km.train(pca_vecs)
            self.ivf_centroids = km.centroids.astype(np.float32)
            _, assign = km.index.search(pca_vecs, 1)
            assign = assign.ravel().astype(np.int32)
        else:
            self.ivf_centroids, assign = kmeans_numpy(pca_vecs, eff_nlist, iters=12, normalize_centroids=True)
        self.nlist = int(len(self.ivf_centroids))

        order = np.argsort(assign, kind="mergesort")
        counts = np.bincount(assign, minlength=self.nlist)
        self.list_offsets = np.zeros(self.nlist + 1, dtype=np.int32)
        np.cumsum(counts, out=self.list_offsets[1:])

        self.db_pts = raw_pts[order]
        self.db_sizes = raw_sizes[order]
        self.db_layers = raw_layers[order]
        pca_sorted = pca_vecs[order]

        if use_pq:
            self.pq = PQ16x8.fit(pca_sorted, m=16, k=pq_k)
            self.db_codes = self.pq.encode(pca_sorted)
            self.db_int8 = None
        else:
            self.pq = None
            self.db_int8 = self.local_int8[order]
            self.db_codes = None

        t_end = time.perf_counter()
        self.build_timings_ms = {
            "ref_sift_ms": (t_feat - t0) * 1000.0,
            "pca_ms": (t_pca - t_feat) * 1000.0,
            "ivf_quant_ms": (t_end - t_pca) * 1000.0,
            "total_build_ms": (t_end - t0) * 1000.0,
        }
        self.num_descriptors = int(cursor)

    def memory_breakdown_bytes(self) -> Dict[str, int]:
        code_bytes = int(self.db_codes.nbytes) if self.db_codes is not None else int(self.db_int8.nbytes)
        pq_bytes = self.pq.nbytes() if self.pq is not None else 0
        ivf_bytes = int(self.ivf_centroids.nbytes + self.list_offsets.nbytes)
        meta_bytes = int(self.db_pts.nbytes + self.db_sizes.nbytes + self.db_layers.nbytes)
        pca_bytes = self.pca.nbytes()
        total = code_bytes + pq_bytes + ivf_bytes + meta_bytes + pca_bytes
        return {
            "codes_bytes": code_bytes,
            "pq_codebook_bytes": pq_bytes,
            "ivf_bytes": ivf_bytes,
            "metadata_bytes": meta_bytes,
            "pca_bytes": pca_bytes,
            "total_index_bytes": total,
            "baseline_float32_desc_bytes": self.raw_float32_desc_bytes,
        }

    def knn_search(self, query_pca: Any, *, topk: int = 4, nprobe: int = 12) -> Tuple[Any, Any]:
        """Return (indices, squared_distances) of shape (n_q, topk) into ordered DB arrays."""
        _require_np()
        n_q = len(query_pca)
        if n_q == 0:
            return np.empty((0, topk), dtype=np.int32), np.empty((0, topk), dtype=np.float32)
        nprobe_eff = min(max(1, nprobe), self.nlist)
        q_i8, _ = quantize_int8(query_pca, q_scale=self.q_scale)

        # Coarse assignment
        q2 = (query_pca ** 2).sum(axis=1, keepdims=True)
        c2 = (self.ivf_centroids ** 2).sum(axis=1)[None, :]
        c_dists = q2 + c2 - 2.0 * (query_pca @ self.ivf_centroids.T)
        if nprobe_eff < self.nlist:
            probe_lists = np.argpartition(c_dists, nprobe_eff - 1, axis=1)[:, :nprobe_eff]
        else:
            probe_lists = np.broadcast_to(np.arange(self.nlist, dtype=np.int32), (n_q, self.nlist))

        lut = self.pq.build_lut(query_pca) if self.use_pq and self.pq is not None else None
        out_idx = np.full((n_q, topk), -1, dtype=np.int32)
        out_dist = np.full((n_q, topk), np.inf, dtype=np.float32)

        # Group queries by probed list for vectorized scoring
        list_to_queries: Dict[int, List[int]] = {}
        for qi in range(n_q):
            for cid in probe_lists[qi]:
                list_to_queries.setdefault(int(cid), []).append(qi)

        cand_dists: List[List[Tuple[float, int]]] = [[] for _ in range(n_q)]
        if self.use_pq:
            for cid, q_indices in list_to_queries.items():
                s, e = int(self.list_offsets[cid]), int(self.list_offsets[cid + 1])
                if e <= s:
                    continue
                codes = self.db_codes[s:e]  # (L, 16)
                q_arr = np.asarray(q_indices, dtype=np.int32)
                dmat = np.zeros((len(q_arr), e - s), dtype=np.float32)
                for m in range(self.pq.m):
                    dmat += lut[q_arr, m][:, codes[:, m]]
                k_loc = min(topk, e - s)
                top_loc = np.argpartition(dmat, k_loc - 1, axis=1)[:, :k_loc]
                rows = np.arange(len(q_arr))[:, None]
                vals = dmat[rows, top_loc]
                for r_i, qi in enumerate(q_arr):
                    for j in range(k_loc):
                        cand_dists[int(qi)].append((float(vals[r_i, j]), s + int(top_loc[r_i, j])))
        else:
            inv_s2 = np.float32(1.0 / (self.q_scale * self.q_scale))
            # For dim <= 128, dim * 127^2 = 2,064,512 < 2^24, so float32 dot products and
            # squared norms are bit-exact with int32 while using BLAS SGEMM.
            q_f32 = q_i8.astype(np.float32)
            q_n2 = (q_f32 ** 2).sum(axis=1)
            for cid, q_indices in list_to_queries.items():
                s, e = int(self.list_offsets[cid]), int(self.list_offsets[cid + 1])
                if e <= s:
                    continue
                db_f32 = self.db_int8[s:e].astype(np.float32)
                db_n2 = (db_f32 ** 2).sum(axis=1)
                q_arr = np.asarray(q_indices, dtype=np.int32)
                dots = q_f32[q_arr] @ db_f32.T
                dmat = np.maximum(0.0, q_n2[q_arr, None] + db_n2[None, :] - 2.0 * dots) * inv_s2
                k_loc = min(topk, e - s)
                top_loc = np.argpartition(dmat, k_loc - 1, axis=1)[:, :k_loc]
                rows = np.arange(len(q_arr))[:, None]
                vals = dmat[rows, top_loc]
                for r_i, qi in enumerate(q_arr):
                    for j in range(k_loc):
                        cand_dists[int(qi)].append((float(vals[r_i, j]), s + int(top_loc[r_i, j])))

        for qi in range(n_q):
            hits = cand_dists[qi]
            if not hits:
                continue
            hits.sort(key=lambda x: x[0])
            for r in range(min(topk, len(hits))):
                out_dist[qi, r] = hits[r][0]
                out_idx[qi, r] = hits[r][1]
        return out_idx, out_dist

    def query_frame(
        self,
        frame: common.FrameEntry,
        *,
        topk: int = 4,
        nprobe: int = 12,
        top_candidates: int = 5,
        ransac_px_1440: float = 3.0,
        target_height: int = 720,
        max_per_cell: int = 12,
    ) -> dict:
        _require_np()
        feats = common.extract_sift_features(
            frame.gray,
            use_ui_mask=True,
            max_rows=None,
            target_height=target_height,
            nfeatures=0,
            n_octave_layers=3,
            contrast_threshold=0.02,
            upright=self.upright,
            rootsift=True,
            bucket_grid=(16, 8),
            max_per_cell=max_per_cell,
        )
        if len(feats.descriptors) == 0:
            return {
                "outcome": common.RegistrationOutcome(mode="rejected", query_features=0, reason="empty_descriptors"),
                "hough_candidates": [],
                "verified_candidates": [],
                "hough_margin": None,
                "geom_margin": None,
                "timings_ms": {**feats.timings_ms, "ivf_search_ms": 0.0, "hough_ms": 0.0, "verify_ms": 0.0, "total_ms": feats.timings_ms["features_ms"]},
            }

        t_ivf0 = time.perf_counter()
        q_pca = self.pca.transform(feats.descriptors)
        ann_idx, ann_dist = self.knn_search(q_pca, topk=topk, nprobe=nprobe)
        t_ivf1 = time.perf_counter()

        # 1-point Hough voting over (layer_id, Xc, Yc, log2 s)
        hough_bins: Dict[Tuple[int, int, int, int], List[float]] = {}
        # Store sum_weight, sum_xc, sum_yc, sum_log2s, count -> [w, w*xc, w*yc, w*ls]
        unit_scale = frame.height / 1440.0
        scale_step = 0.5
        hw, hh = frame.width * 0.5, frame.height * 0.5

        for qi in range(len(feats.points)):
            xq, yq = float(feats.points[qi, 0]), float(feats.points[qi, 1])
            sq = max(float(feats.sizes[qi]), 1e-3)
            for rank in range(topk):
                r_idx = int(ann_idx[qi, rank])
                if r_idx < 0:
                    continue
                lid = int(self.db_layers[r_idx])
                layer = self.layers[lid]
                xr, yr = float(self.db_pts[r_idx, 0]), float(self.db_pts[r_idx, 1])
                sr = float(self.db_sizes[r_idx])
                s_f2r = sr / sq
                if s_f2r <= 1e-6:
                    continue
                s_frame_per_unit = 1.0 / (s_f2r * layer.units_per_px)
                rel_scale = s_frame_per_unit / unit_scale
                if not (0.08 <= rel_scale <= 7.5):
                    continue
                xc_ref = xr - s_f2r * (xq - hw)
                yc_ref = yr - s_f2r * (yq - hh)
                xc = xc_ref * layer.units_per_px + layer.origin_x
                yc = yc_ref * layer.units_per_px + layer.origin_y
                log2_s = math.log2(rel_scale)

                w = 1.0 / (1.0 + rank)
                bs_f = log2_s / scale_step
                bs0 = int(math.floor(bs_f))
                for bs in (bs0, bs0 + 1):
                    ws = w * max(0.0, 1.0 - abs(bs_f - bs))
                    if ws <= 0.0:
                        continue
                    s_bin = unit_scale * (2.0 ** (bs * scale_step))
                    xy_step = max(20.0, 0.25 * frame.width / s_bin)
                    bx_f = xc / xy_step
                    by_f = yc / xy_step
                    bx0, by0 = int(math.floor(bx_f)), int(math.floor(by_f))
                    for bx in (bx0, bx0 + 1):
                        wx = max(0.0, 1.0 - abs(bx_f - bx))
                        if wx <= 0.0:
                            continue
                        for by in (by0, by0 + 1):
                            wy = max(0.0, 1.0 - abs(by_f - by))
                            weight = ws * wx * wy
                            if weight <= 0.0:
                                continue
                            bkey = (lid, bx, by, bs)
                            acc = hough_bins.get(bkey)
                            if acc is None:
                                hough_bins[bkey] = [weight, weight * xc, weight * yc, weight * log2_s]
                            else:
                                acc[0] += weight
                                acc[1] += weight * xc
                                acc[2] += weight * yc
                                acc[3] += weight * log2_s

        # Non-maximum suppression across bins -> top-K distinct Hough candidates
        sorted_bins = sorted(hough_bins.items(), key=lambda kv: -kv[1][0])
        hough_candidates: List[dict] = []
        for bkey, acc in sorted_bins:
            lid, _, _, _ = bkey
            tot_w = acc[0]
            xc = acc[1] / tot_w
            yc = acc[2] / tot_w
            log2_s = acc[3] / tot_w
            s_est = unit_scale * (2.0 ** log2_s)
            view_w_units = frame.width / max(s_est, 1e-6)
            duplicate = False
            for existing in hough_candidates:
                if existing["layer_index"] == lid:
                    dist = math.hypot(xc - existing["xc"], yc - existing["yc"])
                    if dist <= 0.55 * view_w_units and abs(log2_s - existing["log2_s"]) <= 0.75:
                        duplicate = True
                        break
            if duplicate:
                continue
            layer = self.layers[lid]
            hough_candidates.append(
                {
                    "rank": len(hough_candidates) + 1,
                    "layer_index": lid,
                    "space": layer.space,
                    "layer_id": layer.id,
                    "layer_name": layer.name,
                    "votes": float(tot_w),
                    "xc": float(xc),
                    "yc": float(yc),
                    "scale_1440": float(2.0 ** log2_s),
                    "log2_s": float(log2_s),
                }
            )
            if len(hough_candidates) >= top_candidates:
                break
        t_hough = time.perf_counter()

        # Verify top-5 candidates with local ratio 0.8 + 3-DoF LO-RANSAC in frame pixels
        ui_mask = common.bigmap_geometry_mask(frame.width, frame.height)
        verified_candidates: List[common.RegistrationOutcome] = []
        q_i8, _ = quantize_int8(q_pca, q_scale=self.q_scale)
        q_f32 = q_i8.astype(np.float32)
        q_n2 = (q_f32 ** 2).sum(axis=1)
        inv_s2 = np.float32(1.0 / (self.q_scale * self.q_scale))

        for cand in hough_candidates:
            lid = cand["layer_index"]
            layer = self.layers[lid]
            s_est = unit_scale * cand["scale_1440"]
            xc_ref = (cand["xc"] - layer.origin_x) / layer.units_per_px
            yc_ref = (cand["yc"] - layer.origin_y) / layer.units_per_px
            half_w_ref = 0.85 * frame.width / (s_est * layer.units_per_px)
            half_h_ref = 0.85 * frame.height / (s_est * layer.units_per_px)

            s_slice, e_slice = self.layer_local_slices[lid]
            pts_layer = self.local_pts[s_slice:e_slice]
            if len(pts_layer) < 2:
                continue
            in_roi = (
                (np.abs(pts_layer[:, 0] - xc_ref) <= half_w_ref)
                & (np.abs(pts_layer[:, 1] - yc_ref) <= half_h_ref)
            )
            loc_pts = pts_layer[in_roi]
            if len(loc_pts) < 2:
                continue
            loc_f32 = self.local_int8[s_slice:e_slice][in_roi].astype(np.float32)
            loc_n2 = (loc_f32 ** 2).sum(axis=1)
            dmat = np.maximum(0.0, q_n2[:, None] + loc_n2[None, :] - 2.0 * (q_f32 @ loc_f32.T)) * inv_s2
            top2 = np.argpartition(dmat, 1, axis=1)[:, :2]
            rows = np.arange(len(q_f32))[:, None]
            d_top2 = np.sqrt(dmat[rows, top2])
            swap = d_top2[:, 1] < d_top2[:, 0]
            if np.any(swap):
                top2[swap] = top2[swap][:, ::-1]
                d_top2[swap] = d_top2[swap][:, ::-1]

            good_pairs = []
            for qi in range(len(top2)):
                d0, d1 = float(d_top2[qi, 0]), float(d_top2[qi, 1])
                if d0 < 0.8 * d1:
                    good_pairs.append(
                        (
                            common.cv2.DMatch(int(qi), int(top2[qi, 0]), d0),
                            common.cv2.DMatch(int(qi), int(top2[qi, 1]), d1),
                        )
                    )
            unique = common.deduplicate_ratio_matches(
                good_pairs, feats.points, loc_pts, layer.units_per_px, ratio=0.8
            )
            if len(unique) < 6:
                continue
            res = common.register_candidate_correspondences(
                feats.points,
                loc_pts,
                unique,
                layer,
                frame.width,
                frame.height,
                ui_mask,
                ransac_mode="frame_px_3dof",
                ransac_px_1440=ransac_px_1440,
            )
            if res is not None:
                verified_candidates.append(res[0])

        chosen = common.select_best_candidate(verified_candidates, frame.width, frame.height)
        t_ver = time.perf_counter()

        hough_margin = None
        if len(hough_candidates) >= 2 and hough_candidates[1]["votes"] > 0:
            hough_margin = hough_candidates[0]["votes"] / hough_candidates[1]["votes"]

        geom_margin = None
        ordered_v = sorted(verified_candidates, key=lambda c: -c.score)
        if len(ordered_v) >= 2:
            distinct = [c for c in ordered_v[1:] if not common.equivalent_bigmap_geometry(ordered_v[0], c, frame.width, frame.height)]
            if distinct and distinct[0].score > 0:
                geom_margin = ordered_v[0].score / distinct[0].score

        timings = {
            **feats.timings_ms,
            "ivf_search_ms": (t_ivf1 - t_ivf0) * 1000.0,
            "hough_ms": (t_hough - t_ivf1) * 1000.0,
            "verify_ms": (t_ver - t_hough) * 1000.0,
            "total_ms": feats.timings_ms["features_ms"] + (t_ver - t_ivf0) * 1000.0,
        }
        chosen.query_features = feats.final_count
        chosen.raw_features = feats.raw_count
        chosen.timings_ms = timings
        return {
            "outcome": chosen,
            "hough_candidates": hough_candidates,
            "verified_candidates": ordered_v,
            "hough_margin": hough_margin,
            "geom_margin": geom_margin,
            "timings_ms": timings,
        }


def _load_poses_from_json(poses_json: Path, variant: str = "baseline_framepx") -> Dict[str, dict]:
    raw = json.loads(poses_json.read_text(encoding="utf-8"))
    out: Dict[str, dict] = {}
    for row in raw.get("frames", []):
        if "variants" in row:
            v = row["variants"].get(variant) or next(iter(row["variants"].values()), None)
            if v:
                out[row["frame"]] = v
        elif "mode" in row:
            out[row["frame"]] = row
    return out


def _load_ground_truth(
    frames: Sequence[common.FrameEntry],
    layers: Sequence[common.ReferenceLayerData],
    labels_json: Optional[Path],
    gt_mode: str = "baseline_framepx",
    poses_json: Optional[Path] = None,
    poses_variant: str = "baseline_framepx",
) -> Dict[str, common.RegistrationOutcome]:
    gt_map: Dict[str, common.RegistrationOutcome] = {}
    labels_raw: dict = {}
    if labels_json is not None:
        labels_raw = json.loads(labels_json.read_text(encoding="utf-8"))
    poses_raw: Dict[str, dict] = _load_poses_from_json(poses_json, poses_variant) if poses_json is not None else {}

    def lookup_entry(f: common.FrameEntry) -> Optional[dict]:
        for source in (labels_raw, poses_raw):
            if f.name in source:
                return source[f.name]
            if f.path.stem in source:
                return source[f.path.stem]
        return None

    # Lazy baseline refs only if at least one frame lacks an explicit label or precomputed pose
    need_baseline = any(lookup_entry(f) is None for f in frames)
    prefs = None
    if need_baseline:
        prefs = [common.PreparedReference(layer, upright=False, rootsift=False, matcher_kind="bf") for layer in layers]

    feat_cfg = dict(
        use_ui_mask=True, max_rows=1440, target_height=None, nfeatures=12000,
        n_octave_layers=3, contrast_threshold=0.02, upright=False, rootsift=False, bucket_grid=None,
    )
    ransac_mode = "cpp_map_units" if gt_mode == "baseline_cpp" else "frame_px_affine"

    for f in frames:
        entry = lookup_entry(f)
        if entry is not None:
            mode = entry.get("mode", "found")
            if mode != "found":
                gt_map[f.name] = common.RegistrationOutcome(mode=mode)
                continue
            if entry.get("matrix") is not None:
                mat = np.asarray(entry["matrix"], dtype=np.float64)
            else:
                s = float(entry["scale"])
                x, y = float(entry["x"]), float(entry["y"])
                mat = np.array([[s, 0.0, f.width * 0.5 - s * x], [0.0, s, f.height * 0.5 - s * y]], dtype=np.float64)
            gt_map[f.name] = common.RegistrationOutcome(
                mode="found",
                space=entry["space"],
                layer_id=entry.get("layer_id", ""),
                layer_name=entry.get("layer_name", ""),
                matrix=mat,
            )
        else:
            assert prefs is not None
            gt_map[f.name] = common.register_frame_against_refs(
                f, prefs, feature_cfg=feat_cfg, ransac_mode=ransac_mode, ransac_px_1440=3.0
            )
    return gt_map


def _hough_pose_matches_gt(cand: dict, gt: common.RegistrationOutcome, frame_w: int, frame_h: int) -> bool:
    if gt.mode != "found" or gt.matrix is None:
        return False
    if cand["space"] != gt.space:
        return False
    inv = common.cv2.invertAffineTransform(gt.matrix)
    center = np.array([[frame_w * 0.5, frame_h * 0.5]], dtype=np.float64)
    gt_c = center @ inv[:, :2].T + inv[:, 2]
    gt_xc, gt_yc = float(gt_c[0, 0]), float(gt_c[0, 1])
    gt_scale = math.hypot(float(gt.matrix[0, 0]), float(gt.matrix[1, 0]))
    gt_scale_1440 = gt_scale / (frame_h / 1440.0)
    view_w_units = frame_w / max(gt_scale, 1e-6)
    dist = math.hypot(cand["xc"] - gt_xc, cand["yc"] - gt_yc)
    scale_ratio = cand["scale_1440"] / max(gt_scale_1440, 1e-6)
    return dist <= 0.75 * view_w_units and 0.5 <= scale_ratio <= 2.0


def evaluate_h2(
    frames: Sequence[common.FrameEntry],
    layers: Sequence[common.ReferenceLayerData],
    *,
    nlist: int = 256,
    nprobe: int = 12,
    topk: int = 4,
    use_pq: bool = False,
    upright: bool = True,
    ransac_px_1440: float = 3.0,
    labels_json: Optional[Path] = None,
    gt_mode: str = "baseline_framepx",
    poses_json: Optional[Path] = None,
    poses_variant: str = "baseline_framepx",
) -> dict:
    _require_np()
    common.require_cv_numpy()
    index = GlobalHoughIndex(layers, upright=upright, nlist=nlist, use_pq=use_pq)
    gt_map = _load_ground_truth(
        frames, layers, labels_json, gt_mode=gt_mode, poses_json=poses_json, poses_variant=poses_variant
    )

    rows: List[dict] = []
    gt_found_total = 0
    hough_top1 = 0
    hough_top5 = 0
    verified_top1 = 0
    verified_top5 = 0
    false_positives = 0
    true_positives = 0

    for frame in frames:
        gt = gt_map[frame.name]
        res = index.query_frame(
            frame, topk=topk, nprobe=nprobe, top_candidates=5, ransac_px_1440=ransac_px_1440
        )
        out: common.RegistrationOutcome = res["outcome"]
        h_cands = res["hough_candidates"]
        v_cands = res["verified_candidates"]

        h_rank = None
        v_rank = None
        pose_ok = False
        is_fp = False

        if gt.mode == "found":
            gt_found_total += 1
            for c in h_cands:
                if _hough_pose_matches_gt(c, gt, frame.width, frame.height):
                    h_rank = int(c["rank"])
                    break
            if h_rank is not None:
                hough_top5 += 1
                if h_rank == 1:
                    hough_top1 += 1
            for idx_v, vc in enumerate(v_cands, 1):
                if common.equivalent_bigmap_geometry(vc, gt, frame.width, frame.height):
                    v_rank = idx_v
                    break
            if v_rank is not None:
                verified_top5 += 1
                if v_rank == 1:
                    verified_top1 += 1

        if out.mode == "found":
            if gt.mode == "found" and common.equivalent_bigmap_geometry(out, gt, frame.width, frame.height):
                pose_ok = True
                true_positives += 1
            else:
                is_fp = True
                false_positives += 1

        rows.append(
            {
                "frame": frame.name,
                "gt_mode": gt.mode,
                "gt_space": gt.space,
                "gt_layer_id": gt.layer_id,
                "hough_gt_rank": h_rank,
                "verified_gt_rank": v_rank,
                "predicted_mode": out.mode,
                "predicted_space": out.space,
                "predicted_layer_id": out.layer_id,
                "inliers": out.inliers,
                "matches": out.matches,
                "error_px": round(float(out.error_px), 4),
                "support": round(float(out.support), 4),
                "score": round(float(out.score), 3),
                "pose_correct": pose_ok,
                "false_positive": is_fp,
                "hough_margin_best_second": res["hough_margin"],
                "geom_margin_best_second": res["geom_margin"],
                "hough_top5": [
                    {
                        "rank": c["rank"],
                        "space": c["space"],
                        "layer_id": c["layer_id"],
                        "votes": round(c["votes"], 3),
                        "scale_1440": round(c["scale_1440"], 4),
                    }
                    for c in h_cands
                ],
                "timings_ms": {k: round(float(v), 3) for k, v in res["timings_ms"].items()},
            }
        )

    mem = index.memory_breakdown_bytes()
    h_margins = [r["hough_margin_best_second"] for r in rows if r["hough_margin_best_second"] is not None]
    g_margins = [r["geom_margin_best_second"] for r in rows if r["geom_margin_best_second"] is not None]

    def med(key: str) -> Optional[float]:
        vals = [r["timings_ms"].get(key, 0.0) for r in rows]
        return float(statistics.median(vals)) if vals else None

    return {
        "hypothesis": "H2_global_index",
        "config": {
            "backend": index.backend,
            "upright": upright,
            "pca_dim": index.pca_dim,
            "quantization": "pq16x8" if use_pq else "int8",
            "nlist": index.nlist,
            "nprobe": nprobe,
            "topk": topk,
            "ransac_px_1440": ransac_px_1440,
            "gt_mode": gt_mode,
            "labels_json": str(labels_json) if labels_json else None,
            "poses_json": str(poses_json) if poses_json else None,
            "poses_variant": poses_variant if poses_json else None,
        },
        "index_stats": {
            "layers": len(layers),
            "descriptors": index.num_descriptors,
            "build_timings_ms": {k: round(v, 2) for k, v in index.build_timings_ms.items()},
            "memory_bytes": mem,
            "total_index_mb": round(mem["total_index_bytes"] / (1024.0 * 1024.0), 3),
            "baseline_float32_mb": round(mem["baseline_float32_desc_bytes"] / (1024.0 * 1024.0), 3),
        },
        "summary": {
            "frames_total": len(rows),
            "gt_found_total": gt_found_total,
            "hough_recall_at_1": (hough_top1 / gt_found_total) if gt_found_total else None,
            "hough_recall_at_5": (hough_top5 / gt_found_total) if gt_found_total else None,
            "verified_recall_at_1": (verified_top1 / gt_found_total) if gt_found_total else None,
            "verified_recall_at_5": (verified_top5 / gt_found_total) if gt_found_total else None,
            "true_positives": true_positives,
            "false_positives": false_positives,
            "false_positive_rate": false_positives / float(len(rows)) if rows else 0.0,
            "median_hough_margin": float(statistics.median(h_margins)) if h_margins else None,
            "median_geom_margin": float(statistics.median(g_margins)) if g_margins else None,
            "median_features_ms": med("features_ms"),
            "median_ivf_search_ms": med("ivf_search_ms"),
            "median_hough_ms": med("hough_ms"),
            "median_verify_ms": med("verify_ms"),
            "median_total_ms": med("total_ms"),
        },
        "frames": rows,
    }


def format_h2_summary(report: dict) -> str:
    idx = report["index_stats"]
    s = report["summary"]
    cfg = report["config"]
    fn = lambda v, fmt=".1f": f"{v:{fmt}}" if v is not None else "-"
    lines = [
        "=== H2 Global Index (PCA-64 + int8/PQ + IVF + 1-pt Hough + top-5 3-DoF LO-RANSAC) ===",
        f"Quant={cfg['quantization']} backend={cfg['backend']} nlist={cfg['nlist']} nprobe={cfg['nprobe']} topk={cfg['topk']} upright={cfg['upright']}",
        f"Index: {idx['layers']} layers, {idx['descriptors']} descriptors | size={idx['total_index_mb']:.2f} MB (vs float32 SIFT={idx['baseline_float32_mb']:.2f} MB) | build={idx['build_timings_ms']}",
        f"Accuracy (gt_found={s['gt_found_total']}/{s['frames_total']}): Hough R@1={s['hough_recall_at_1']} R@5={s['hough_recall_at_5']} | Verified R@1={s['verified_recall_at_1']} R@5={s['verified_recall_at_5']}",
        f"False positives: {s['false_positives']}/{s['frames_total']} ({s['false_positive_rate']:.1%}) | median Hough margin={s['median_hough_margin']} | median Geom margin={s['median_geom_margin']}",
        f"Median timings (ms): feat={fn(s['median_features_ms'])} ivf={fn(s['median_ivf_search_ms'])} hough={fn(s['median_hough_ms'])} verify={fn(s['median_verify_ms'])} total={fn(s['median_total_ms'])}",
        "",
        "Per-frame breakdown:",
    ]
    for r in report["frames"]:
        t = r["timings_ms"]
        hm = f"{r['hough_margin_best_second']:.2f}" if r["hough_margin_best_second"] is not None else "-"
        gm = f"{r['geom_margin_best_second']:.2f}" if r["geom_margin_best_second"] is not None else "-"
        lines.append(
            f"  {r['frame']:28s} gt={r['gt_mode']:8s}({r['gt_space'] or '-'}) | "
            f"H-rank={str(r['hough_gt_rank']):4s} V-rank={str(r['verified_gt_rank']):4s} | "
            f"pred={r['predicted_mode']:9s} {r['predicted_space']}/{r['predicted_layer_id']} "
            f"inl={r['inliers']:3d} fp={int(r['false_positive'])} hm={hm} gm={gm} tot={t['total_ms']:.1f}ms"
        )
    return "\n".join(lines) + "\n"


def main(argv: Optional[Sequence[str]] = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--frames", nargs="+", type=Path, required=True, help="Frame PNG(s), screenshot dir, or BigMap dump dir")
    ap.add_argument("--pack", type=Path, required=True, help="Reference pack .zip or extracted directory")
    ap.add_argument("--out", type=Path, required=True, help="Output directory for JSON and summary")
    ap.add_argument("--select", action="append", default=None, help="Filter frame names/substrings/globs")
    ap.add_argument("--nlist", type=int, default=256, help="Number of coarse IVF k-means clusters")
    ap.add_argument("--nprobe", type=int, default=12, help="Number of IVF clusters to scan per query")
    ap.add_argument("--topk", type=int, default=4, help="Top-k ANN neighbors per query feature for Hough voting (3..5)")
    ap.add_argument("--pq", action="store_true", help="Use PQ16x8 encoding instead of int8")
    ap.add_argument("--no-upright", action="store_true", help="Disable upright SIFT (default upright=True)")
    ap.add_argument("--ransac-px", type=float, default=3.0, help="3-DoF LO-RANSAC threshold in 1440p frame pixels")
    ap.add_argument("--labels-json", type=Path, default=None, help="Optional ground-truth poses JSON")
    ap.add_argument("--gt-mode", choices=("baseline_framepx", "baseline_cpp"), default="baseline_framepx")
    ap.add_argument("--poses-json", type=Path, default=None, help="Optional H1 JSON output to reuse baseline poses")
    ap.add_argument("--poses-variant", default="baseline_framepx", help="Variant key in --poses-json")
    ap.add_argument("--dump-stride", type=int, default=1)
    ap.add_argument("--max-frames", type=int, default=0)
    args = ap.parse_args(argv)

    common.require_cv_numpy()
    common.cv2.setNumThreads(1)
    _, layers = common.load_reference_pack(args.pack)
    frames = common.load_frames(
        args.frames, select=args.select, dump_stride=args.dump_stride, max_frames=args.max_frames
    )
    if not frames:
        ap.error("No frames matched input paths / --select filter")

    report = evaluate_h2(
        frames,
        layers,
        nlist=args.nlist,
        nprobe=args.nprobe,
        topk=args.topk,
        use_pq=args.pq,
        upright=not args.no_upright,
        ransac_px_1440=args.ransac_px,
        labels_json=args.labels_json,
        gt_mode=args.gt_mode,
        poses_json=args.poses_json,
        poses_variant=args.poses_variant,
    )
    summary = format_h2_summary(report)
    stem = "h2_global_index_pq16x8" if args.pq else "h2_global_index"
    json_path, txt_path = common.write_json_and_summary(args.out, stem, report, summary)
    print(summary)
    print(f"Wrote {json_path} and {txt_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
