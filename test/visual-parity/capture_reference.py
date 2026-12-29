#!/usr/bin/env python3
"""Render a local HTML reference in Chromium and capture a named UI state.

This is a convenient desktop baseline. Strict device parity should compare two
captures made on the SAME Android device and display pipeline.
"""
from __future__ import annotations

import argparse
import asyncio
import hashlib
import json
from pathlib import Path

from playwright.async_api import async_playwright


async def main() -> int:
    parser = argparse.ArgumentParser(description="Capture a reference screenshot from HTML.")
    parser.add_argument("html", type=Path, help="Path to the original HTML file")
    parser.add_argument("--state", choices=("settings", "player"), default="settings")
    parser.add_argument(
        "--output", type=Path,
        default=Path("test/visual-parity/results/html-reference.png"),
    )
    parser.add_argument("--width", type=int, default=393, help="CSS viewport width")
    parser.add_argument("--height", type=int, default=873, help="CSS viewport height")
    parser.add_argument("--dpr", type=float, default=2.75, help="Device pixel ratio")
    parser.add_argument("--settle-ms", type=int, default=1800)
    parser.add_argument("--chromium", type=Path, help="Optional path to Chromium executable")
    args = parser.parse_args()

    if not args.html.is_file():
        parser.error(f"HTML file not found: {args.html}")
    if args.width < 1 or args.height < 1 or args.dpr <= 0:
        parser.error("Viewport dimensions and DPR must be positive.")
    if args.settle_ms < 0:
        parser.error("--settle-ms cannot be negative.")

    source = args.html.read_bytes()
    html = source.decode("utf-8-sig")
    args.output.parent.mkdir(parents=True, exist_ok=True)
    metadata_path = args.output.with_suffix(".json")

    async with async_playwright() as playwright:
        launch_options = {
            "headless": True,
            "args": [
                "--no-sandbox",
                "--enable-webgl",
                "--use-gl=angle",
                "--use-angle=swiftshader",
                "--disable-dev-shm-usage",
            ],
        }
        if args.chromium:
            launch_options["executable_path"] = str(args.chromium)
        browser = await playwright.chromium.launch(**launch_options)
        context = await browser.new_context(
            viewport={"width": args.width, "height": args.height},
            device_scale_factor=args.dpr,
            is_mobile=True,
            has_touch=True,
        )
        page = await context.new_page()
        await page.set_content(html, wait_until="networkidle", timeout=90000)
        await page.evaluate("document.fonts.ready")

        if args.state == "player":
            close_button = page.locator("#setupCloseBtn")
            if await close_button.count() != 0 and await close_button.is_visible():
                await close_button.click()
        await page.wait_for_timeout(args.settle_ms)
        await page.screenshot(path=str(args.output), full_page=False, animations="allow")

        metadata = {
            "html_path": str(args.html),
            "html_sha256": hashlib.sha256(source).hexdigest(),
            "state": args.state,
            "css_viewport": {"width": args.width, "height": args.height},
            "device_scale_factor": args.dpr,
            "screenshot_size_px": await page.evaluate(
                "({width: document.documentElement.clientWidth * devicePixelRatio, "
                "height: document.documentElement.clientHeight * devicePixelRatio})"
            ),
            "user_agent": await page.evaluate("navigator.userAgent"),
            "document_classes": await page.evaluate(
                "({html: document.documentElement.className, body: document.body.className})"
            ),
            "note": "Desktop Chromium baseline only; use same-device Android captures for strict parity.",
        }
        metadata_path.write_text(
            json.dumps(metadata, ensure_ascii=False, indent=2), encoding="utf-8"
        )
        await browser.close()

    print(f"Screenshot: {args.output}")
    print(f"Metadata:   {metadata_path}")
    return 0


if __name__ == "__main__":
    raise SystemExit(asyncio.run(main()))
