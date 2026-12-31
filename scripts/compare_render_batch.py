#!/usr/bin/env python3
"""Batch-compare all Chromium/native PNG pairs described by parity_scenarios.json."""
from __future__ import annotations

import argparse
import json
import math
from pathlib import Path
from typing import Any

from PIL import ImageEnhance

from compare_render_frames import compare_files


def aggregate_metrics(entries: list[dict[str, Any]], channels: int = 4) -> dict[str, Any]:
    if not entries:
        raise ValueError("At least one completed image pair is required.")
    if channels not in (3, 4):
        raise ValueError("channels must be 3 or 4.")
    total_pixels = sum(entry["metrics"]["pixels"] for entry in entries)
    if total_pixels <= 0:
        raise ValueError("Aggregate comparison contains no pixels.")
    channel_pixels = total_pixels * channels
    mae = sum(entry["metrics"]["mae"] * entry["metrics"]["pixels"] for entry in entries) / total_pixels
    mse = sum(entry["metrics"]["rmse"] ** 2 * entry["metrics"]["pixels"] for entry in entries) / total_pixels
    rmse = math.sqrt(mse)
    exact_changed = sum(entry["metrics"]["exact_changed_pixels"] for entry in entries)
    changed = sum(entry["metrics"]["changed_pixels"] for entry in entries)
    edge_changed = sum(entry["metrics"]["edge_changed_pixels"] for entry in entries)
    psnr = None if rmse == 0.0 else 20.0 * math.log10(255.0 / rmse)
    global_ssim = [entry["metrics"]["ssim_global"] for entry in entries]
    local_min = [entry["metrics"]["ssim_local_min"] for entry in entries]
    local_mean = [entry["metrics"]["ssim_local_mean"] for entry in entries]
    return {
        "total_pixels": total_pixels,
        "exact_changed_pixels": exact_changed,
        "changed_pixels": changed,
        "changed_percent": changed / total_pixels * 100.0,
        "exact_match_frames": sum(bool(entry["metrics"]["exact_match"]) for entry in entries),
        "frame_count": len(entries),
        "mae": mae,
        "rmse": rmse,
        "max_channel_error": max(entry["metrics"]["max_channel_error"] for entry in entries),
        "psnr_db": psnr,
        "ssim_global_mean": sum(global_ssim) / len(global_ssim),
        "ssim_global_min": min(global_ssim),
        "ssim_local_mean": sum(local_mean) / len(local_mean),
        "ssim_local_min": min(local_min),
        "edge_changed_pixels": edge_changed,
        "edge_changed_percent": edge_changed / total_pixels * 100.0,
        "edge_mae_mean": sum(entry["metrics"]["edge_mae"] for entry in entries) / len(entries),
    }


def compare_batch(
    manifest: dict[str, Any],
    captures_root: Path,
    stage: str,
    *,
    changed_threshold: int = 0,
    ignore_alpha: bool = False,
    window_size: int = 64,
    diff_dir: Path | None = None,
) -> dict[str, Any]:
    contract = manifest["capture_contract"]
    if stage not in contract["stages"]:
        raise ValueError(f"Unsupported capture stage: {stage}")
    template = contract["pair_path_template"]
    expected_pairs = len(manifest["scenes"]) * len(manifest["outputs"])
    paths: list[tuple[str, str, Path, Path, tuple[int, int]]] = []
    missing: list[str] = []
    for scene in manifest["scenes"]:
        for output in manifest["outputs"]:
            fields = {"stage": stage, "scene_id": scene["id"], "output_id": output["id"]}
            reference = captures_root / template.format(renderer="chromium", **fields)
            native = captures_root / template.format(renderer="native", **fields)
            expected = (output["width"], output["height"])
            paths.append((scene["id"], output["id"], reference, native, expected))
            for image_path in (reference, native):
                if not image_path.is_file():
                    missing.append(image_path.as_posix())
    if missing:
        return {
            "status": "incomplete",
            "stage": stage,
            "expected_pairs": expected_pairs,
            "completed_pairs": 0,
            "missing_files": missing,
            "pairs": [],
        }

    results: list[dict[str, Any]] = []
    if diff_dir is not None:
        diff_dir.mkdir(parents=True, exist_ok=True)
    for scene_id, output_id, reference, native, expected_size in paths:
        metrics, diff = compare_files(
            reference, native,
            ignore_alpha=ignore_alpha,
            changed_threshold=changed_threshold,
            expected_size=expected_size,
            window_size=window_size,
        )
        if diff_dir is not None:
            ImageEnhance.Brightness(diff).enhance(4.0).save(diff_dir / f"{scene_id}--{output_id}.png")
        results.append({
            "scene_id": scene_id,
            "output_id": output_id,
            "width": metrics["width"],
            "height": metrics["height"],
            "reference": reference.as_posix(),
            "native": native.as_posix(),
            "metrics": metrics,
        })

    return {
        "status": "complete",
        "stage": stage,
        "expected_pairs": expected_pairs,
        "completed_pairs": len(results),
        "aggregate": aggregate_metrics(results, channels=3 if ignore_alpha else 4),
        "pairs": results,
    }


def json_safe(value: Any) -> Any:
    if isinstance(value, float) and not math.isfinite(value):
        return "Infinity" if value > 0 else ("-Infinity" if value < 0 else None)
    if isinstance(value, dict):
        return {key: json_safe(item) for key, item in value.items()}
    if isinstance(value, list):
        return [json_safe(item) for item in value]
    return value


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--manifest", type=Path, default=Path(__file__).with_name("parity_scenarios.json"))
    parser.add_argument("--captures-root", type=Path, default=Path("captures"))
    parser.add_argument("--stage", required=True, choices=("precodec_rgba", "mp4_decoded_rgba"))
    parser.add_argument("--report", type=Path, help="Write the JSON comparison report.")
    parser.add_argument("--diff-dir", type=Path, help="Write per-pair difference PNGs.")
    parser.add_argument("--changed-threshold", type=int, default=0)
    parser.add_argument("--ignore-alpha", action="store_true")
    parser.add_argument("--ssim-window", type=int, default=64)
    args = parser.parse_args()
    if not 0 <= args.changed_threshold <= 255 or args.ssim_window <= 0:
        parser.error("changed threshold must be 0..255 and SSIM window must be positive.")
    try:
        from validate_parity_manifest import load_manifest, validate_manifest
        manifest = load_manifest(args.manifest)
        validate_manifest(manifest)
        report = compare_batch(
            manifest, args.captures_root, args.stage,
            changed_threshold=args.changed_threshold,
            ignore_alpha=args.ignore_alpha,
            window_size=args.ssim_window,
            diff_dir=args.diff_dir,
        )
    except (ValueError, OSError, KeyError) as error:
        parser.exit(1, f"ERROR: {error}\n")
    rendered = json.dumps(json_safe(report), indent=2, ensure_ascii=False, allow_nan=False) + "\n"
    if args.report:
        args.report.parent.mkdir(parents=True, exist_ok=True)
        args.report.write_text(rendered, encoding="utf-8")
    print(rendered, end="")
    return 0 if report["status"] == "complete" else 2


if __name__ == "__main__":
    raise SystemExit(main())
