#!/usr/bin/env python3
"""Validate the fixed Chromium/native frame-capture matrix."""
from __future__ import annotations

import hashlib
import json
import math
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_MANIFEST = Path(__file__).with_name("parity_scenarios.json")
EXPECTED_OUTPUTS = {
    "720x1280": (720, 1280),
    "1080x1920": (1080, 1920),
    "1280x720": (1280, 720),
    "1920x1080": (1920, 1080),
}
EXPECTED_SCENES = {
    "classic_idle", "classic_playing", "transport_ripple", "seek_midpoint",
    "volume_muted", "adaptive_cover_tint", "background_image", "background_video",
    "lrc_initial_line", "lrc_word_progress", "lrc_exit_flip", "lrc_multiline_wrap",
    "lrc_blur_depth", "intro_gather", "intro_open", "intro_dissolve_end",
    "fallback_intro", "outro_rings", "outro_cta", "silent_tail_fade",
}
EXPECTED_STAGES = {"precodec_rgba", "mp4_decoded_rgba"}


def load_manifest(path: Path = DEFAULT_MANIFEST) -> dict[str, Any]:
    try:
        value = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as error:
        raise ValueError(f"Could not read parity manifest {path}: {error}") from error
    if not isinstance(value, dict):
        raise ValueError("Parity manifest root must be a JSON object.")
    return value


def validate_manifest(data: dict[str, Any], root: Path = ROOT) -> dict[str, int]:
    if data.get("schema_version") != 1:
        raise ValueError("Unsupported parity manifest schema_version.")
    reference = data.get("reference")
    if not isinstance(reference, dict):
        raise ValueError("Manifest reference must be an object.")
    relative_reference = Path(str(reference.get("path", "")))
    if relative_reference.is_absolute() or ".." in relative_reference.parts:
        raise ValueError("Reference path must stay inside the repository root.")
    reference_path = root / relative_reference
    if not reference_path.is_file():
        raise ValueError(f"Reference file does not exist: {reference_path}")
    actual_sha256 = hashlib.sha256(reference_path.read_bytes()).hexdigest()
    if actual_sha256 != reference.get("sha256"):
        raise ValueError(
            "Reference SHA-256 mismatch: "
            f"expected {reference.get('sha256')}, got {actual_sha256}."
        )

    outputs = data.get("outputs")
    if not isinstance(outputs, list):
        raise ValueError("Manifest outputs must be a list.")
    output_ids = [item.get("id") for item in outputs if isinstance(item, dict)]
    if len(output_ids) != len(outputs) or len(set(output_ids)) != len(output_ids):
        raise ValueError("Output entries must be objects with unique IDs.")
    if set(output_ids) != set(EXPECTED_OUTPUTS):
        raise ValueError("The matrix must contain exactly the four required output sizes.")
    for output in outputs:
        output_id = output["id"]
        width, height = EXPECTED_OUTPUTS[output_id]
        viewport = output.get("viewport")
        dpr = output.get("dpr")
        if output.get("width") != width or output.get("height") != height:
            raise ValueError(f"{output_id}: output dimensions do not match the required matrix.")
        if not isinstance(viewport, dict):
            raise ValueError(f"{output_id}: viewport must be an object.")
        vw, vh = viewport.get("width"), viewport.get("height")
        if any(type(value) is not int or value <= 0 for value in (vw, vh)):
            raise ValueError(f"{output_id}: viewport dimensions must be positive integers.")
        if type(dpr) not in (int, float) or not math.isfinite(dpr) or dpr <= 0:
            raise ValueError(f"{output_id}: DPR must be a positive finite number.")
        if vw * dpr != width or vh * dpr != height:
            raise ValueError(f"{output_id}: viewport × DPR must equal the output dimensions.")

    scenes = data.get("scenes")
    if not isinstance(scenes, list):
        raise ValueError("Manifest scenes must be a list.")
    scene_ids = [item.get("id") for item in scenes if isinstance(item, dict)]
    if len(scene_ids) != len(scenes) or len(set(scene_ids)) != len(scene_ids):
        raise ValueError("Scene entries must be objects with unique IDs.")
    if set(scene_ids) != EXPECTED_SCENES:
        raise ValueError(
            "Scene inventory mismatch; missing=" + repr(sorted(EXPECTED_SCENES - set(scene_ids))) +
            ", extra=" + repr(sorted(set(scene_ids) - EXPECTED_SCENES)) + "."
        )
    duration = data.get("sequence_duration_sec")
    if type(duration) not in (int, float) or not math.isfinite(duration) or duration <= 0:
        raise ValueError("sequence_duration_sec must be a positive finite number.")
    anchors = data.get("time_anchors")
    if not isinstance(anchors, dict) or not anchors:
        raise ValueError("time_anchors must declare timeline formulas.")
    for scene in scenes:
        if not isinstance(scene.get("feature_atom"), str) or not scene["feature_atom"].strip():
            raise ValueError(f"{scene['id']}: feature_atom is required.")
        if not isinstance(scene.get("fixture_profile"), str) or not scene["fixture_profile"].strip():
            raise ValueError(f"{scene['id']}: fixture_profile is required.")
        if "time_sec" in scene:
            value = scene["time_sec"]
            if type(value) not in (int, float) or not math.isfinite(value) or value < 0:
                raise ValueError(f"{scene['id']}: time_sec must be non-negative and finite.")
        else:
            if scene.get("time_anchor") not in anchors:
                raise ValueError(f"{scene['id']}: unknown time_anchor {scene.get('time_anchor')!r}.")
            offset = scene.get("offset_sec", 0.0)
            if type(offset) not in (int, float) or not math.isfinite(offset) or offset < 0:
                raise ValueError(f"{scene['id']}: offset_sec must be non-negative and finite.")

    contract = data.get("capture_contract")
    if not isinstance(contract, dict):
        raise ValueError("capture_contract must be an object.")
    stages = contract.get("stages")
    if not isinstance(stages, list) or set(stages) != EXPECTED_STAGES or len(stages) != 2:
        raise ValueError("Capture stages must include precodec_rgba and mp4_decoded_rgba exactly once.")
    if contract.get("renderers") != ["chromium", "native"]:
        raise ValueError("Capture renderers must be [chromium, native].")
    if contract.get("image_mode") != "RGBA" or contract.get("color_space") != "sRGB":
        raise ValueError("Capture contract must use RGBA sRGB images.")
    if contract.get("resize_images") is not False or contract.get("compare_all_pixels") is not True:
        raise ValueError("Capture contract must compare all pixels and forbid resizing.")
    template = contract.get("pair_path_template")
    required_tokens = ("stage", "renderer", "scene_id", "output_id")
    if not isinstance(template, str) or any("{" + token + "}" not in template for token in required_tokens):
        raise ValueError("pair_path_template must include stage, renderer, scene_id and output_id.")
    pair_count = len(scenes) * len(outputs)
    return {
        "scenes": len(scenes),
        "outputs": len(outputs),
        "pairs_per_stage": pair_count,
        "stages": len(stages),
        "total_pairs": pair_count * len(stages),
        "image_files": pair_count * len(stages) * 2,
    }


def main() -> int:
    try:
        counts = validate_manifest(load_manifest())
    except ValueError as error:
        print("ERROR: " + str(error))
        return 1
    print(
        f"Parity capture matrix valid: {counts['scenes']} scenes × {counts['outputs']} outputs = "
        f"{counts['pairs_per_stage']} pairs per stage; {counts['stages']} stages = "
        f"{counts['total_pairs']} image pairs ({counts['image_files']} PNG files)."
    )
    print("Reference is SHA-256 pinned; full-resolution RGBA comparison forbids resizing.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
