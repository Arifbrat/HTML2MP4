from __future__ import annotations

import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))

from PIL import Image, ImageDraw

from compare_render_frames import compare_images, json_safe, visible_difference_heatmap


class CompareRenderFramesTests(unittest.TestCase):
    def test_identical_images_are_exact(self) -> None:
        image = Image.new("RGBA", (8, 6), (22, 80, 140, 255))
        metrics = compare_images(image, image.copy())
        self.assertTrue(metrics["exact_match"])
        self.assertEqual(0, metrics["changed_pixels"])
        self.assertTrue(metrics["psnr_db"] == float("inf"))
        self.assertAlmostEqual(1.0, metrics["ssim_global"], places=8)

    def test_json_safe_converts_infinite_metrics_before_strict_json_encoding(self) -> None:
        safe = json_safe({"perfect": float("inf"), "nested": [float("-inf"), float("nan"), 1.5]})
        self.assertEqual("Infinity", safe["perfect"])
        self.assertEqual("-Infinity", safe["nested"][0])
        self.assertIsNone(safe["nested"][1])

    def test_difference_heatmap_makes_alpha_only_error_visible(self) -> None:
        diff = Image.new("RGBA", (1, 1), (0, 0, 0, 55))
        heatmap = visible_difference_heatmap(diff)
        self.assertEqual("RGB", heatmap.mode)
        self.assertEqual((220, 220, 220), heatmap.getpixel((0, 0)))

    def test_single_changed_pixel_is_counted_without_resizing(self) -> None:
        reference = Image.new("RGBA", (8, 6), (0, 0, 0, 255))
        rendered = reference.copy()
        rendered.putpixel((3, 2), (16, 0, 0, 255))
        metrics = compare_images(reference, rendered)
        self.assertFalse(metrics["exact_match"])
        self.assertEqual(1, metrics["changed_pixels"])
        self.assertEqual(16, metrics["max_channel_error"])
        self.assertGreater(metrics["psnr_db"], 0.0)

    def test_alpha_can_be_excluded_explicitly(self) -> None:
        reference = Image.new("RGBA", (2, 2), (50, 60, 70, 255))
        rendered = reference.copy()
        rendered.putpixel((0, 0), (50, 60, 70, 0))
        self.assertFalse(compare_images(reference, rendered)["exact_match"])
        self.assertTrue(compare_images(reference, rendered, ignore_alpha=True)["exact_match"])

    def test_dimension_mismatch_is_rejected(self) -> None:
        with self.assertRaisesRegex(ValueError, "resizing is disabled"):
            compare_images(Image.new("RGB", (2, 2)), Image.new("RGB", (3, 2)))

    def test_threshold_does_not_hide_large_channel_error(self) -> None:
        reference = Image.new("RGB", (4, 4), (0, 0, 0))
        rendered = reference.copy()
        rendered.putpixel((1, 1), (2, 0, 0))
        thresholded = compare_images(reference, rendered, changed_threshold=2)
        self.assertEqual(0, thresholded["changed_pixels"])
        self.assertFalse(thresholded["exact_match"])
        self.assertEqual(1, compare_images(reference, rendered, changed_threshold=1)["changed_pixels"])

    def test_local_ssim_and_named_regions_reveal_small_text_mismatch(self) -> None:
        reference = Image.new("RGB", (128, 128), (0, 0, 0))
        rendered = reference.copy()
        ImageDraw.Draw(rendered).rectangle((5, 5, 20, 20), fill=(255, 255, 255))

        metrics = compare_images(
            reference,
            rendered,
            regions={
                "text": [0, 0, 32, 32],
                "unchanged_background": [64, 64, 64, 64],
            },
        )

        self.assertLess(metrics["ssim_local_min"], 1.0)
        self.assertGreater(metrics["ssim_local_mean"], metrics["ssim_local_min"])
        self.assertEqual(4, metrics["ssim_local_windows"])
        self.assertFalse(metrics["regions"]["text"]["exact_match"])
        self.assertTrue(metrics["regions"]["unchanged_background"]["exact_match"])
        self.assertEqual(0, metrics["regions"]["unchanged_background"]["changed_pixels"])

    def test_edge_metrics_detect_shifted_line(self) -> None:
        reference = Image.new("RGB", (32, 32), (0, 0, 0))
        rendered = reference.copy()
        ImageDraw.Draw(reference).line((8, 2, 8, 29), fill=(255, 255, 255), width=1)
        ImageDraw.Draw(rendered).line((9, 2, 9, 29), fill=(255, 255, 255), width=1)

        metrics = compare_images(reference, rendered)
        self.assertGreater(metrics["edge_changed_pixels"], 0)
        self.assertGreater(metrics["edge_mae"], 0.0)

    def test_region_outside_image_bounds_is_rejected(self) -> None:
        image = Image.new("RGB", (8, 8), (0, 0, 0))
        with self.assertRaisesRegex(ValueError, "outside image bounds"):
            compare_images(image, image.copy(), regions={"invalid": [-1, 0, 2, 2]})


if __name__ == "__main__":
    unittest.main()
