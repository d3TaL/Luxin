"""H3 offline experiment: zoom-slider knob calibration vs registered scale per coordinate space.

Detects the zoom slider ('+' / '-' buttons and track on the left ~6.5% strip using the exact
720p-normalized geometry from tracker/src/bigmap_detector.cpp and tracker/src/bigmap_templates.hpp),
localizes the slider knob inside the track to produce knobNorm in [0, 1] (0 = '-', 1 = '+'),
and fits log(scale_1440) vs knobNorm per space and globally.

Usage:
  python3 -I spike/eval_h3_zoom_knob.py --frames PATH [PATH ...] --pack PACK_OR_DIR --out OUT_DIR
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


WORK_H = 720
K_SIZE = 24
K_GAP = 160  # px at 720p between '+' and '-' centres


def _round_even(v: float) -> int:
    lo = math.floor(v)
    if v - lo == 0.5:
        return int(lo) if int(lo) % 2 == 0 else int(lo + 1)
    return int(round(v))


def detect_zoom_knob_on_gray(
    gray: Any,
    plus_tpl: Any,
    minus_tpl: Any,
    *,
    track_margin: float = 16.0,
) -> dict:
    """Detect the big-map zoom slider and estimate knobNorm in [0, 1] (0='-', 1='+')."""
    common.require_cv_numpy()
    cv2 = common.cv2
    h_in, w_in = gray.shape[:2]
    if h_in < 240 or w_in <= h_in:
        return {"detected": False, "reason": "invalid_dimensions"}

    w720 = _round_even(w_in * float(WORK_H) / float(h_in))
    g = cv2.resize(gray, (w720, WORK_H), interpolation=cv2.INTER_AREA)

    x0, x1 = 0, min(w720, 230)
    y0, y1 = 201, min(WORK_H, 518)
    roi = g[y0:y1, x0:x1]
    if roi.shape[0] <= K_GAP + K_SIZE or roi.shape[1] < K_SIZE:
        return {"detected": False, "reason": "roi_too_small"}

    yy, xx = np.mgrid[:K_SIZE, :K_SIZE]
    diamond_mask = ((np.abs(xx - 11.5) + np.abs(yy - 11.5)) <= 11).astype(np.uint8) * 255

    rp = np.nan_to_num(cv2.matchTemplate(roi, plus_tpl, cv2.TM_CCOEFF_NORMED, mask=diamond_mask), nan=-1.0, posinf=-1.0, neginf=-1.0)
    rm = np.nan_to_num(cv2.matchTemplate(roi, minus_tpl, cv2.TM_CCOEFF_NORMED, mask=diamond_mask), nan=-1.0, posinf=-1.0, neginf=-1.0)
    rm = cv2.dilate(rm, np.ones((3, 3), np.uint8))

    rows = rp.shape[0] - K_GAP
    if rows <= 0:
        return {"detected": False, "reason": "roi_gap_exceeded"}
    joint = np.minimum(rp[:rows], rm[K_GAP:K_GAP + rows])
    _, _, _, max_loc = cv2.minMaxLoc(joint)
    bx, by = int(max_loc[0]), int(max_loc[1])
    plus_score = float(rp[by, bx])
    minus_score = float(rm[by + K_GAP, bx])

    cx = bx + x0 + K_SIZE // 2
    cy_plus = by + y0 + K_SIZE // 2
    cy_minus = cy_plus + K_GAP

    xl = _round_even(cx - 4.5)
    xr = _round_even(cx + 4.5)
    top = cy_plus + 20
    bottom = cy_minus - 20
    if xl < 1 or xr + 2 >= w720 or top < 0 or bottom > WORK_H or bottom <= top:
        return {"detected": False, "reason": "track_bounds"}

    # Track contrast check matching bigmap_detector.cpp
    left_max = g[top:bottom, xl - 1:xl + 2].max(axis=1).astype(np.float32)
    right_max = g[top:bottom, xr - 1:xr + 2].max(axis=1).astype(np.float32)
    inner_track = g[top:bottom, xl + 3:xr - 2].astype(np.float32).mean(axis=1)
    track_fraction = float(np.mean(((left_max - inner_track) > 12.0) & ((right_max - inner_track) > 12.0)))
    detected = plus_score >= 0.70 and minus_score >= 0.70 and track_fraction >= 0.60
    if not detected:
        return {
            "detected": False,
            "plus_score": round(plus_score, 4),
            "minus_score": round(minus_score, 4),
            "track_fraction": round(track_fraction, 4),
            "reason": "slider_not_detected",
        }

    # Knob localization along the vertical track interior [cy_plus + margin, cy_minus - margin]
    y_start = max(0, int(round(cy_plus + track_margin)))
    y_end = min(WORK_H, int(round(cy_minus - track_margin)))
    if y_end - y_start < 12:
        return {"detected": False, "reason": "knob_span_too_short"}

    col_lo = max(0, cx - 2)
    col_hi = min(w720, cx + 3)
    profile = g[y_start:y_end, col_lo:col_hi].astype(np.float32).mean(axis=1)
    track_bg = float(np.percentile(profile, 25))
    excess = np.maximum(0.0, profile - track_bg)

    # Smooth with a compact 1D Gaussian kernel (~knob vertical extent ~11 px at 720p)
    half_k = 5
    kx = np.arange(-half_k, half_k + 1, dtype=np.float32)
    kernel = np.exp(-0.5 * (kx / 3.0) ** 2)
    kernel /= kernel.sum()
    smoothed = np.convolve(excess, kernel, mode="same")

    peak_idx = int(np.argmax(smoothed))
    delta = 0.0
    if 0 < peak_idx < len(smoothed) - 1:
        y_l, y_c, y_r = float(smoothed[peak_idx - 1]), float(smoothed[peak_idx]), float(smoothed[peak_idx + 1])
        denom = y_l - 2.0 * y_c + y_r
        if abs(denom) > 1e-6:
            delta = max(-0.5, min(0.5, 0.5 * (y_l - y_r) / denom))

    y_knob = float(y_start + peak_idx) + delta
    span = float(max(1, (y_end - 1) - y_start))
    knob_norm = float(np.clip((float(y_end - 1) - y_knob) / span, 0.0, 1.0))

    med_s = float(np.median(smoothed))
    mad_s = float(np.median(np.abs(smoothed - med_s)))
    peak_val = float(smoothed[peak_idx])
    snr = (peak_val - med_s) / max(1.0, mad_s * 1.4826)

    return {
        "detected": True,
        "plus_score": round(plus_score, 4),
        "minus_score": round(minus_score, 4),
        "track_fraction": round(track_fraction, 4),
        "cx_720": float(cx),
        "cx_frac_width": round(float(cx) / float(w720), 5),
        "cy_plus_720": float(cy_plus),
        "cy_minus_720": float(cy_minus),
        "y_knob_720": round(y_knob, 3),
        "knob_norm": round(knob_norm, 5),
        "track_bg_gray": round(track_bg, 2),
        "knob_peak_excess": round(peak_val, 2),
        "knob_snr": round(snr, 2),
    }


def _fit_log_scale_linear(knobs: Any, log_scales: Any) -> dict:
    """Fit log_scale = slope * knob + intercept and return fit quality stats."""
    n = len(knobs)
    if n < 2 or float(np.std(knobs)) < 1e-6:
        return {
            "n": n,
            "fit_valid": False,
            "reason": "insufficient_knob_variance" if n >= 2 else "too_few_samples",
        }
    slope, intercept = np.polyfit(knobs, log_scales, 1)
    pred = slope * knobs + intercept
    resid = log_scales - pred
    ss_res = float(np.sum(resid ** 2))
    ss_tot = float(np.sum((log_scales - np.mean(log_scales)) ** 2))
    r2 = 1.0 - (ss_res / ss_tot) if ss_tot > 1e-12 else 1.0
    rmse_log = math.sqrt(ss_res / n)
    rel_errs = np.exp(np.abs(resid)) - 1.0
    return {
        "n": n,
        "fit_valid": True,
        "slope": float(slope),
        "intercept": float(intercept),
        "scale_span_ratio": float(math.exp(abs(slope))),
        "r2": float(r2),
        "rmse_log": float(rmse_log),
        "median_rel_err_pct": float(np.median(rel_errs) * 100.0),
        "max_rel_err_pct": float(np.max(rel_errs) * 100.0),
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


def evaluate_h3(
    frames: Sequence[common.FrameEntry],
    layers: Optional[Sequence[common.ReferenceLayerData]],
    *,
    plus_tpl: Any,
    minus_tpl: Any,
    poses_json: Optional[Path] = None,
    poses_variant: str = "baseline_framepx",
    track_margin: float = 16.0,
    min_knob_snr: float = 2.0,
) -> dict:
    common.require_cv_numpy()
    precomputed = _load_poses_from_json(poses_json, poses_variant) if poses_json else None
    prefs = None
    if precomputed is None:
        if not layers:
            raise ValueError("Either --pack or --poses-json must be provided")
        prefs = [common.PreparedReference(layer, upright=True, rootsift=True, matcher_kind="bf") for layer in layers]
    feat_cfg = dict(
        use_ui_mask=True, max_rows=None, target_height=720, nfeatures=0,
        n_octave_layers=3, contrast_threshold=0.02, upright=True, rootsift=True,
        bucket_grid=(16, 8), max_per_cell=12,
    )

    frame_rows: List[dict] = []
    for frame in frames:
        knob = detect_zoom_knob_on_gray(frame.gray, plus_tpl, minus_tpl, track_margin=track_margin)
        if precomputed is not None and frame.name in precomputed:
            p = precomputed[frame.name]
            reg_mode = p["mode"]
            space = p.get("space", "")
            layer_id = p.get("layer_id", "")
            scale_1440 = float(p.get("scale_1440", 0.0))
        elif prefs is not None:
            out = common.register_frame_against_refs(
                frame, prefs, feature_cfg=feat_cfg, ransac_mode="frame_px_affine", ransac_px_1440=3.0
            )
            reg_mode = out.mode
            space = out.space
            layer_id = out.layer_id
            scale_1440 = float(out.scale_1440)
        else:
            reg_mode, space, layer_id, scale_1440 = "rejected", "", "", 0.0

        usable = (
            bool(knob.get("detected"))
            and float(knob.get("knob_snr", 0.0)) >= min_knob_snr
            and reg_mode == "found"
            and scale_1440 > 0.0
        )
        frame_rows.append(
            {
                "frame": frame.name,
                "width": frame.width,
                "height": frame.height,
                "knob": knob,
                "reg_mode": reg_mode,
                "space": space,
                "layer_id": layer_id,
                "scale_1440": scale_1440,
                "log_scale_1440": math.log(scale_1440) if scale_1440 > 0.0 else None,
                "usable_for_fit": usable,
            }
        )

    usable_rows = [r for r in frame_rows if r["usable_for_fit"]]
    by_space: Dict[str, List[dict]] = {}
    for r in usable_rows:
        by_space.setdefault(r["space"], []).append(r)

    per_space_fits: Dict[str, dict] = {}
    for sp, srows in sorted(by_space.items()):
        knobs = np.array([r["knob"]["knob_norm"] for r in srows], dtype=np.float64)
        logs = np.array([r["log_scale_1440"] for r in srows], dtype=np.float64)
        per_space_fits[sp] = _fit_log_scale_linear(knobs, logs)

    global_fit: dict = {"n": len(usable_rows), "fit_valid": False, "reason": "too_few_samples"}
    shared_slope_fit: Optional[dict] = None
    fits_all_spaces = None

    if len(usable_rows) >= 2:
        knobs_all = np.array([r["knob"]["knob_norm"] for r in usable_rows], dtype=np.float64)
        logs_all = np.array([r["log_scale_1440"] for r in usable_rows], dtype=np.float64)
        global_fit = _fit_log_scale_linear(knobs_all, logs_all)

        if len(by_space) >= 2:
            num = 0.0
            den = 0.0
            for srows in by_space.values():
                ks = np.array([r["knob"]["knob_norm"] for r in srows], dtype=np.float64)
                ls = np.array([r["log_scale_1440"] for r in srows], dtype=np.float64)
                dk = ks - np.mean(ks)
                dl = ls - np.mean(ls)
                num += float(np.sum(dk * dl))
                den += float(np.sum(dk ** 2))
            if den > 1e-12:
                a_shared = num / den
                intercepts = {}
                resids = []
                for sp, srows in sorted(by_space.items()):
                    ks = np.array([r["knob"]["knob_norm"] for r in srows], dtype=np.float64)
                    ls = np.array([r["log_scale_1440"] for r in srows], dtype=np.float64)
                    b_s = float(np.mean(ls) - a_shared * np.mean(ks))
                    intercepts[sp] = b_s
                    resids.append(ls - (a_shared * ks + b_s))
                all_res = np.concatenate(resids)
                rel_errs = np.exp(np.abs(all_res)) - 1.0
                shared_slope_fit = {
                    "shared_slope": float(a_shared),
                    "space_intercepts": intercepts,
                    "rmse_log": float(math.sqrt(np.mean(all_res ** 2))),
                    "max_rel_err_pct": float(np.max(rel_errs) * 100.0),
                }

        if global_fit.get("fit_valid"):
            fits_all_spaces = (
                global_fit["r2"] >= 0.90 and global_fit["max_rel_err_pct"] <= 15.0
            )

    return {
        "hypothesis": "H3_zoom_knob_calibration",
        "config": {
            "track_margin_720": track_margin,
            "min_knob_snr": min_knob_snr,
            "poses_source": str(poses_json) if poses_json else "inline_register",
        },
        "summary": {
            "frames_total": len(frame_rows),
            "slider_detected": sum(1 for r in frame_rows if r["knob"].get("detected")),
            "usable_for_fit": len(usable_rows),
            "spaces": sorted(by_space.keys()),
            "global_fit": global_fit,
            "shared_slope_per_space_intercept_fit": shared_slope_fit,
            "per_space_fits": per_space_fits,
            "one_calibration_fits_all_spaces": fits_all_spaces,
        },
        "frames": frame_rows,
    }


def format_h3_summary(report: dict) -> str:
    s = report["summary"]
    lines = [
        "=== H3 Zoom-Knob Calibration Summary ===",
        f"Frames: {s['frames_total']} | slider detected: {s['slider_detected']} | usable (slider+registered): {s['usable_for_fit']} | spaces: {s['spaces']}",
        f"One calibration fits all spaces: {s['one_calibration_fits_all_spaces']}",
    ]
    gf = s["global_fit"]
    if gf.get("fit_valid"):
        lines.append(
            f"Global fit: log(scale_1440) = {gf['slope']:.4f} * knobNorm + {gf['intercept']:.4f} | "
            f"R2={gf['r2']:.4f} rmse_log={gf['rmse_log']:.4f} med_err={gf['median_rel_err_pct']:.2f}% max_err={gf['max_rel_err_pct']:.2f}%"
        )
    else:
        lines.append(f"Global fit: not valid ({gf.get('reason')})")

    ssf = s.get("shared_slope_per_space_intercept_fit")
    if ssf:
        lines.append(
            f"Shared-slope fit: slope={ssf['shared_slope']:.4f} rmse_log={ssf['rmse_log']:.4f} max_err={ssf['max_rel_err_pct']:.2f}% intercepts={ssf['space_intercepts']}"
        )

    lines.append("Per-space fits:")
    for sp, fit in s["per_space_fits"].items():
        if fit.get("fit_valid"):
            lines.append(
                f"  - {sp:12s}: n={fit['n']} slope={fit['slope']:.4f} intercept={fit['intercept']:.4f} "
                f"R2={fit['r2']:.4f} med_err={fit['median_rel_err_pct']:.2f}% max_err={fit['max_rel_err_pct']:.2f}%"
            )
        else:
            lines.append(f"  - {sp:12s}: n={fit['n']} fit_invalid ({fit.get('reason')})")

    lines.append("")
    lines.append("Per-frame readings:")
    for r in report["frames"]:
        k = r["knob"]
        kn = f"{k['knob_norm']:.4f}" if k.get("detected") else "-"
        snr = f"{k.get('knob_snr', 0.0):.1f}" if k.get("detected") else "-"
        lines.append(
            f"  {r['frame']:28s} det={int(bool(k.get('detected')))} knob={kn:7s} snr={snr:5s} | "
            f"reg={r['reg_mode']:8s} {r['space'] or '-':10s} scale_1440={r['scale_1440']:.4f}"
        )
    return "\n".join(lines) + "\n"


def main(argv: Optional[Sequence[str]] = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--frames", nargs="+", type=Path, required=True, help="Frame PNG(s), screenshot dir, or BigMap dump dir")
    ap.add_argument("--pack", type=Path, default=None, help="Reference pack .zip or directory (optional if --poses-json passed)")
    ap.add_argument("--out", type=Path, required=True, help="Output directory for JSON and summary")
    ap.add_argument("--select", action="append", default=None, help="Filter frame names/substrings/globs")
    ap.add_argument("--poses-json", type=Path, default=None, help="Optional H1 JSON output with precomputed poses")
    ap.add_argument("--poses-variant", default="baseline_framepx", help="Variant key to read from --poses-json")
    ap.add_argument("--template-from", type=Path, default=None, help="Optional screenshot to cut +/- templates (defaults to tracker/src/bigmap_templates.hpp)")
    ap.add_argument("--track-margin", type=float, default=16.0, help="Margin from + / - button centers at 720p")
    ap.add_argument("--min-knob-snr", type=float, default=2.0, help="Minimum knob SNR to include in regression")
    ap.add_argument("--dump-stride", type=int, default=1)
    ap.add_argument("--max-frames", type=int, default=0)
    args = ap.parse_args(argv)

    common.require_cv_numpy()
    common.cv2.setNumThreads(1)
    if args.pack is None and args.poses_json is None:
        ap.error("Provide --pack or --poses-json")

    if args.template_from is not None:
        import bigmap_detect
        tpl_img = common.cv2.imread(str(args.template_from))
        if tpl_img is None:
            ap.error(f"Cannot read --template-from: {args.template_from}")
        plus_tpl, minus_tpl = bigmap_detect.cut_templates(tpl_img)
    else:
        plus_tpl, minus_tpl = common.parse_bigmap_templates_hpp()

    layers = common.load_reference_pack(args.pack)[1] if args.pack is not None else None
    frames = common.load_frames(
        args.frames, select=args.select, dump_stride=args.dump_stride, max_frames=args.max_frames
    )
    if not frames:
        ap.error("No frames matched input paths / --select filter")

    report = evaluate_h3(
        frames,
        layers,
        plus_tpl=plus_tpl,
        minus_tpl=minus_tpl,
        poses_json=args.poses_json,
        poses_variant=args.poses_variant,
        track_margin=args.track_margin,
        min_knob_snr=args.min_knob_snr,
    )
    summary = format_h3_summary(report)
    json_path, txt_path = common.write_json_and_summary(args.out, "h3_zoom_knob", report, summary)
    print(summary)
    print(f"Wrote {json_path} and {txt_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
