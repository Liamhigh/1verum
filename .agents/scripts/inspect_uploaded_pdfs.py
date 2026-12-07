#!/usr/bin/env python3
"""Extract page-indexed PDF text and render selected pages for review."""

import argparse
import json
from pathlib import Path

import fitz


def parse_pages(value: str) -> list[int]:
    if not value:
        return []
    return [int(item.strip()) for item in value.split(",") if item.strip()]


def inspect_pdf(
    label: str,
    path: Path,
    output: Path,
    render_pages: list[int],
) -> dict:
    document = fitz.open(path)
    page_index = []
    text_path = output / f"{label}.txt"
    with text_path.open("w", encoding="utf-8") as text_file:
        for page_number, page in enumerate(document):
            text = page.get_text("text")
            text_file.write(f"\n\n===== {label.upper()} PAGE {page_number + 1} =====\n")
            text_file.write(text)
            page_index.append({
                "page": page_number + 1,
                "text_chars": len(text),
                "image_count": len(page.get_images(full=True)),
                "text_start": " ".join(text.split())[:320],
            })
            if page_number in render_pages:
                image = page.get_pixmap(matrix=fitz.Matrix(2, 2), alpha=False)
                image.save(output / f"{label}-page-{page_number + 1:03d}.png")
    return {
        "file": str(path),
        "pages": document.page_count,
        "metadata": document.metadata,
        "page_index": page_index,
        "text_path": str(text_path),
    }


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--report", required=True, type=Path)
    parser.add_argument("--evidence", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--render-report", default="0,1")
    parser.add_argument("--render-evidence", default="0")
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    result = {
        "report": inspect_pdf("report", args.report, args.output, parse_pages(args.render_report)),
        "evidence": inspect_pdf("evidence", args.evidence, args.output, parse_pages(args.render_evidence)),
    }
    (args.output / "index.json").write_text(
        json.dumps(result, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )
    print(json.dumps({
        key: {
            "pages": value["pages"],
            "text_path": value["text_path"],
            "indexed_pages": len(value["page_index"]),
        }
        for key, value in result.items()
    }, indent=2))


if __name__ == "__main__":
    main()
