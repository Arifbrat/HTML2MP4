from __future__ import annotations

import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from PIL import Image
from compare_render_batch import aggregate_metrics, compare_batch


class CompareRenderBatchTests(unittest.TestCase):
    def small_manifest(self) -> dict:
        return {
            "capture_contract": {
                "stages": ["precodec_rgba"],
                "pair_path_template": "{stage}/{renderer}/{scene_id}/{output_id}.png",
            },
            "scenes": [{"id": "tiny_scene"}],
            "outputs": [{"id": "8x6", "width": 8, "height": 6}],
        }

    def test_batch_compares_exact_pixels_without_resizing_and_writes_diff(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            reference = root / "precodec_rgba/chromium/tiny_scene/8x6.png"
            native = root / "precodec_rgba/native/tiny_scene/8x6.png"
            reference.parent.mkdir(parents=True)
            native.parent.mkdir(parents=True)
            Image.new("RGBA", (8, 6), (0, 0, 0, 255)).save(reference)
            image = Image.new("RGBA", (8, 6), (0, 0, 0, 255))
            image.putpixel((3, 2), (20, 0, 0, 255))
            image.save(native)
            diff_dir = root / "diffs"
            result = compare_batch(self.small_manifest(), root, "precodec_rgba", diff_dir=diff_dir)
            self.assertEqual("complete", result["status"])
            self.assertEqual(1, result["completed_pairs"])
            self.assertEqual(1, result["aggregate"]["exact_changed_pixels"])
            self.assertEqual(48, result["aggregate"]["total_pixels"])
            self.assertEqual(1, result["pairs"][0]["metrics"]["exact_changed_pixels"])
            self.assertTrue((diff_dir / "tiny_scene--8x6.png").is_file())

    def test_alpha_only_difference_is_preserved_in_heatmap_png(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            reference = root / "precodec_rgba/chromium/tiny_scene/8x6.png"
            native = root / "precodec_rgba/native/tiny_scene/8x6.png"
            reference.parent.mkdir(parents=True)
            native.parent.mkdir(parents=True)
            Image.new("RGBA", (8, 6), (20, 30, 40, 255)).save(reference)
            Image.new("RGBA", (8, 6), (20, 30, 40, 200)).save(native)
            diff_dir = root / "diffs"
            result = compare_batch(self.small_manifest(), root, "precodec_rgba", diff_dir=diff_dir)
            self.assertEqual(48, result["aggregate"]["exact_changed_pixels"])
            with Image.open(diff_dir / "tiny_scene--8x6.png") as heatmap:
                self.assertEqual("RGB", heatmap.mode)
                self.assertEqual((220, 220, 220), heatmap.getpixel((0, 0)))

    def test_missing_capture_pair_is_reported_as_incomplete(self) -> None:
        with tempfile.TemporaryDirectory() as temporary:
            result = compare_batch(self.small_manifest(), Path(temporary), "precodec_rgba")
            self.assertEqual("incomplete", result["status"])
            self.assertEqual(1, result["expected_pairs"])
            self.assertEqual(0, result["completed_pairs"])
            self.assertEqual(2, len(result["missing_files"]))

    def test_aggregate_uses_pixel_weighted_error_metrics(self) -> None:
        pairs = [
            {"metrics": {"pixels": 4, "mae": 10.0, "rmse": 10.0, "exact_changed_pixels": 1,
                         "changed_pixels": 1, "edge_changed_pixels": 1, "exact_match": False,
                         "max_channel_error": 20, "ssim_global": 0.9, "ssim_local_min": 0.8,
                         "ssim_local_mean": 0.85, "edge_mae": 2.0}},
            {"metrics": {"pixels": 12, "mae": 0.0, "rmse": 0.0, "exact_changed_pixels": 0,
                         "changed_pixels": 0, "edge_changed_pixels": 0, "exact_match": True,
                         "max_channel_error": 0, "ssim_global": 1.0, "ssim_local_min": 1.0,
                         "ssim_local_mean": 1.0, "edge_mae": 0.0}},
        ]
        result = aggregate_metrics(pairs)
        self.assertEqual(16, result["total_pixels"])
        self.assertEqual(1, result["exact_changed_pixels"])
        self.assertEqual(1, result["exact_match_frames"])
        self.assertAlmostEqual(2.5, result["mae"], places=6)
        self.assertAlmostEqual(5.0, result["rmse"], places=6)


if __name__ == "__main__":
    unittest.main()
