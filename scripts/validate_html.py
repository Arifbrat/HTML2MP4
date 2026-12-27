#!/usr/bin/env python3
"""Static validation for the bundled HTML2MP4 player."""
from __future__ import annotations

from collections import Counter
from html.parser import HTMLParser
from pathlib import Path
import re
import subprocess
import sys
import tempfile


ROOT = Path(__file__).resolve().parents[1]
HTML = ROOT / "app" / "src" / "main" / "assets" / "index.html"


class IdCollector(HTMLParser):
    def __init__(self) -> None:
        super().__init__(convert_charrefs=True)
        self.ids: list[str] = []
        self.file_inputs: list[dict[str, str]] = []

    def handle_starttag(self, tag: str, attrs: list[tuple[str, str | None]]) -> None:
        values = {key: value or "" for key, value in attrs}
        if values.get("id"):
            self.ids.append(values["id"])
        if tag.lower() == "input" and values.get("type", "").lower() == "file":
            self.file_inputs.append(values)


def main() -> int:
    if not HTML.is_file():
        print(f"ERROR: bundled HTML missing: {HTML}", file=sys.stderr)
        return 1

    source = HTML.read_text(encoding="utf-8")
    parser = IdCollector()
    parser.feed(source)
    parser.close()

    duplicates = [key for key, count in Counter(parser.ids).items() if count > 1]
    if duplicates:
        print("ERROR: duplicate HTML ids: " + ", ".join(sorted(duplicates)), file=sys.stderr)
        return 1

    required_ids = {
        "setupModal", "startShowBtn", "audioInput", "coverInput",
        "bgInput", "lrcInput", "formatGroup", "player", "audio",
    }
    missing = sorted(required_ids.difference(parser.ids))
    if missing:
        print("ERROR: required player elements missing: " + ", ".join(missing), file=sys.stderr)
        return 1

    required_bridges = (
        "AndroidRecorder.startRecording()",
        "AndroidRecorder.setOutputFormat(formatMode)",
        "window.addEventListener('androidrecorderstatus'",
    )
    for token in required_bridges:
        if token not in source:
            print(f"ERROR: native recording integration missing: {token}", file=sys.stderr)
            return 1

    scripts = re.findall(r"<script\\b[^>]*>([\\s\\S]*?)</script\\s*>", source, re.IGNORECASE)
    if not scripts:
        print("ERROR: no inline JavaScript found", file=sys.stderr)
        return 1

    with tempfile.TemporaryDirectory(prefix="html2mp4-check-") as temp:
        for index, code in enumerate(scripts):
            path = Path(temp) / f"inline-{index}.js"
            path.write_text(code, encoding="utf-8")
            result = subprocess.run(["node", "--check", str(path)], capture_output=True, text=True)
            if result.returncode:
                print(result.stderr or result.stdout, file=sys.stderr)
                return result.returncode

    print(
        f"OK: HTML parsed; {len(parser.ids)} unique ids; "
        f"{len(parser.file_inputs)} file inputs; {len(scripts)} JavaScript block(s) syntax-valid."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
