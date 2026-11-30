"""H1 offline experiment: query feature quality & frame-pixel RANSAC on real frames/dumps.

Compares:
  - baseline_cpp     : 1440-row gray, SIFT(12000,3,0.02) (OpenCV upsamples x2), UI mask, RANSAC 3.0/upp ref px
  - baseline_framepx : same baseline features, RANSAC threshold in FRAME pixels (3.0 * h/1440)
  - candidate_720    : 1560x720 input, upright SIFT (angle=0 + dedupe), spatial bucket 16x8 (<=12/cell) before compute, RootSIFT, frame-px RANSAC
  - candidate_oct0   : half-res 780x360 input to emulate firstOctave=0 on 1560x720 (stock OpenCV SIFT has no public firstOctave parameter and always upsamples x2 internally), upright, bucket 16x8, RootSIFT, frame-px RANSAC

Note on stock OpenCV SIFT:
  `cv2.SIFT_create()` hardcodes `firstOctave = -1` (2x upsampling) and exposes no `firstOctave` parameter.
  Feeding half-resolution (height=360 -> 780x360) causes OpenCV's internal x2 octave-(-1) pyramid base to be
  1560x720, emulating `firstOctave = 0` at 720p without modifying OpenCV.

Usage:
  python3 -I spike/eval_h1_query_quality.py --frames PATH [PATH ...] --pack PACK_OR_DIR --out OUT_DIR
      [--select 183953,184124,185915] [--matcher bf|flann] [--ransac-px 3.0]
"""
from __future__ import annotations

import argparse
from dataclasses import dataclass
from pathlib import Path
import statistics
import sys
import time
from typing import Any, Dict, List, Optional, Sequence, Tuple

sys.path.insert(0, str(Path(__file__).resolve().parent))
import bigmap_vnext_common as common  # noqa: E402


@dataclass(frozen=True)
class H1VariantSpec:
    name: str
    description: str
    feature_cfg: dict
    ref_upright: bool
    ref_rootsift: bool
    ransac_mode: str


DEFAULT_VARIANTS: Tuple[str, ...] = (
    "baseline_cpp",
    "baseline_framepx",
    "candidate_720",
    "candidate_oct0",
)


def build_variant_specs(
    max_per_cell: int = 12,
    grid_cols: int = 16,
    grid_rows: int = 8,
    candidate_ransac: str = "frame_px_affine",
) -> Dict[str, H1VariantSpec]:
    return {
        "baseline_cpp": H1VariantSpec(
            name="baseline_cpp",
            description="Current C++ registerBigMap: <=1440 rows, SIFT(12000,3,0.02), RANSAC 3.0/upp ref px",
            feature_cfg=dict(
                use_ui_mask=True,
                max_rows=1440,
                target_height=None,
                nfeatures=12000,
                n_octave_layers=3,
                contrast_threshold=0.02,
                upright=False,
                rootsift=False,
                bucket_grid=None,
            ),
            ref_upright=False,
            ref_rootsift=False,
            ransac_mode="cpp_map_units",
        ),
        "baseline_framepx": H1VariantSpec(
            name="baseline_framepx",
            description="Baseline features (<=1440 rows, SIFT 12000) + RANSAC threshold in frame pixels",
            feature_cfg=dict(
                use_ui_mask=True,
                max_rows=1440,
                target_height=None,
                nfeatures=12000,
                n_octave_layers=3,
                contrast_threshold=0.02,
                upright=False,
                rootsift=False,
                bucket_grid=None,
            ),
            ref_upright=False,
            ref_rootsift=False,
            ransac_mode="frame_px_affine",
        ),
        "candidate_720": H1VariantSpec(
            name="candidate_720",
            description=f"720p (~1560x720), upright SIFT + dedupe, bucket {grid_cols}x{grid_rows} (<={max_per_cell}/cell), RootSIFT, frame-px RANSAC",
            feature_cfg=dict(
                use_ui_mask=True,
                max_rows=None,
                target_height=720,
                nfeatures=0,
                n_octave_layers=3,
                contrast_threshold=0.02,
                upright=True,
                rootsift=True,
                bucket_grid=(grid_cols, grid_rows),
                max_per_cell=max_per_cell,
            ),
            ref_upright=True,
            ref_rootsift=True,
            ransac_mode=candidate_ransac,
        ),
        "candidate_oct0": H1VariantSpec(
            name="candidate_oct0",
            description=f"360p (~780x360) emulating firstOctave=0 at 720p, upright + dedupe, bucket {grid_cols}x{grid_rows} (<={max_per_cell}/cell), RootSIFT",
            feature_cfg=dict(
                use_ui_mask=True,
                max_rows=None,
                target_height=360,
                nfeatures=0,
                n_octave_layers=3,
                contrast_threshold=0.02,
                upright=True,
                rootsift=True,
                bucket_grid=(grid_cols, grid_rows),
                max_per_cell=max_per_cell,
            ),
            ref_upright=True,
            ref_rootsift=True,
            ransac_mode=candidate_ransac,
        ),
    }


def _outcome_to_dict(outcome: common.RegistrationOutcome) -> dict:
    return {
        "mode": outcome.mode,
        "space": outcome.space,
        "layer_id": outcome.layer_id,
        "layer_name": outcome.layer_name,
        "inliers": int(outcome.inliers),
        "matches": int(outcome.matches),
        "inlier_ratio": (outcome.inliers / float(outcome.matches)) if outcome.matches > 0 else 0.0,
        "error_px": float(outcome.error_px),
        "support": float(outcome.support),
        "score": float(outcome.score),
        "scale_1440": float(outcome.scale_1440),
        "raw_features": int(outcome.raw_features),
        "query_features": int(outcome.query_features),
        "candidates_count": int(outcome.candidates_count),
        "reason": outcome.reason,
        "timings_ms": {k: round(float(v), 3) for k, v in outcome.timings_ms.items()},
        "matrix": outcome.matrix.tolist() if outcome.matrix is not None else None,
    }


def _median(vals: Sequence[float]) -> Optional[float]:
    clean = [float(v) for v in vals if v is not None]
    return float(statistics.median(clean)) if clean else None


def evaluate_h1(
    frames: Sequence[common.FrameEntry],
    layers: Sequence[common.ReferenceLayerData],
    *,
    variant_names: Sequence[str] = DEFAULT_VARIANTS,
    matcher_kind: str = "bf",
    ransac_px_1440: float = 3.0,
    max_per_cell: int = 12,
    grid_cols: int = 16,
    grid_rows: int = 8,
    candidate_ransac: str = "frame_px_affine",
) -> dict:
    common.require_cv_numpy()
    specs = build_variant_specs(
        max_per_cell=max_per_cell,
        grid_cols=grid_cols,
        grid_rows=grid_rows,
        candidate_ransac=candidate_ransac,
    )
    selected_specs = [specs[name] for name in variant_names]

    # Build shared prepared reference sets for each unique (upright, rootsift) signature.
    prep_cache: Dict[Tuple[bool, bool], List[common.PreparedReference]] = {}
    ref_build_ms: Dict[str, float] = {}
    ref_feature_counts: Dict[str, int] = {}
    for spec in selected_specs:
        key = (spec.ref_upright, spec.ref_rootsift)
        if key not in prep_cache:
            t0 = time.perf_counter()
            prefs = [
                common.PreparedReference(
                    layer, upright=spec.ref_upright, rootsift=spec.ref_rootsift, matcher_kind=matcher_kind
                )
                for layer in layers
            ]
            dt = (time.perf_counter() - t0) * 1000.0
            label = f"upright={int(spec.ref_upright)}_rootsift={int(spec.ref_rootsift)}"
            prep_cache[key] = prefs
            ref_build_ms[label] = round(dt, 2)
            ref_feature_counts[label] = sum(len(p.points) for p in prefs)

    frame_rows: List[dict] = []
    outcomes_by_variant: Dict[str, List[common.RegistrationOutcome]] = {s.name: [] for s in selected_specs}

    for frame in frames:
        per_variant_out: Dict[str, common.RegistrationOutcome] = {}
        per_variant_dict: Dict[str, dict] = {}
        for spec in selected_specs:
            prefs = prep_cache[(spec.ref_upright, spec.ref_rootsift)]
            out = common.register_frame_against_refs(
                frame,
                prefs,
                feature_cfg=spec.feature_cfg,
                ransac_mode=spec.ransac_mode,
                ransac_px_1440=ransac_px_1440,
            )
            per_variant_out[spec.name] = out
            outcomes_by_variant[spec.name].append(out)
            per_variant_dict[spec.name] = _outcome_to_dict(out)

        # Compute pose agreement against baseline_cpp and baseline_framepx (or first variant).
        refs_for_agreement = [r for r in ("baseline_cpp", "baseline_framepx") if r in per_variant_out]
        if not refs_for_agreement and selected_specs:
            refs_for_agreement = [selected_specs[0].name]
        agreements: Dict[str, Dict[str, dict]] = {}
        for ref_name in refs_for_agreement:
            agreements[ref_name] = {}
            for spec in selected_specs:
                if spec.name == ref_name:
                    continue
                agreements[ref_name][spec.name] = common.pose_agreement(
                    per_variant_out[ref_name], per_variant_out[spec.name], frame.width, frame.height
                )

        frame_rows.append(
            {
                "frame": frame.name,
                "path": str(frame.path),
                "width": frame.width,
                "height": frame.height,
                "variants": per_variant_dict,
                "pose_agreement": agreements,
            }
        )

    baseline_feat_med = None
    if "baseline_cpp" in outcomes_by_variant:
        baseline_feat_med = _median([o.timings_ms.get("features_ms", 0.0) for o in outcomes_by_variant["baseline_cpp"]])

    variant_summary: Dict[str, dict] = {}
    for spec in selected_specs:
        outs = outcomes_by_variant[spec.name]
        found = [o for o in outs if o.mode == "found"]
        ambiguous = [o for o in outs if o.mode == "ambiguous"]
        rejected = [o for o in outs if o.mode == "rejected"]
        feat_ms_list = [o.timings_ms.get("features_ms", 0.0) for o in outs]
        total_ms_list = [o.timings_ms.get("total_ms", 0.0) for o in outs]
        med_feat = _median(feat_ms_list)

        agree_vs_base_cpp = [
            row["pose_agreement"]["baseline_cpp"][spec.name]
            for row in frame_rows
            if "baseline_cpp" in row["pose_agreement"] and spec.name in row["pose_agreement"]["baseline_cpp"]
        ]
        comp_cpp = [a for a in agree_vs_base_cpp if a.get("comparable")]

        variant_summary[spec.name] = {
            "description": spec.description,
            "frames_total": len(outs),
            "found": len(found),
            "ambiguous": len(ambiguous),
            "rejected": len(rejected),
            "found_rate": len(found) / float(len(outs)) if outs else 0.0,
            "median_query_features": _median([o.query_features for o in outs]),
            "median_raw_features": _median([o.raw_features for o in outs]),
            "median_inliers": _median([o.inliers for o in found]),
            "median_matches": _median([o.matches for o in found]),
            "median_error_px": _median([o.error_px for o in found]),
            "median_support": _median([o.support for o in found]),
            "median_features_ms": med_feat,
            "median_matching_ms": _median([o.timings_ms.get("matching_ms", 0.0) for o in outs]),
            "median_validation_ms": _median([o.timings_ms.get("validation_ms", 0.0) for o in outs]),
            "median_total_ms": _median(total_ms_list),
            "features_speedup_vs_baseline": (
                (baseline_feat_med / med_feat) if (baseline_feat_med and med_feat and med_feat > 0) else None
            ),
            "pose_agree_vs_baseline_cpp": {
                "comparable": len(comp_cpp),
                "agreed": sum(1 for a in comp_cpp if a.get("agree")),
                "max_corner_err_3120": max((a.get("corner_error_3120", 0.0) for a in comp_cpp if a.get("same_space")), default=None),
            } if comp_cpp or agree_vs_base_cpp else None,
        }

    return {
        "hypothesis": "H1_query_quality",
        "notes": {
            "first_octave_emulation": "Stock OpenCV cv2.SIFT_create exposes no firstOctave parameter (hardcodes -1 = 2x upsample). candidate_oct0 feeds half-res (360p) so OpenCV's internal x2 octave-(-1) aligns with 720p.",
            "matcher": matcher_kind,
            "ransac_px_1440": ransac_px_1440,
            "layers_count": len(layers),
            "ref_build_ms": ref_build_ms,
            "ref_feature_counts": ref_feature_counts,
        },
        "summary": variant_summary,
        "frames": frame_rows,
    }


def format_h1_summary(report: dict) -> str:
    lines = [
        "=== H1 Query Quality & Frame-Pixel RANSAC Summary ===",
        f"Frames evaluated: {len(report['frames'])}, Layers: {report['notes']['layers_count']}, Matcher: {report['notes']['matcher']}, RANSAC@1440p: {report['notes']['ransac_px_1440']} px",
        f"Reference build (ms): {report['notes']['ref_build_ms']} | Total ref descriptors: {report['notes']['ref_feature_counts']}",
        "",
        "Variant Summary:",
    ]
    for name, s in report["summary"].items():
        agree_txt = ""
        ag = s.get("pose_agree_vs_baseline_cpp")
        if ag and ag.get("comparable"):
            agree_txt = f" | agree_vs_base={ag['agreed']}/{ag['comparable']} (max_err_3120={ag['max_corner_err_3120']:.2f}px)" if ag["max_corner_err_3120"] is not None else f" | agree_vs_base={ag['agreed']}/{ag['comparable']}"
        spd = f"{s['features_speedup_vs_baseline']:.2f}x" if s.get("features_speedup_vs_baseline") else "-"
        fn = lambda v, fmt=".1f": f"{v:{fmt}}" if v is not None else "-"
        lines.append(
            f"  - {name:17s}: found={s['found']}/{s['frames_total']} amb={s['ambiguous']} rej={s['rejected']} | "
            f"kp={s['median_query_features']} (raw={s['median_raw_features']}) | "
            f"inliers={s['median_inliers']} err={fn(s['median_error_px'], '.2f')} sup={fn(s['median_support'], '.2f')} | "
            f"feat_ms={fn(s['median_features_ms'])} ({spd}) match_ms={fn(s['median_matching_ms'])} total_ms={fn(s['median_total_ms'])}{agree_txt}"
        )
    lines.append("")
    lines.append("Per-frame breakdown:")
    for row in report["frames"]:
        lines.append(f"  [{row['frame']}] ({row['width']}x{row['height']})")
        for vname, vd in row["variants"].items():
            t = vd["timings_ms"]
            layer_txt = f"{vd['space']}/{vd['layer_id']}" if vd["mode"] == "found" else vd["reason"]
            lines.append(
                f"    {vname:17s}: {vd['mode']:9s} {layer_txt:22s} inl={vd['inliers']:3d}/{vd['matches']:3d} "
                f"err={vd['error_px']:.2f} sup={vd['support']:.2f} kp={vd['query_features']:5d} "
                f"feat={t.get('features_ms', 0):.1f}ms match={t.get('matching_ms', 0):.1f}ms tot={t.get('total_ms', 0):.1f}ms"
            )
    return "\n".join(lines) + "\n"


def main(argv: Optional[Sequence[str]] = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--frames", nargs="+", type=Path, required=True, help="Frame PNG(s), screenshot dir, or BigMap dump dir")
    ap.add_argument("--pack", type=Path, required=True, help="Reference pack .zip or extracted directory")
    ap.add_argument("--out", type=Path, required=True, help="Output directory for JSON and summary")
    ap.add_argument("--select", action="append", default=None, help="Filter frame names/substrings/globs (e.g. 183953,184124,185915)")
    ap.add_argument("--variants", default=",".join(DEFAULT_VARIANTS), help=f"Comma-separated variants from {DEFAULT_VARIANTS}")
    ap.add_argument("--matcher", choices=("bf", "flann"), default="bf", help="Reference descriptor matcher (bf is exact/deterministic)")
    ap.add_argument("--ransac-px", type=float, default=3.0, help="Frame-pixel RANSAC threshold normalized to 1440p height")
    ap.add_argument("--candidate-ransac", choices=("frame_px_affine", "frame_px_3dof"), default="frame_px_affine")
    ap.add_argument("--max-per-cell", type=int, default=12, help="Max keypoints per spatial bucket cell before compute()")
    ap.add_argument("--grid", default="16x8", help="Spatial bucketing grid COLSxROWS (default 16x8)")
    ap.add_argument("--dump-stride", type=int, default=1, help="Stride when reading frames.csv bursts")
    ap.add_argument("--max-frames", type=int, default=0, help="Cap number of loaded frames (0 = no limit)")
    args = ap.parse_args(argv)

    common.require_cv_numpy()
    common.cv2.setNumThreads(1)
    gx, gy = (int(v) for v in args.grid.lower().split("x", 1))
    variants = [v.strip() for v in args.variants.split(",") if v.strip()]
    _, layers = common.load_reference_pack(args.pack)
    frames = common.load_frames(
        args.frames, select=args.select, dump_stride=args.dump_stride, max_frames=args.max_frames
    )
    if not frames:
        ap.error("No frames matched input paths / --select filter")

    report = evaluate_h1(
        frames,
        layers,
        variant_names=variants,
        matcher_kind=args.matcher,
        ransac_px_1440=args.ransac_px,
        max_per_cell=args.max_per_cell,
        grid_cols=gx,
        grid_rows=gy,
        candidate_ransac=args.candidate_ransac,
    )
    summary = format_h1_summary(report)
    json_path, txt_path = common.write_json_and_summary(args.out, "h1_query_quality", report, summary)
    print(summary)
    print(f"Wrote {json_path} and {txt_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
