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

                for cname in manifest["chunks"]:
                    cbytes = zf.read(cname)
                    chdr = struct.unpack_from(builder.CHUNK_HEADER_FMT, cbytes, 0)
                    self.assertEqual(chdr[0], builder.CHUNK_MAGIC)
                    self.assertEqual(chdr[1], builder.BINARY_VERSION)
                    self.assertEqual(chdr[19], len(cbytes))


if __name__ == "__main__":
    unittest.main()
