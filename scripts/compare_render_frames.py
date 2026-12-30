#!/usr/bin/env python3
"""Compare two PNG render frames without resizing either image.

Requires Pillow: python3 -m pip install Pillow
"""
from __future__ import annotations

import argparse
import json
import math
from pathlib import Path
from typing import Any

from PIL import Image, ImageChops, ImageStat

EXPECTED_SIZES = ((720, 1280), (1080, 1920), (1280, 720), (1920, 1080))


def _global_ssim(channel_a: Image.Image, channel_b: Image.Image) -> float:
    """Global per-channel SSIM (not windowed/local SSIM)."""
    stats_a = ImageStat.Stat(channel_a)
    stats_b = ImageStat.Stat(channel_b)
    mean_a = stats_a.mean[0]
    mean_b = stats_b.mean[0]
    variance_a = max(0.0, stats_a.stddev[0] ** 2)
    variance_b = max(0.0, stats_b.stddev[0] ** 2)
    # Var(X - Y) = Var(X) + Var(Y) - 2 Cov(X, Y). Use RMS of
    # the absolute difference because squaring removes the sign.
    difference_rms = ImageStat.Stat(ImageChops.difference(channel_a, channel_b)).rms[0]
    covariance = (
        (stats_a.rms[0] ** 2 + stats_b.rms[0] ** 2 - difference_rms ** 2) * 0.5
        - mean_a * mean_b
    )
    c1 = (0.01 * 255.0) ** 2
    c2 = (0.03 * 255.0) ** 2
    numerator = (2.0 * mean_a * mean_b + c1) * (2.0 * covariance + c2)
    denominator = (mean_a * mean_a + mean_b * mean_b + c1) * (variance_a + variance_b + c2)
    return numerator / denominator if denominator else 1.0


def _compare_converted(
    a: Image.Image,
    b: Image.Image,
    *,
    changed_threshold: int = 0,
) -> dict[str, Any]:
    """Compare images already converted to the same RGB/RGBA mode."""
    if a.size != b.size:
        raise ValueError(
            f"Image sizes differ: reference={a.size}, rendered={b.size}; resizing is disabled."
        )
    if a.mode != b.mode or a.mode not in ("RGB", "RGBA"):
        raise ValueError("Preconverted images must use the same RGB or RGBA mode.")
    if not 0 <= changed_threshold <= 255:
        raise ValueError("changed_threshold must be between 0 and 255")

    diff = ImageChops.difference(a, b)
    channels_a = a.split()
    channels_b = b.split()
    diff_channels = diff.split()
    channel_stats = ImageStat.Stat(diff)

    channel_count = len(diff_channels)
    mae = sum(channel_stats.mean) / channel_count
    mse = sum(value * value for value in channel_stats.rms) / channel_count
    psnr = math.inf if mse == 0.0 else 10.0 * math.log10((255.0 * 255.0) / mse)

    max_channel = diff_channels[0]
    for channel in diff_channels[1:]:
        max_channel = ImageChops.lighter(max_channel, channel)
    histogram = max_channel.histogram()
    changed_pixels = sum(histogram[changed_threshold + 1:])
    exact_changed_pixels = sum(histogram[1:])
    total_pixels = a.width * a.height
    global_ssim = sum(
        _global_ssim(x, y) for x, y in zip(channels_a, channels_b)
    ) / channel_count

    return {
        "width": a.width,
        "height": a.height,
        "pixels": total_pixels,
        "exact_match": exact_changed_pixels == 0,
        "exact_changed_pixels": exact_changed_pixels,
        "changed_pixels": changed_pixels,
        "changed_percent": (changed_pixels / total_pixels) * 100.0,
        "mae": mae,
        "rmse": math.sqrt(mse),
        "max_channel_error": max(histogram and [
            max_channel.getpixel((x, y))
            for y in range(a.height)
            for x in range(a.width)
        ] or [0]),
        "psnr_db": psnr,
        "ssim_global": global_ssim,
        "ssim_note": "Global image-level SSIM; not a local/windowed SSIM score.",
    }


def compare_images(
    reference: Image.Image,
    rendered: Image.Image,
    *,
    ignore_alpha: bool = False,
    changed_threshold: int = 0,
) -> dict[str, Any]:
    """Return image-difference metrics. Inputs are never resized."""
    mode = "RGB" if ignore_alpha else "RGBA"
    a = reference.convert(mode)
    b = rendered.convert(mode)
    return _compare_converted(a, b, changed_threshold=changed_threshold)


def compare_files(
    reference_path: Path,
    rendered_path: Path,
    *,
    ignore_alpha: bool = False,
    changed_threshold: int = 0,
    expected_size: tuple[int, int] | None = None,
) -> tuple[dict[str, Any], Image.Image]:
    with Image.open(reference_path) as reference_image, Image.open(rendered_path) as rendered_image:
        reference_image.load()
        rendered_image.load()
        if expected_size and reference_image.size != expected_size:
            raise ValueError(
                f"Expected {expected_size[0]}x{expected_size[1]}, "
                f"got {reference_image.width}x{reference_image.height}."
            )
        mode = "RGB" if ignore_alpha else "RGBA"
        reference = reference_image.convert(mode)
        rendered = rendered_image.convert(mode)
        metrics = _compare_converted(
            reference, rendered, changed_threshold=changed_threshold
        )
        diff = ImageChops.difference(reference, rendered).copy()
        return metrics, diff

def parse_size(value: str) -> tuple[int, int]:
    try:
        width_text, height_text = value.lower().split("x", 1)
        width, height = int(width_text), int(height_text)
    except (ValueError, TypeError) as error:
        raise argparse.ArgumentTypeError(
            "Use WIDTHxHEIGHT, for example 720x1280."
        ) from error
    if width <= 0 or height <= 0:
        raise argparse.ArgumentTypeError("Image dimensions must be positive.")
    return width, height


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("reference", type=Path, help="Reference HTML/Chromium PNG frame")
    parser.add_argument("rendered", type=Path, help="Native renderer PNG frame")
    parser.add_argument(
        "--expect",
        type=parse_size,
        choices=EXPECTED_SIZES,
        help="Require one of the four acceptance-test dimensions",
    )
    parser.add_argument("--ignore-alpha", action="store_true", help="Compare RGB only")
    parser.add_argument(
        "--changed-threshold",
        type=int,
        default=0,
        help="Count a pixel as changed only when max channel error exceeds this value",
    )
    parser.add_argument("--diff-out", type=Path, help="Write a 4x amplified difference image")
    parser.add_argument("--json", action="store_true", help="Print metrics as JSON")
    parser.add_argument(
        "--require-exact",
        action="store_true",
        help="Exit non-zero unless every compared pixel matches",
    )
    args = parser.parse_args()

    try:
        metrics, diff = compare_files(
            args.reference,
            args.rendered,
            ignore_alpha=args.ignore_alpha,
            changed_threshold=args.changed_threshold,
            expected_size=args.expect,
        )
    except (OSError, ValueError) as error:
        parser.error(str(error))

    if args.diff_out:
        heatmap = diff.convert("RGB").point(lambda value: min(255, value * 4))
        args.diff_out.parent.mkdir(parents=True, exist_ok=True)
        heatmap.save(args.diff_out)

    if args.json:
        print(json.dumps(metrics, indent=2, allow_nan=True))
    else:
        print(f"Frame: {metrics['width']}x{metrics['height']}")
        print(
            f"Exact match: {metrics['exact_match']}\n"
            f"Changed pixels: {metrics['changed_pixels']} / {metrics['pixels']} "
            f"({metrics['changed_percent']:.6f}%)"
        )
        print(
            f"MAE: {metrics['mae']:.6f} | RMSE: {metrics['rmse']:.6f} | "
            f"max channel error: {metrics['max_channel_error']}"
        )
        print(
            f"PSNR: {metrics['psnr_db']:.4f} dB | "
            f"global SSIM: {metrics['ssim_global']:.8f}"
        )
        print(metrics["ssim_note"])
        if args.diff_out:
            print(f"Difference image: {args.diff_out}")

    if args.require_exact and not metrics["exact_match"]:
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
