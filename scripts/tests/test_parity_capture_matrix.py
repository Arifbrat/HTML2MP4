from __future__ import annotations

import copy
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from validate_parity_manifest import DEFAULT_MANIFEST, load_manifest, validate_manifest


class ParityCaptureMatrixTests(unittest.TestCase):
    def test_full_matrix_has_all_scene_output_stage_pairs(self) -> None:
        counts = validate_manifest(load_manifest(DEFAULT_MANIFEST))
        self.assertEqual(20, counts["scenes"])
        self.assertEqual(4, counts["outputs"])
        self.assertEqual(80, counts["pairs_per_stage"])
        self.assertEqual(2, counts["stages"])
        self.assertEqual(160, counts["total_pairs"])
        self.assertEqual(320, counts["image_files"])

    def test_viewport_dpr_must_equal_the_native_output_size(self) -> None:
        manifest = copy.deepcopy(load_manifest(DEFAULT_MANIFEST))
        manifest["outputs"][0]["dpr"] = 3
        with self.assertRaisesRegex(ValueError, "viewport × DPR"):
            validate_manifest(manifest)

    def test_unknown_timeline_anchor_is_rejected(self) -> None:
        manifest = copy.deepcopy(load_manifest(DEFAULT_MANIFEST))
        next(scene for scene in manifest["scenes"] if scene["id"] == "outro_cta")["time_anchor"] = "unknown"
        with self.assertRaisesRegex(ValueError, "unknown time_anchor"):
            validate_manifest(manifest)

    def test_missing_scene_is_rejected(self) -> None:
        manifest = copy.deepcopy(load_manifest(DEFAULT_MANIFEST))
        manifest["scenes"].pop()
        with self.assertRaisesRegex(ValueError, "Scene inventory mismatch"):
            validate_manifest(manifest)


if __name__ == "__main__":
    unittest.main()
