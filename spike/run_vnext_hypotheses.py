"""Run all four vNext big-map hypotheses (H1-H4) on real frames/dumps against a reference pack.

Usage:
  python3 spike/run_vnext_hypotheses.py --frames DIR --pack PACK_OR_DIR --out OUT_DIR
      [--select 183953,184124,185915] [--labels-json labels.json] [--pq]
"""
from __future__ import annotations

import argparse
from pathlib import Path
import sys
from typing import List, Optional, Sequence

sys.path.insert(0, str(Path(__file__).resolve().parent))
import bigmap_vnext_common as common  # noqa: E402
import eval_h1_query_quality as h1  # noqa: E402
import eval_h2_global_index as h2  # noqa: E402
import eval_h3_zoom_knob as h3  # noqa: E402
import eval_h4_style_gap as h4  # noqa: E402


def main(argv: Optional[Sequence[str]] = None) -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--frames", nargs="+", type=Path, required=True, help="Frame PNG(s), screenshot dir, or BigMap dump dir")
    ap.add_argument("--pack", type=Path, required=True, help="Reference pack .zip or extracted directory")
    ap.add_argument("--out", type=Path, required=True, help="Output directory for all JSONs and summaries")
    ap.add_argument("--select", action="append", default=None, help="Filter frame names/substrings/globs")
    ap.add_argument("--only", default="h1,h2,h3,h4", help="Comma-separated subset of hypotheses to run (h1,h2,h3,h4)")
    ap.add_argument("--labels-json", type=Path, default=None, help="Optional ground-truth JSON for H2")
    ap.add_argument("--nlist", type=int, default=256, help="H2 IVF coarse clusters")
    ap.add_argument("--nprobe", type=int, default=12, help="H2 IVF probed lists")
    ap.add_argument("--topk", type=int, default=4, help="H2 ANN neighbors per query feature")
    ap.add_argument("--pq", action="store_true", help="Also run H2 with PQ16x8 in addition to int8")
    ap.add_argument("--poses-variant", default="baseline_framepx", help="H1 variant poses reused by H3 and H4")
    ap.add_argument("--dump-stride", type=int, default=1)
    ap.add_argument("--max-frames", type=int, default=0)
    args = ap.parse_args(argv)

    common.require_cv_numpy()
    common.cv2.setNumThreads(1)
    run_set = {x.strip().lower() for x in args.only.split(",") if x.strip()}
    args.out.mkdir(parents=True, exist_ok=True)

    _, layers = common.load_reference_pack(args.pack)
    frames = common.load_frames(
        args.frames, select=args.select, dump_stride=args.dump_stride, max_frames=args.max_frames
    )
    if not frames:
        ap.error("No frames matched input paths / --select filter")

    combined: List[str] = []
    h1_json: Optional[Path] = None

    if "h1" in run_set:
        r1 = h1.evaluate_h1(frames, layers)
        s1 = h1.format_h1_summary(r1)
        h1_json, _ = common.write_json_and_summary(args.out, "h1_query_quality", r1, s1)
        combined.append(s1)
        print(s1)

    if "h2" in run_set:
        h2_poses_json = h1_json if args.labels_json is None else None
        r2 = h2.evaluate_h2(
            frames, layers, nlist=args.nlist, nprobe=args.nprobe, topk=args.topk,
            use_pq=False, labels_json=args.labels_json,
            poses_json=h2_poses_json, poses_variant=args.poses_variant,
        )
        s2 = h2.format_h2_summary(r2)
        common.write_json_and_summary(args.out, "h2_global_index", r2, s2)
        combined.append(s2)
        print(s2)
        if args.pq:
            r2_pq = h2.evaluate_h2(
                frames, layers, nlist=args.nlist, nprobe=args.nprobe, topk=args.topk,
                use_pq=True, labels_json=args.labels_json,
                poses_json=h2_poses_json, poses_variant=args.poses_variant,
            )
            s2_pq = h2.format_h2_summary(r2_pq)
            common.write_json_and_summary(args.out, "h2_global_index_pq16x8", r2_pq, s2_pq)
            combined.append(s2_pq)
            print(s2_pq)

    if "h3" in run_set:
        plus_tpl, minus_tpl = common.parse_bigmap_templates_hpp()
        r3 = h3.evaluate_h3(
            frames, layers, plus_tpl=plus_tpl, minus_tpl=minus_tpl,
            poses_json=h1_json, poses_variant=args.poses_variant,
        )
        s3 = h3.format_h3_summary(r3)
        common.write_json_and_summary(args.out, "h3_zoom_knob", r3, s3)
        combined.append(s3)
        print(s3)

    if "h4" in run_set:
        r4 = h4.evaluate_h4(
            frames, layers, poses_json=h1_json, poses_variant=args.poses_variant,
        )
        s4 = h4.format_h4_summary(r4)
        common.write_json_and_summary(args.out, "h4_style_gap", r4, s4)
        combined.append(s4)
        print(s4)

    summary_path = args.out / "vnext_hypotheses_summary.txt"
    summary_path.write_text("\n".join(combined), encoding="utf-8")
    print(f"Combined summary written to {summary_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
