import json
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile

import cv2
import numpy as np

import sys
sys.path.insert(0, str(Path(__file__).resolve().parent))
import bigmap_vnext_common as common
import build_pack_v2 as builder


class BuildPackV2Test(unittest.TestCase):
    def _make_textured_layer(self, lid: str, space: str, ox: float, oy: float, upp: float = 2.0, seed: int = 7):
        rng = np.random.default_rng(seed)
        img = rng.integers(50, 210, size=(320, 320), dtype=np.uint8)
        img = cv2.GaussianBlur(img, (5, 5), 1.0)
        for _ in range(80):
            x, y = int(rng.integers(20, 300)), int(rng.integers(20, 300))
            r = int(rng.integers(6, 20))
            c = int(rng.integers(20, 240))
            cv2.circle(img, (x, y), r, c, -1, cv2.LINE_AA)
        mask = np.full((320, 320), 255, dtype=np.uint8)
        return common.ReferenceLayerData(
            index=0, id=lid, name=f"Layer {lid}", space=space,
            gray=img, active_mask=mask, context_mask=mask,
            units_per_px=upp, origin_x=ox, origin_y=oy,
        )

    def test_builds_valid_v2_zip_with_aligned_headers_and_chunks(self):
        layers = [
            builder.LayerInput(self._make_textured_layer("l1", "twt702", 0.0, 0.0, 2.0, seed=1),
                               builder.LAYER_FLAG_BIGMAP | builder.LAYER_FLAG_MINIMAP),
            builder.LayerInput(self._make_textured_layer("l2", "twt702", 5000.0, -5000.0, 2.0, seed=2),
                               builder.LAYER_FLAG_BIGMAP | builder.LAYER_FLAG_MINIMAP),
            builder.LayerInput(self._make_textured_layer("l3", "kzsd2", -1000.0, -1000.0, 1.0, seed=3),
                               builder.LAYER_FLAG_MINIMAP),
        ]
        with tempfile.TemporaryDirectory() as td:
            out_zip = Path(td) / "test-v2.zip"
            summary = builder.build_pack_v2(
                layers, out_zip, pack_id="test-v2", pack_title="Test V2",
                nlist=16, chunk_size_units=4096, thumb_max_side=128
            )
            self.assertGreater(summary["num_bm_features"], 50)
            self.assertGreater(summary["num_mm_features"], 50)
            self.assertGreaterEqual(summary["num_chunks"], 3)

            with zipfile.ZipFile(out_zip, "r") as zf:
                names = set(zf.namelist())
                self.assertIn("manifest.json", names)
                self.assertIn("index_v2.bin", names)
                manifest = json.loads(zf.read("manifest.json"))
                self.assertEqual(manifest["schemaVersion"], 2)
                self.assertEqual(manifest["indexFile"], "index_v2.bin")
                self.assertEqual(len(manifest["layers"]), 3)
                self.assertEqual(len(manifest["chunks"]), summary["num_chunks"])
                self.assertEqual(names, {"manifest.json", "index_v2.bin"} | set(manifest["chunks"]))

                idx_bytes = zf.read("index_v2.bin")
                hdr = struct.unpack_from(builder.INDEX_HEADER_FMT, idx_bytes, 0)
                self.assertEqual(hdr[0], builder.INDEX_MAGIC)
                self.assertEqual(hdr[1], builder.BINARY_VERSION)
                self.assertEqual(hdr[2], 64)
                self.assertEqual(hdr[5], 3)  # num_layers
                self.assertEqual(hdr[6], summary["num_chunks"])
                self.assertEqual(hdr[24], len(idx_bytes))  # total_file_size
                self.assertTrue(summary["has_mm_ivf"])
                self.assertEqual(hdr[10] & builder.INDEX_FLAG_HAS_MM_IVF, builder.INDEX_FLAG_HAS_MM_IVF)
                mm_ivf_off, mm_ivf_sz = hdr[25], hdr[26]
                self.assertGreater(mm_ivf_off, 0)
                self.assertGreater(mm_ivf_sz, 96)
                self.assertEqual(mm_ivf_off % 64, 0)
                self.assertEqual(mm_ivf_off + mm_ivf_sz, len(idx_bytes))
                mhdr = struct.unpack_from(builder.MM_IVF_HEADER_FMT, idx_bytes, mm_ivf_off)
                self.assertEqual(mhdr[0], builder.MM_IVF_MAGIC)
                self.assertEqual(mhdr[1], 64)
                self.assertEqual(mhdr[2], summary["mm_ivf_nlist"])
                self.assertEqual(mhdr[3], summary["num_mm_features"])

                for cname in manifest["chunks"]:
                    cbytes = zf.read(cname)
                    chdr = struct.unpack_from(builder.CHUNK_HEADER_FMT, cbytes, 0)
                    self.assertEqual(chdr[0], builder.CHUNK_MAGIC)
                    self.assertEqual(chdr[1], builder.BINARY_VERSION)
                    self.assertEqual(chdr[19], len(cbytes))

    def test_can_disable_mm_ivf_for_legacy_format(self):
        layers = [
            builder.LayerInput(self._make_textured_layer("l1", "twt702", 0.0, 0.0, 2.0, seed=5),
                               builder.LAYER_FLAG_BIGMAP | builder.LAYER_FLAG_MINIMAP),
        ]
        with tempfile.TemporaryDirectory() as td:
            out_zip = Path(td) / "no-ivf-v2.zip"
            summary = builder.build_pack_v2(
                layers, out_zip, pack_id="no-ivf", pack_title="No IVF",
                nlist=8, thumb_max_side=64, build_mm_ivf=False
            )
            self.assertFalse(summary["has_mm_ivf"])
            self.assertEqual(summary["mm_ivf_bytes"], 0)
            with zipfile.ZipFile(out_zip, "r") as zf:
                hdr = struct.unpack_from(builder.INDEX_HEADER_FMT, zf.read("index_v2.bin"), 0)
                self.assertEqual(hdr[10], 0)
                self.assertEqual(hdr[25], 0)
                self.assertEqual(hdr[26], 0)

    def test_prunes_coarse_surface_mm_inside_finer_union_keeping_outer_band(self):
        # Coarse surface_z11 tile covers [0..3200] x [0..3200] at upp=4.0 (800x800 px)
        rng = np.random.default_rng(11)
        coarse_img = rng.integers(40, 220, size=(800, 800), dtype=np.uint8)
        coarse_img = cv2.GaussianBlur(coarse_img, (5, 5), 1.0)
        for _ in range(300):
            x, y = int(rng.integers(20, 780)), int(rng.integers(20, 780))
            cv2.circle(coarse_img, (x, y), int(rng.integers(6, 18)), int(rng.integers(20, 240)), -1, cv2.LINE_AA)
        cmask = np.full((800, 800), 255, dtype=np.uint8)
        coarse = common.ReferenceLayerData(
            index=0, id="surface_z11_0_0", name="Coarse", space="twt702",
            gray=coarse_img, active_mask=cmask, context_mask=cmask,
            units_per_px=4.0, origin_x=0.0, origin_y=0.0,
        )
        # Two adjacent finer surface_z12 tiles covering [0..2000] x [0..1600] (seam at x=1000)
        fine1 = self._make_textured_layer("surface_z12_0_0", "twt702", 0.0, 0.0, 2.0, seed=12)
        fine2 = self._make_textured_layer("surface_z12_1_0", "twt702", 640.0, 0.0, 2.0, seed=13)
        # Fine union is [0..1280] x [0..640]. With inset=100, interior [100..1180] x [100..540] (including seam x=640) is pruned.
        layers = [
            builder.LayerInput(coarse, builder.LAYER_FLAG_BIGMAP | builder.LAYER_FLAG_MINIMAP),
            builder.LayerInput(fine1, builder.LAYER_FLAG_MINIMAP),
            builder.LayerInput(fine2, builder.LAYER_FLAG_MINIMAP),
        ]
        with tempfile.TemporaryDirectory() as td:
            out_pruned = Path(td) / "pruned-v2.zip"
            out_full = Path(td) / "full-v2.zip"
            s_pruned = builder.build_pack_v2(
                layers, out_pruned, pack_id="p", pack_title="P",
                nlist=16, chunk_size_units=4096, thumb_max_side=128, prune_coarse_inset_units=100.0
            )
            s_full = builder.build_pack_v2(
                layers, out_full, pack_id="f", pack_title="F",
                nlist=16, chunk_size_units=4096, thumb_max_side=128, prune_coarse_inset_units=-1.0
            )
            self.assertGreater(s_pruned["pruned_coarse_mm_features"], 0)
            self.assertEqual(s_full["pruned_coarse_mm_features"], 0)
            self.assertEqual(
                s_pruned["num_mm_features"] + s_pruned["pruned_coarse_mm_features"],
                s_full["num_mm_features"],
            )


if __name__ == "__main__":
    unittest.main()
