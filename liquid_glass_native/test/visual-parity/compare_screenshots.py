#!/usr/bin/env python3
"""Strict pixel-by-pixel PNG comparison for HTML and native Android screenshots."""
from __future__ import annotations

import argparse
import json
import math
import sys
from pathlib import Path

import numpy as np
from PIL import Image


def load_rgba(path: Path) -> np.ndarray:
    with Image.open(path) as image:
        return np.asarray(image.convert("RGBA"), dtype=np.uint8)


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Compare two screenshots without resizing, cropping or alignment."
    )
    parser.add_argument("reference", type=Path, help="HTML reference PNG")
    parser.add_argument("actual", type=Path, help="Kotlin/native PNG")
    parser.add_argument("--out-dir", type=Path, default=Path("visual-parity-results"))
    parser.add_argument(
        "--tolerance", type=int, default=0,
        help="Maximum per-channel difference considered equal (default: 0, exact pixels)."
    )
    parser.add_argument(
        "--amplify", type=int, default=4,
        help="Amplification factor for the generated difference image (default: 4)."
    )
    args = parser.parse_args()

    if not args.reference.is_file() or not args.actual.is_file():
        parser.error("Both screenshot files must exist.")
    if not 0 <= args.tolerance <= 255:
        parser.error("--tolerance must be between 0 and 255.")
    if args.amplify < 1:
        parser.error("--amplify must be at least 1.")

    args.out_dir.mkdir(parents=True, exist_ok=True)
    reference = load_rgba(args.reference)
    actual = load_rgba(args.actual)

    report: dict[str, object] = {
        "reference": str(args.reference),
        "actual": str(args.actual),
        "reference_size": [int(reference.shape[1]), int(reference.shape[0])],
        "actual_size": [int(actual.shape[1]), int(actual.shape[0])],
        "tolerance_per_channel": args.tolerance,
        "strict_pixel_match": False,
    }

    if reference.shape != actual.shape:
        report["error"] = "Image dimensions differ. No automatic resize or crop was applied."
        report_path = args.out_dir / "report.json"
        report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
        print(json.dumps(report, ensure_ascii=False, indent=2))
        print(f"Report: {report_path}", file=sys.stderr)
        return 2

    delta = np.abs(reference.astype(np.int16) - actual.astype(np.int16))
    max_delta = delta.max(axis=2)
    changed = max_delta > args.tolerance
    pixel_count = int(changed.size)
    changed_count = int(np.count_nonzero(changed))
    channel_mae = delta.mean(axis=(0, 1))
    mae = float(delta.mean())
    rmse = float(np.sqrt(np.mean(np.square(delta.astype(np.float64)))))
    mse = rmse * rmse
    psnr = None if mse == 0 else 20.0 * math.log10(255.0 / rmse)

    report.update({
        "pixel_count": pixel_count,
        "matching_pixels": pixel_count - changed_count,
        "different_pixels": changed_count,
        "different_pixel_percent": 100.0 * changed_count / pixel_count,
        "exact_match_percent": 100.0 * (pixel_count - int(np.count_nonzero(max_delta))) / pixel_count,
        "mean_absolute_error_rgba": mae,
        "mean_absolute_error_per_channel_rgba": [float(v) for v in channel_mae],
        "root_mean_square_error": rmse,
        "maximum_channel_error": int(delta.max()),
        "psnr_db": psnr,
        "strict_pixel_match": changed_count == 0,
    })

    # Red marks every pixel that differs beyond the chosen per-channel tolerance.
    diff = np.zeros_like(reference)
    diff[..., 0] = np.where(changed, 255, np.minimum(255, max_delta * args.amplify)).astype(np.uint8)
    diff[..., 1] = np.where(changed, 0, np.minimum(255, max_delta * args.amplify)).astype(np.uint8)
    diff[..., 2] = np.where(changed, 0, np.minimum(255, max_delta * args.amplify)).astype(np.uint8)
    diff[..., 3] = 255
    Image.fromarray(diff, mode="RGBA").save(args.out_dir / "difference.png")

    # A 50/50 overlay is useful for locating alignment and layout shifts.
    overlay = ((reference.astype(np.uint16) + actual.astype(np.uint16)) // 2).astype(np.uint8)
    Image.fromarray(overlay, mode="RGBA").save(args.out_dir / "overlay.png")

    report_path = args.out_dir / "report.json"
    report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2, allow_nan=False), encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False, indent=2, allow_nan=False))
    print(f"Difference image: {args.out_dir / 'difference.png'}")
    print(f"Overlay image:    {args.out_dir / 'overlay.png'}")
    print(f"Report:           {report_path}")
    return 0 if changed_count == 0 else 1


if __name__ == "__main__":
    raise SystemExit(main())
