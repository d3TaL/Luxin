"""H4 offline experiment: Kongying-tiles vs in-game rendering style gap analysis.

For registered frames, warps the matched reference layer into frame space and computes:
  - Per-region (grid) and global intensity NCC & Sobel gradient-NCC
  - Intensity histogram statistics (quantiles, gain/bias linear fit, histogram intersection, 1D EMD)
  - SIFT L2 and RootSIFT descriptor distance distributions for geometric inliers vs outliers (plus ROC-AUC)

Usage:
  python3 spike/eval_h4_style_gap.py --frames PATH [PATH ...] --pack PACK_OR_DIR --out OUT_DIR
      [--select 183953,184124,185915] [--poses-json out/h1_query_quality.json]
"""
from __future__ import annotations

import argparse
import json
import math
from pathlib import Path
import statistics
import sys
from typing import Any, Dict, List, Optional, Sequence, Tuple

try:
    import numpy as np
except ImportError:  # pragma: no cover
    np = None  # type: ignore

sys.path.insert(0, str(Path(__file__).resolve().parent))
import bigmap_vnext_common as common  # noqa: E402


def _median(vals: Sequence[Optional[float]]) -> Optional[float]:
    clean = [float(v) for v in vals if v is not None]
    return float(statistics.median(clean)) if clean else None


def ncc_1d(a: Any, b: Any, min_std: float = 1e-3) -> Optional[float]:
    if len(a) < 16:
        return None
    fa = np.asarray(a, dtype=np.float64)
    fb = np.asarray(b, dtype=np.float64)
    fa = fa - fa.mean()
    fb = fb - fb.mean()
    sa = math.sqrt(float(np.dot(fa, fa)))
    sb = math.sqrt(float(np.dot(fb, fb)))
    if sa < min_std * math.sqrt(len(fa)) or sb < min_std * math.sqrt(len(fb)):
        return None
    return float(np.clip(np.dot(fa, fb) / (sa * sb), -1.0, 1.0))


def gradient_magnitude(gray: Any) -> Any:
    common.require_cv_numpy()
    cv2 = common.cv2
    gx = cv2.Sobel(gray, cv2.CV_32F, 1, 0, ksize=3)
    gy = cv2.Sobel(gray, cv2.CV_32F, 0, 1, ksize=3)
    return cv2.magnitude(gx, gy)


def histogram_stats(frame_vals: Any, ref_vals: Any) -> dict:
    """Compute intensity quantile summary, linear gain/bias fit, histogram intersection, and 1D EMD."""
    f = np.asarray(frame_vals, dtype=np.float64)
    r = np.asarray(ref_vals, dtype=np.float64)
    f_q = np.percentile(f, [5, 25, 50, 75, 95])
    r_q = np.percentile(r, [5, 25, 50, 75, 95])

    # Linear fit f ~= gain * r + bias
    A = np.column_stack((r, np.ones_like(r)))
    coef, _, _, _ = np.linalg.lstsq(A, f, rcond=None)
    gain, bias = float(coef[0]), float(coef[1])
    resid = f - (gain * r + bias)

    hf, _ = np.histogram(f, bins=256, range=(0, 256))
    hr, _ = np.histogram(r, bins=256, range=(0, 256))
    pf = hf.astype(np.float64) / max(1, int(hf.sum()))
    pr = hr.astype(np.float64) / max(1, int(hr.sum()))
    hist_intersection = float(np.minimum(pf, pr).sum())
    emd_gray = float(np.abs(np.cumsum(pf) - np.cumsum(pr)).sum())

    return {
        "pixels": int(len(f)),
        "frame": {
            "mean": float(f.mean()), "std": float(f.std()),
            "p05": float(f_q[0]), "p25": float(f_q[1]), "p50": float(f_q[2]), "p75": float(f_q[3]), "p95": float(f_q[4]),
        },
        "warped_ref": {
            "mean": float(r.mean()), "std": float(r.std()),
            "p05": float(r_q[0]), "p25": float(r_q[1]), "p50": float(r_q[2]), "p75": float(r_q[3]), "p95": float(r_q[4]),
        },
        "linear_fit": {
            "gain": gain,
            "bias": bias,
            "residual_rmse": float(math.sqrt(np.mean(resid ** 2))),
            "residual_mae": float(np.mean(np.abs(resid))),
        },
        "hist_intersection": hist_intersection,
        "wasserstein_1d_gray": emd_gray,
    }


def distance_distribution(inlier_dists: Sequence[float], outlier_dists: Sequence[float]) -> dict:
    def summarize(vals: Sequence[float]) -> dict:
        if not vals:
            return {"count": 0}
        arr = np.asarray(vals, dtype=np.float64)
        qs = np.percentile(arr, [10, 25, 50, 75, 90])
        return {
            "count": int(len(arr)),
            "mean": float(arr.mean()),
            "std": float(arr.std()),
            "p10": float(qs[0]),
            "p25": float(qs[1]),
            "p50": float(qs[2]),
            "p75": float(qs[3]),
            "p90": float(qs[4]),
        }

    auc_inlier_lt_outlier = None
    if inlier_dists and outlier_dists:
        inl = np.sort(np.asarray(inlier_dists, dtype=np.float64))
        out = np.asarray(outlier_dists, dtype=np.float64)
        lt = np.searchsorted(inl, out, side="right")  # wait: P(inl < out)
        # For each outlier o, count inliers strictly < o plus 0.5 * equal
        strict_lt = np.searchsorted(inl, out, side="left")
        le = np.searchsorted(inl, out, side="right")
        auc_inlier_lt_outlier = float(np.mean((strict_lt + 0.5 * (le - strict_lt)) / float(len(inl))))

    return {
        "inliers": summarize(inlier_dists),
        "outliers": summarize(outlier_dists),
        "auc_inlier_smaller": auc_inlier_lt_outlier,
    }


def _load_poses_json(poses_json: Path, variant: str = "baseline_framepx") -> Dict[str, dict]:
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


def _world_to_f2r(world_to_frame: Any, ref: common.ReferenceLayerData) -> Any:
    """Convert Kongying world->frame 2x3 matrix back to original frame px -> ref px."""
    common.require_cv_numpy()
    cv2 = common.cv2
    r2f = np.asarray(world_to_frame, dtype=np.float64).copy()
    upp = ref.units_per_px
    ox, oy = ref.origin_x, ref.origin_y
    r2f[:, 2] = world_to_frame[:, 2] + world_to_frame[:, 0] * ox + world_to_frame[:, 1] * oy
    r2f[:, 0] = world_to_frame[:, 0] * upp
    r2f[:, 1] = world_to_frame[:, 1] * upp
    return cv2.invertAffineTransform(r2f)


def evaluate_h4(
    frames: Sequence[common.FrameEntry],
    layers: Sequence[common.ReferenceLayerData],
    *,
    poses_json: Optional[Path] = None,
    poses_variant: str = "baseline_framepx",
    work_height: int = 720,
    grid_cols: int = 8,
    grid_rows: int = 4,
    ransac_px_1440: float = 3.0,
) -> dict:
    common.require_cv_numpy()
    cv2 = common.cv2
    layer_by_key = {(l.space, l.id): l for l in layers}
    layer_by_name = {(l.space, l.name): l for l in layers}
    precomputed = _load_poses_json(poses_json, poses_variant) if poses_json else None
    pref_cache: Dict[int, common.PreparedReference] = {}

    def get_pref(layer: common.ReferenceLayerData) -> common.PreparedReference:
        pref = pref_cache.get(id(layer))
        if pref is None:
            pref = common.PreparedReference(layer, upright=False, rootsift=False, matcher_kind="bf")
            pref_cache[id(layer)] = pref
        return pref

    def get_all_prefs() -> List[common.PreparedReference]:
        return [get_pref(l) for l in layers]

    feat_cfg = dict(
        use_ui_mask=True, max_rows=1440, target_height=None, nfeatures=12000,
        n_octave_layers=3, contrast_threshold=0.02, upright=False, rootsift=False, bucket_grid=None,
    )

    all_sift_inl: List[float] = []
    all_sift_out: List[float] = []
    all_root_inl: List[float] = []
    all_root_out: List[float] = []
    frame_rows: List[dict] = []

    for frame in frames:
        matched_layer: Optional[common.ReferenceLayerData] = None
        f2r: Optional[Any] = None
        reg_mode = "rejected"

        if precomputed is not None and frame.name in precomputed:
            p = precomputed[frame.name]
            reg_mode = p["mode"]
            if reg_mode == "found":
                matched_layer = layer_by_key.get((p["space"], p["layer_id"])) or layer_by_name.get((p["space"], p["layer_name"]))
                if matched_layer is not None and p.get("matrix") is not None:
                    f2r = _world_to_f2r(np.asarray(p["matrix"], dtype=np.float64), matched_layer)
        else:
            out = common.register_frame_against_refs(
                frame, get_all_prefs(), feature_cfg=feat_cfg, ransac_mode="frame_px_affine", ransac_px_1440=ransac_px_1440
            )
            reg_mode = out.mode
            if out.mode == "found":
                matched_layer = (
                    layer_by_key.get((out.space, out.layer_id))
                    or layer_by_name.get((out.space, out.layer_name))
                    or (layers[out.layer_index] if 0 <= out.layer_index < len(layers) else None)
                )
                f2r = out.frame_to_ref

        if reg_mode != "found" or matched_layer is None or f2r is None:
            frame_rows.append({"frame": frame.name, "mode": reg_mode, "analyzed": False})
            continue

        # Warp reference & context mask into work-resolution frame
        if work_height > 0 and frame.height > work_height:
            scale_w = work_height / float(frame.height)
            ww = max(1, int(round(frame.width * scale_w)))
            wh = work_height
            f_work = cv2.resize(frame.gray, (ww, wh), interpolation=cv2.INTER_AREA)
        else:
            ww, wh = frame.width, frame.height
            f_work = frame.gray

        M_work_to_ref = f2r.copy()
        M_work_to_ref[:, 0] *= frame.width / float(ww)
        M_work_to_ref[:, 1] *= frame.height / float(wh)

        warped_ref = cv2.warpAffine(
            matched_layer.gray, M_work_to_ref, (ww, wh), flags=cv2.INTER_LINEAR | cv2.WARP_INVERSE_MAP
        )
        warped_ctx = cv2.warpAffine(
            matched_layer.context_mask, M_work_to_ref, (ww, wh), flags=cv2.INTER_NEAREST | cv2.WARP_INVERSE_MAP
        )
        ui_work = common.bigmap_geometry_mask(ww, wh)
        valid = (warped_ctx > 127) & (ui_work > 0)
        valid_count = int(np.count_nonzero(valid))
        if valid_count < 256:
            frame_rows.append({"frame": frame.name, "mode": reg_mode, "analyzed": False, "reason": "too_few_valid_pixels"})
            continue

        grad_f = gradient_magnitude(f_work)
        grad_r = gradient_magnitude(warped_ref)

        global_ncc = ncc_1d(f_work[valid], warped_ref[valid])
        global_grad_ncc = ncc_1d(grad_f[valid], grad_r[valid])
        hstats = histogram_stats(f_work[valid], warped_ref[valid])

        xs = np.linspace(0, ww, grid_cols + 1, dtype=int)
        ys = np.linspace(0, wh, grid_rows + 1, dtype=int)
        cell_nccs: List[float] = []
        cell_gnccs: List[float] = []
        cell_rows: List[dict] = []
        for gy in range(grid_rows):
            for gx in range(grid_cols):
                y0, y1 = int(ys[gy]), int(ys[gy + 1])
                x0, x1 = int(xs[gx]), int(xs[gx + 1])
                cell_v = valid[y0:y1, x0:x1]
                nv = int(np.count_nonzero(cell_v))
                if nv < max(64, int(0.20 * cell_v.size)):
                    continue
                cn = ncc_1d(f_work[y0:y1, x0:x1][cell_v], warped_ref[y0:y1, x0:x1][cell_v])
                cgn = ncc_1d(grad_f[y0:y1, x0:x1][cell_v], grad_r[y0:y1, x0:x1][cell_v])
                if cn is not None:
                    cell_nccs.append(cn)
                if cgn is not None:
                    cell_gnccs.append(cgn)
                cell_rows.append({"gx": gx, "gy": gy, "pixels": nv, "ncc": cn, "grad_ncc": cgn})

        # Descriptor distance distribution of inliers vs outliers against matched reference
        pref = get_pref(matched_layer)
        q_feats = common.extract_sift_features(frame.gray, **feat_cfg)
        pairs = pref.knn_match(q_feats.descriptors)
        unique = common.deduplicate_ratio_matches(pairs, q_feats.points, pref.points, matched_layer.units_per_px, ratio=0.8)

        sift_inl: List[float] = []
        sift_out: List[float] = []
        root_inl: List[float] = []
        root_out: List[float] = []
        if unique:
            thresh_px = ransac_px_1440 * (frame.height / 1440.0)
            q_root = common.to_rootsift(q_feats.descriptors)
            r_root = common.to_rootsift(pref.descriptors)
            m00, m10 = float(f2r[0, 0]), float(f2r[1, 0])
            size_f2r = math.hypot(m00, m10)
            for m in unique:
                qp = q_feats.points[m.queryIdx]
                rp = pref.points[m.trainIdx]
                px = f2r[0, 0] * qp[0] + f2r[0, 1] * qp[1] + f2r[0, 2]
                py = f2r[1, 0] * qp[0] + f2r[1, 1] * qp[1] + f2r[1, 2]
                geom_err = math.hypot(px - float(rp[0]), py - float(rp[1])) / max(size_f2r, 1e-6)
                d_sift = float(m.distance)
                d_root = float(np.linalg.norm(q_root[m.queryIdx] - r_root[m.trainIdx]))
                if geom_err <= thresh_px:
                    sift_inl.append(d_sift)
                    root_inl.append(d_root)
                else:
                    sift_out.append(d_sift)
                    root_out.append(d_root)

        all_sift_inl.extend(sift_inl)
        all_sift_out.extend(sift_out)
        all_root_inl.extend(root_inl)
        all_root_out.extend(root_out)

        frame_rows.append(
            {
                "frame": frame.name,
                "mode": reg_mode,
                "analyzed": True,
                "space": matched_layer.space,
                "layer_id": matched_layer.id,
                "global_ncc": global_ncc,
                "global_grad_ncc": global_grad_ncc,
                "cell_ncc_median": float(statistics.median(cell_nccs)) if cell_nccs else None,
                "cell_grad_ncc_median": float(statistics.median(cell_gnccs)) if cell_gnccs else None,
                "cell_ncc_p10": float(np.percentile(cell_nccs, 10)) if cell_nccs else None,
                "cell_grad_ncc_p10": float(np.percentile(cell_gnccs, 10)) if cell_gnccs else None,
                "cells_evaluated": len(cell_rows),
                "histogram": hstats,
                "descriptor_distances": {
                    "sift_l2": distance_distribution(sift_inl, sift_out),
                    "rootsift_l2": distance_distribution(root_inl, root_out),
                },
            }
        )

    analyzed = [r for r in frame_rows if r.get("analyzed")]
    return {
        "hypothesis": "H4_style_gap",
        "config": {
            "work_height": work_height,
            "grid": f"{grid_cols}x{grid_rows}",
            "ransac_px_1440": ransac_px_1440,
            "poses_source": str(poses_json) if poses_json else "inline_register",
        },
        "summary": {
            "frames_total": len(frame_rows),
            "frames_analyzed": len(analyzed),
            "median_global_ncc": _median([r["global_ncc"] for r in analyzed]),
            "median_global_grad_ncc": _median([r["global_grad_ncc"] for r in analyzed]),
            "median_cell_ncc": _median([r["cell_ncc_median"] for r in analyzed]),
            "median_cell_grad_ncc": _median([r["cell_grad_ncc_median"] for r in analyzed]),
            "median_gain": _median([r["histogram"]["linear_fit"]["gain"] for r in analyzed]),
            "median_bias": _median([r["histogram"]["linear_fit"]["bias"] for r in analyzed]),
            "median_hist_intersection": _median([r["histogram"]["hist_intersection"] for r in analyzed]),
            "median_wasserstein_gray": _median([r["histogram"]["wasserstein_1d_gray"] for r in analyzed]),
            "pooled_descriptor_distances": {
                "sift_l2": distance_distribution(all_sift_inl, all_sift_out),
                "rootsift_l2": distance_distribution(all_root_inl, all_root_out),
            },
        },
        "frames": frame_rows,
    }


def format_h4_summary(report: dict) -> str:
    s = report["summary"]
    pdd = s["pooled_descriptor_distances"]
    lines = [
        "=== H4 Kongying vs In-Game Style Gap Summary ===",
        f"Frames analyzed: {s['frames_analyzed']}/{s['frames_total']}",
        f"Intensity NCC: global_med={s['median_global_ncc']} cell_med={s['median_cell_ncc']} | Grad-NCC: global_med={s['median_global_grad_ncc']} cell_med={s['median_cell_grad_ncc']}",
        f"Histogram/tone: median gain={s['median_gain']} bias={s['median_bias']} | hist_intersection={s['median_hist_intersection']} | EMD_gray={s['median_wasserstein_gray']}",
        f"SIFT L2 distances   : inliers={pdd['sift_l2']['inliers']} | outliers={pdd['sift_l2']['outliers']} | AUC={pdd['sift_l2']['auc_inlier_smaller']}",
        f"RootSIFT distances  : inliers={pdd['rootsift_l2']['inliers']} | outliers={pdd['rootsift_l2']['outliers']} | AUC={pdd['rootsift_l2']['auc_inlier_smaller']}",
        "",
        "Per-frame breakdown:",
    ]
    for r in report["frames"]:
        if not r.get("analyzed"):
            lines.append(f"  {r['frame']:28s} skipped ({r['mode']}, {r.get('reason', '-')})")
            continue
        lf = r["histogram"]["linear_fit"]
        rs = r["descriptor_distances"]["rootsift_l2"]
        inl_m = rs["inliers"].get("p50")
        out_m = rs["outliers"].get("p50")
        fn = lambda v, fmt=".3f": f"{v:{fmt}}" if v is not None else "-"
        lines.append(
            f"  {r['frame']:28s} {r['space']}/{r['layer_id']:14s} "
            f"NCC={fn(r['global_ncc'])} (cell={fn(r['cell_ncc_median'])}) "
            f"GradNCC={fn(r['global_grad_ncc'])} (cell={fn(r['cell_grad_ncc_median'])}) "
            f"gain={lf['gain']:.2f} bias={lf['bias']:+.1f} EMD={r['histogram']['wasserstein_1d_gray']:.1f} "
            f"root_p50(in/out)={fn(inl_m)}/{fn(out_m)}"
        )
    return "\n".join(lines) + "\n"


def main(argv: Optional[Sequence[str]] = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--frames", nargs="+", type=Path, required=True, help="Frame PNG(s), screenshot dir, or BigMap dump dir")
    ap.add_argument("--pack", type=Path, required=True, help="Reference pack .zip or extracted directory")
    ap.add_argument("--out", type=Path, required=True, help="Output directory for JSON and summary")
    ap.add_argument("--select", action="append", default=None, help="Filter frame names/substrings/globs")
    ap.add_argument("--poses-json", type=Path, default=None, help="Optional H1 JSON output with precomputed poses")
    ap.add_argument("--poses-variant", default="baseline_framepx", help="Variant key in --poses-json")
    ap.add_argument("--work-height", type=int, default=720, help="Work resolution height for warp/NCC (0 = original)")
    ap.add_argument("--grid", default="8x4", help="Per-region NCC grid COLSxROWS (default 8x4)")
    ap.add_argument("--ransac-px", type=float, default=3.0, help="Inlier threshold in 1440p frame pixels")
    ap.add_argument("--dump-stride", type=int, default=1)
    ap.add_argument("--max-frames", type=int, default=0)
    args = ap.parse_args(argv)

    common.require_cv_numpy()
    common.cv2.setNumThreads(1)
    gx, gy = (int(v) for v in args.grid.lower().split("x", 1))
    _, layers = common.load_reference_pack(args.pack)
    frames = common.load_frames(
        args.frames, select=args.select, dump_stride=args.dump_stride, max_frames=args.max_frames
    )
    if not frames:
        ap.error("No frames matched input paths / --select filter")

    report = evaluate_h4(
        frames,
        layers,
        poses_json=args.poses_json,
        poses_variant=args.poses_variant,
        work_height=args.work_height,
        grid_cols=gx,
        grid_rows=gy,
        ransac_px_1440=args.ransac_px,
    )
    summary = format_h4_summary(report)
    json_path, txt_path = common.write_json_and_summary(args.out, "h4_style_gap", report, summary)
    print(summary)
    print(f"Wrote {json_path} and {txt_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
