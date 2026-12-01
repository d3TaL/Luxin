"""Synthetic and pure-Python tests for vNext big-map hypothesis evaluation scripts (H1-H4).

Run:
  python3 spike/test_bigmap_vnext_hypotheses.py
"""
from __future__ import annotations

import csv
import json
import math
from pathlib import Path
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unittest
import zipfile

try:
    import numpy as np
    HAS_NUMPY = True
except ImportError:
    np = None  # type: ignore
    HAS_NUMPY = False

try:
    import cv2
    HAS_CV2 = True
except ImportError:
    cv2 = None  # type: ignore
    HAS_CV2 = False

SPIKE_DIR = Path(__file__).resolve().parent
sys.path.insert(0, str(SPIKE_DIR))

import bigmap_vnext_common as common  # noqa: E402
import eval_h1_query_quality as h1  # noqa: E402
import eval_h2_global_index as h2  # noqa: E402
import eval_h3_zoom_knob as h3  # noqa: E402
import eval_h4_style_gap as h4  # noqa: E402


def _make_textured_canvas(width: int = 1280, height: int = 960, seed: int = 13) -> "np.ndarray":
    rng = np.random.default_rng(seed)
    coarse = rng.integers(30, 220, (height // 16, width // 16), dtype=np.uint8)
    coarse = cv2.resize(coarse, (width, height), interpolation=cv2.INTER_CUBIC)
    medium = rng.integers(0, 255, (height // 4, width // 4), dtype=np.uint8)
    medium = cv2.resize(medium, (width, height), interpolation=cv2.INTER_LINEAR)
    fine = cv2.GaussianBlur(rng.integers(0, 255, (height, width), dtype=np.uint8), (3, 3), 0.8)
    canvas = (0.45 * coarse + 0.35 * medium + 0.20 * fine).astype(np.uint8)
    for _ in range(180):
        cx = int(rng.integers(20, width - 20))
        cy = int(rng.integers(20, height - 20))
        r = int(rng.integers(6, 28))
        val = int(rng.integers(20, 240))
        cv2.circle(canvas, (cx, cy), r, val, int(rng.integers(1, 3)), cv2.LINE_AA)
    for _ in range(140):
        p1 = (int(rng.integers(0, width)), int(rng.integers(0, height)))
        p2 = (int(rng.integers(0, width)), int(rng.integers(0, height)))
        cv2.line(canvas, p1, p2, int(rng.integers(25, 235)), 2, cv2.LINE_AA)
    return canvas


def _write_synthetic_pack_zip(zip_path: Path, layers_spec: list[tuple[str, str, str, "np.ndarray", float, float, float]]) -> None:
    manifest = {"schemaVersion": 1, "id": "synth-vnext", "title": "Synthetic vNext", "mode": "layered", "layers": []}
    with zipfile.ZipFile(zip_path, "w", compression=zipfile.ZIP_STORED) as zf:
        for i, (space, lid, name, gray, upp, ox, oy) in enumerate(layers_spec):
            mask = np.full(gray.shape, 255, dtype=np.uint8)
            img_name = f"ref{i}.png"
            act_name = f"ref{i}.active.png"
            ctx_name = f"ref{i}.context.png"
            for fname, arr in ((img_name, gray), (act_name, mask), (ctx_name, mask)):
                ok, buf = cv2.imencode(".png", arr)
                assert ok
                zf.writestr(fname, buf.tobytes())
            manifest["layers"].append(
                {
                    "id": lid,
                    "name": name,
                    "space": space,
                    "image": img_name,
                    "activeMask": act_name,
                    "contextMask": ctx_name,
                    "unitsPerPx": upp,
                    "originX": ox,
                    "originY": oy,
                }
            )
        zf.writestr("manifest.json", json.dumps(manifest))


def _render_slider_into_frame(frame_720: "np.ndarray", plus_tpl: "np.ndarray", minus_tpl: "np.ndarray", knob_norm: float) -> None:
    """Embed the real +/- templates, dark track, and bright knob at 720p coordinates."""
    cx = 100
    cy_plus = 280
    cy_minus = cy_plus + h3.K_GAP  # 440
    # Draw track background and bright outline columns matching bigmap_detector.cpp
    frame_720[cy_plus + 12:cy_minus - 12, cx - 5:cx + 6] = 24
    frame_720[cy_plus + 12:cy_minus - 12, cx - 5:cx - 3] = 150
    frame_720[cy_plus + 12:cy_minus - 12, cx + 4:cx + 6] = 150
    # Stamp '+' and '-' templates
    frame_720[cy_plus - 12:cy_plus + 12, cx - 12:cx + 12] = plus_tpl
    frame_720[cy_minus - 12:cy_minus + 12, cx - 12:cx + 12] = minus_tpl
    # Draw circular bright knob along [cy_plus + 16, cy_minus - 16]
    y_start = cy_plus + 16
    y_end = cy_minus - 16
    y_knob = int(round((y_end - 1) - knob_norm * ((y_end - 1) - y_start)))
    cv2.circle(frame_720, (cx, y_knob), 6, 235, -1)


class PurePythonCommonTests(unittest.TestCase):
    def test_select_patterns_and_matching(self):
        pats = common.parse_select_patterns(["183953,184124", "*185915*"])
        self.assertEqual(pats, ["183953", "184124", "*185915*"])
        self.assertTrue(common.matches_frame_filter("Screenshot_2026_183953.png", pats))
        self.assertTrue(common.matches_frame_filter("frame_184124_x.png", pats))
        self.assertTrue(common.matches_frame_filter("185915_clouds.png", pats))
        self.assertFalse(common.matches_frame_filter("184000_other.png", pats))
        self.assertTrue(common.matches_frame_filter("anything.png", None))

    def test_dump_discovery_prefers_color_and_supports_select_and_stride(self):
        with tempfile.TemporaryDirectory() as td:
            dump = Path(td)
            rows = []
            for i in range(4):
                ns = 1000000 + i * 33000000
                has_color = 1 if i % 2 == 0 else 0
                (dump / f"f_{i:06d}_{ns}.png").write_bytes(b"png")
                if has_color:
                    (dump / f"c_{i:06d}_{ns}.png").write_bytes(b"png")
                rows.append([i, ns, 1560, 720, 1, "big_map", 0, has_color, 3120, 1440, "0.500000"])
            with (dump / "frames.csv").open("w", newline="", encoding="utf-8") as fh:
                w = csv.writer(fh)
                w.writerow(common.FRAME_DUMP_CSV_HEADER)
                w.writerows(rows)

            all_items = common.discover_frame_paths([dump])
            self.assertEqual([p.name for p, _ in all_items], [
                "c_000000_1000000.png",
                "f_000001_34000000.png",
                "c_000002_67000000.png",
                "f_000003_100000000.png",
            ])
            strided = common.discover_frame_paths([dump], dump_stride=2, prefer_color=False)
            self.assertEqual([p.name for p, _ in strided], [
                "f_000000_1000000.png",
                "f_000002_67000000.png",
            ])
            filtered = common.discover_frame_paths([dump], select=["67000000"])
            self.assertEqual([p.name for p, _ in filtered], ["c_000002_67000000.png"])

    def test_dedupe_upright_and_bucket_keypoints(self):
        kps = [
            SimpleNamespace(pt=(10.0, 10.0), size=4.0, octave=1, response=0.3, angle=15.0, class_id=0),
            SimpleNamespace(pt=(10.0, 10.0), size=4.0, octave=1, response=0.8, angle=195.0, class_id=0),
            SimpleNamespace(pt=(10.0, 10.0), size=4.0, octave=1, response=0.2, angle=90.0, class_id=0),
        ]
        for idx in range(20):
            kps.append(SimpleNamespace(pt=(20.0 + idx * 0.1, 20.0), size=3.0, octave=2, response=0.05 * idx, angle=0.0, class_id=0))

        deduped = common.dedupe_upright_keypoints(kps)
        # First 3 collapse to 1 (response 0.8) + 20 unique points = 21
        self.assertEqual(len(deduped), 21)
        self.assertAlmostEqual(max(k.response for k in deduped if k.octave == 1), 0.8, places=6)

        # All 21 points fall in top-left cell (0,0) of a 1600x800 frame under 16x8 grid (cell is 100x100)
        bucketed = common.bucket_keypoints(deduped, width=1600, height=800, grid_cols=16, grid_rows=8, max_per_cell=12)
        self.assertEqual(len(bucketed), 12)
        self.assertGreaterEqual(bucketed[0].response, bucketed[-1].response)
        self.assertAlmostEqual(bucketed[0].response, 0.05 * 19, places=6)

    def test_bigmap_quality_accepted_boundaries(self):
        self.assertTrue(common.bigmap_quality_accepted(12, 40, 2.5, 14400, 288000, 2000, 1440))
        self.assertFalse(common.bigmap_quality_accepted(11, 40, 2.5, 14400, 288000, 2000, 1440))
        self.assertFalse(common.bigmap_quality_accepted(12, 41, 2.5, 14400, 288000, 2000, 1440))
        self.assertFalse(common.bigmap_quality_accepted(12, 40, 2.501, 14400, 288000, 2000, 1440))
        self.assertFalse(common.bigmap_quality_accepted(12, 40, 2.5, 14399, 200000, 2000, 1440))
        self.assertFalse(common.bigmap_quality_accepted(12, 40, 2.5, 14400, 288001, 2000, 1440))

    def test_parse_bigmap_templates_raw_from_cpp_header(self):
        plus_raw, minus_raw = common.parse_bigmap_templates_raw()
        self.assertEqual(len(plus_raw), 24 * 24)
        self.assertEqual(len(minus_raw), 24 * 24)
        self.assertTrue(all(0 <= v <= 255 for v in plus_raw + minus_raw))
        # Center of '+' is bright (~224), outer corner is dark (~23)
        self.assertGreater(plus_raw[11 * 24 + 11], 200)
        self.assertLess(plus_raw[0], 40)

    def test_cli_help_exits_zero(self):
        scripts = [
            "eval_h1_query_quality.py",
            "eval_h2_global_index.py",
            "eval_h3_zoom_knob.py",
            "eval_h4_style_gap.py",
            "run_vnext_hypotheses.py",
        ]
        for script in scripts:
            proc = subprocess.run(
                [sys.executable, str(SPIKE_DIR / script), "--help"],
                capture_output=True,
                text=True,
            )
            self.assertEqual(proc.returncode, 0, f"{script} --help failed: {proc.stderr}")
            self.assertIn("--frames", proc.stdout)

    def test_h4_median_handles_empty_and_nones(self):
        self.assertIsNone(h4._median([]))
        self.assertIsNone(h4._median([None, None]))
        self.assertEqual(h4._median([1.0, None, 3.0]), 2.0)

    def test_h2_load_poses_from_json_selects_variant(self):
        payload = {
            "frames": [
                {
                    "frame": "183953.png",
                    "variants": {
                        "baseline_cpp": {"mode": "rejected", "space": ""},
                        "baseline_framepx": {"mode": "found", "space": "twt702", "layer_id": "d1"},
                    },
                },
                {"frame": "185915.png", "mode": "rejected"},
            ]
        }
        with tempfile.TemporaryDirectory() as td:
            p = Path(td) / "h1.json"
            p.write_text(json.dumps(payload), encoding="utf-8")
            parsed = h2._load_poses_from_json(p, variant="baseline_framepx")
            self.assertEqual(parsed["183953.png"]["mode"], "found")
            self.assertEqual(parsed["183953.png"]["layer_id"], "d1")
            self.assertEqual(parsed["185915.png"]["mode"], "rejected")
            parsed_cpp = h2._load_poses_from_json(p, variant="baseline_cpp")
            self.assertEqual(parsed_cpp["183953.png"]["mode"], "rejected")


@unittest.skipUnless(HAS_NUMPY, "numpy required")
class NumpyIndexMathTests(unittest.TestCase):
    def test_pca_and_int8_roundtrip_preserves_nearest_neighbors(self):
        rng = np.random.default_rng(7)
        base = rng.normal(size=(300, 128)).astype(np.float32)
        base /= np.linalg.norm(base, axis=1, keepdims=True)
        pca = h2.fit_pca_model(base, out_dim=64)
        proj = pca.transform(base)
        self.assertEqual(proj.shape, (300, 64))
        norms = np.linalg.norm(proj, axis=1)
        np.testing.assert_allclose(norms, 1.0, atol=1e-5)

        q_i8, scale = h2.quantize_int8(proj)
        self.assertEqual(q_i8.dtype, np.int8)
        rec = h2.dequantize_int8(q_i8, scale)
        rmse = float(np.sqrt(np.mean((proj - rec) ** 2)))
        self.assertLess(rmse, 0.015)

        # Exact self-match remains rank 1 after PCA + int8
        noisy = proj[:10] + rng.normal(scale=0.02, size=(10, 64)).astype(np.float32)
        noisy /= np.linalg.norm(noisy, axis=1, keepdims=True)
        qn, _ = h2.quantize_int8(noisy, q_scale=scale)
        dots = qn.astype(np.int32) @ q_i8.astype(np.int32).T
        self.assertEqual(list(np.argmax(dots, axis=1)), list(range(10)))

    def test_pq16x8_and_ivf_kmeans_roundtrip(self):
        rng = np.random.default_rng(19)
        centers = rng.normal(size=(16, 64)).astype(np.float32)
        centers /= np.linalg.norm(centers, axis=1, keepdims=True)
        pts = np.repeat(centers, 20, axis=0) + rng.normal(scale=0.05, size=(320, 64)).astype(np.float32)
        pts /= np.linalg.norm(pts, axis=1, keepdims=True)

        pq = h2.PQ16x8.fit(pts, m=16, k=32, iters=10)
        codes = pq.encode(pts)
        self.assertEqual(codes.shape, (320, 16))
        self.assertEqual(codes.dtype, np.uint8)

        lut = pq.build_lut(centers)
        m_idx = np.arange(16, dtype=np.int32)[None, None, :]
        q_arr = np.arange(16, dtype=np.int32)
        dmat = lut[q_arr[:, None, None], m_idx, codes[None, :, :]].sum(axis=2)
        nearest = np.argmax(-dmat, axis=1)
        for ci in range(16):
            self.assertEqual(nearest[ci] // 20, ci)

        ivf_c, assign = h2.kmeans_numpy(pts, k=16, iters=12)
        self.assertEqual(ivf_c.shape, (16, 64))
        # Each original cluster of 20 points should map cleanly to one dominant cluster
        for ci in range(16):
            dom = np.bincount(assign[ci * 20:(ci + 1) * 20]).max()
            self.assertGreaterEqual(dom, 18)

    def test_3dof_lo_ransac_recovers_pose_with_outliers(self):
        rng = np.random.default_rng(99)
        src = rng.uniform(50, 800, size=(60, 2))
        s_true, tx_true, ty_true = 1.8, -120.0, 45.0
        dst = s_true * src + np.array([tx_true, ty_true])
        dst[:40] += rng.normal(scale=0.4, size=(40, 2))
        dst[40:] = rng.uniform(0, 1200, size=(20, 2))  # 33% outliers

        M, mask, err = common.fit_similarity_3dof_lo_ransac(
            src, dst, thresh_px=2.5, min_scale=0.5, max_scale=3.0, iterations=400
        )
        self.assertIsNotNone(M)
        self.assertGreaterEqual(int(mask[:40].sum()), 38)
        self.assertEqual(int(mask[40:].sum()), 0)
        self.assertAlmostEqual(float(M[0, 0]), s_true, delta=0.02)
        self.assertAlmostEqual(float(M[0, 2]), tx_true, delta=3.0)
        self.assertAlmostEqual(float(M[1, 2]), ty_true, delta=3.0)
        self.assertLess(err, 1.5)


@unittest.skipUnless(HAS_NUMPY and HAS_CV2, "cv2 and numpy required")
class SyntheticPipelineTests(unittest.TestCase):
    def setUp(self):
        cv2.setNumThreads(1)
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)

        self.canvas_a = _make_textured_canvas(1200, 900, seed=11)
        self.canvas_b = _make_textured_canvas(1000, 800, seed=77)
        self.pack_zip = self.root / "pack.zip"
        _write_synthetic_pack_zip(
            self.pack_zip,
            [
                ("twt702", "surface", "Teyvat Surface", self.canvas_a, 2.0, 100.0, -50.0),
                ("kzsd2", "surface", "Enkanomiya", self.canvas_b, 2.0, 0.0, 0.0),
            ],
        )
        _, self.layers = common.load_reference_pack(self.pack_zip)

    def _synthesize_frame(
        self,
        name: str,
        ref_canvas: "np.ndarray",
        m_ref_to_frame: "np.ndarray",
        size: tuple[int, int] = (1560, 720),
        gain: float = 1.0,
        bias: float = 0.0,
        knob_norm: float | None = None,
    ) -> Path:
        w, h = size
        m_f2r = cv2.invertAffineTransform(m_ref_to_frame)
        img = cv2.warpAffine(
            ref_canvas, m_f2r, (w, h), flags=cv2.INTER_LINEAR | cv2.WARP_INVERSE_MAP, borderMode=cv2.BORDER_REFLECT101
        )
        if gain != 1.0 or bias != 0.0:
            img = np.clip(img.astype(np.float32) * gain + bias, 0, 255).astype(np.uint8)
        ui_mask = common.bigmap_geometry_mask(w, h)
        img[ui_mask == 0] = 32
        if knob_norm is not None:
            plus_tpl, minus_tpl = common.parse_bigmap_templates_hpp()
            work = img if h == 720 else cv2.resize(img, (round(w * 720 / h), 720), interpolation=cv2.INTER_AREA)
            _render_slider_into_frame(work, plus_tpl, minus_tpl, knob_norm)
            img = work if h == 720 else cv2.resize(work, (w, h), interpolation=cv2.INTER_LINEAR)
        out_path = self.root / name
        assert cv2.imwrite(str(out_path), img)
        return out_path

    def test_h1_recovers_pose_and_agrees_across_variants(self):
        # Crop + scale from twt702 canvas
        m_r2f = np.array([[1.25, 0.0, -80.0], [0.0, 1.25, -40.0]], dtype=np.float64)
        fpath = self._synthesize_frame("184124_crop.png", self.canvas_a, m_r2f, size=(1560, 720))
        frames = common.load_frames([fpath])
        report = h1.evaluate_h1(frames, self.layers)

        row = report["frames"][0]
        for vname in ("baseline_cpp", "baseline_framepx", "candidate_720"):
            vd = row["variants"][vname]
            self.assertEqual(vd["mode"], "found", f"{vname} rejected: {vd}")
            self.assertEqual(vd["space"], "twt702")
            self.assertGreaterEqual(vd["inliers"], 12)
        self.assertTrue(row["pose_agreement"]["baseline_cpp"]["candidate_720"]["agree"])
        self.assertLessEqual(row["variants"]["candidate_720"]["query_features"], 16 * 8 * 12)

    def test_h2_global_index_ranks_gt_first_and_rejects_noise(self):
        m_r2f_a = np.array([[1.3, 0.0, -60.0], [0.0, 1.3, -30.0]], dtype=np.float64)
        m_r2f_b = np.array([[1.4, 0.0, -50.0], [0.0, 1.4, -40.0]], dtype=np.float64)
        fa = self._synthesize_frame("pos_a.png", self.canvas_a, m_r2f_a)
        fb = self._synthesize_frame("pos_b.png", self.canvas_b, m_r2f_b)
        rng = np.random.default_rng(5)
        noise = rng.integers(0, 255, (720, 1560), dtype=np.uint8)
        fneg = self.root / "neg_noise.png"
        cv2.imwrite(str(fneg), noise)

        frames = common.load_frames([fa, fb, fneg])
        for use_pq in (False, True):
            report = h2.evaluate_h2(frames, self.layers, nlist=16, nprobe=8, topk=4, use_pq=use_pq)
            s = report["summary"]
            self.assertEqual(s["gt_found_total"], 2)
            self.assertEqual(s["hough_recall_at_1"], 1.0)
            self.assertEqual(s["verified_recall_at_1"], 1.0)
            self.assertEqual(s["false_positives"], 0)
            self.assertEqual(report["frames"][2]["predicted_mode"], "rejected")
            self.assertGreater(report["index_stats"]["memory_bytes"]["total_index_bytes"], 0)

    def test_h3_knob_detection_and_log_scale_calibration(self):
        plus_tpl, minus_tpl = common.parse_bigmap_templates_hpp()
        knobs = [0.15, 0.35, 0.55, 0.75, 0.90]
        frame_paths = []
        for idx, k in enumerate(knobs):
            # scale_r2f = exp(0.8 * k + 0.2) so registered scale varies exponentially with knobNorm
            s_r2f = math.exp(0.8 * k + 0.2)
            canvas = self.canvas_a if idx % 2 == 0 else self.canvas_b
            cx, cy = canvas.shape[1] * 0.5, canvas.shape[0] * 0.5
            m_r2f = np.array([[s_r2f, 0.0, 780.0 - s_r2f * cx], [0.0, s_r2f, 360.0 - s_r2f * cy]], dtype=np.float64)
            fp = self._synthesize_frame(f"knob_{idx}.png", canvas, m_r2f, size=(1560, 720), knob_norm=k)
            frame_paths.append(fp)

        frames = common.load_frames(frame_paths)
        for k_true, fr in zip(knobs, frames):
            det = h3.detect_zoom_knob_on_gray(fr.gray, plus_tpl, minus_tpl)
            self.assertTrue(det["detected"], det)
            self.assertAlmostEqual(det["knob_norm"], k_true, delta=0.03)

        report = h3.evaluate_h3(frames, self.layers, plus_tpl=plus_tpl, minus_tpl=minus_tpl)
        gf = report["summary"]["global_fit"]
        self.assertTrue(gf["fit_valid"])
        self.assertGreater(gf["r2"], 0.98)
        self.assertAlmostEqual(gf["slope"], 0.8, delta=0.1)
        self.assertTrue(report["summary"]["one_calibration_fits_all_spaces"])

    def test_h4_style_gap_recovers_ncc_and_tone_shift(self):
        m_r2f = np.array([[1.2, 0.0, -40.0], [0.0, 1.2, -30.0]], dtype=np.float64)
        fp = self._synthesize_frame("style_test.png", self.canvas_a, m_r2f, gain=0.80, bias=18.0)
        frames = common.load_frames([fp])
        report = h4.evaluate_h4(frames, self.layers)
        row = report["frames"][0]
        self.assertTrue(row["analyzed"])
        self.assertGreater(row["global_ncc"], 0.96)
        self.assertGreater(row["global_grad_ncc"], 0.92)
        self.assertAlmostEqual(row["histogram"]["linear_fit"]["gain"], 0.80, delta=0.05)
        self.assertAlmostEqual(row["histogram"]["linear_fit"]["bias"], 18.0, delta=4.0)

    def test_runner_end_to_end_on_synthetic_dump(self):
        dump = self.root / "dump"
        dump.mkdir()
        m_r2f = np.array([[1.25, 0.0, -60.0], [0.0, 1.25, -40.0]], dtype=np.float64)
        p1 = self._synthesize_frame("dump/c_000000_1000000.png", self.canvas_a, m_r2f, knob_norm=0.4)
        p2 = self._synthesize_frame("dump/c_000001_34000000.png", self.canvas_b, m_r2f, knob_norm=0.7)
        with (dump / "frames.csv").open("w", newline="", encoding="utf-8") as fh:
            w = csv.writer(fh)
            w.writerow(common.FRAME_DUMP_CSV_HEADER)
            w.writerow([0, 1000000, 1560, 720, 1, "big_map", 0, 1, 3120, 1440, "0.500000"])
            w.writerow([1, 34000000, 1560, 720, 1, "big_map", 0, 1, 3120, 1440, "0.500000"])

        out_dir = self.root / "out"
        proc = subprocess.run(
            [
                sys.executable, str(SPIKE_DIR / "run_vnext_hypotheses.py"),
                "--frames", str(dump),
                "--pack", str(self.pack_zip),
                "--out", str(out_dir),
                "--nlist", "8",
                "--nprobe", "4",
            ],
            capture_output=True,
            text=True,
        )
        self.assertEqual(proc.returncode, 0, proc.stderr + "\n" + proc.stdout)
        for name in (
            "h1_query_quality.json",
            "h1_query_quality_summary.txt",
            "h2_global_index.json",
            "h2_global_index_summary.txt",
            "h3_zoom_knob.json",
            "h3_zoom_knob_summary.txt",
            "h4_style_gap.json",
            "h4_style_gap_summary.txt",
            "vnext_hypotheses_summary.txt",
        ):
            self.assertTrue((out_dir / name).is_file(), f"Missing output {name}")


if __name__ == "__main__":
    unittest.main(verbosity=2)
