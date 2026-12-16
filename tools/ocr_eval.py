#!/usr/bin/env python3
"""Offline smoke benchmark for ScanAI. Requires Tesseract 5, Pillow with RAQM and NumPy.

python tools/ocr_eval.py                             # generate pages and score raw images
python tools/ocr_eval.py --images /tmp/processed      # score processed PNGs with same names
python tools/ocr_eval.py --predictions /tmp/hyp       # score existing UTF-8 .txt predictions
"""
import argparse
import json
import os
from pathlib import Path
import subprocess
import unicodedata

ASSETS = Path(__file__).resolve().parents[1] / "app" / "src" / "main" / "assets"
DEFAULT_DIR = Path("/tmp/scanai-eval")
TEXT = {
    "eng": [
        "The library opens at nine in the morning.",
        "Return your books before the end of May.",
        "Our office is on the second floor.",
        "Keep this receipt for your records.",
        "Invoice number 7291",
        "Total amount 450",
    ],
    "ben": [
        "বাংলা ভাষা আমাদের মাতৃভাষা",
        "সকালে আমরা স্কুলে যাই",
        "আমার প্রিয় বইটি টেবিলে আছে",
        "আজ আকাশে মেঘ আছে",
        "নতুন বই পড়তে ভালো লাগে",
        "মোট টাকা ৪৫০",
    ],
}
CASES = ("clean", "shadow", "skew", "short")


def generate(dest):
    import numpy as np
    from PIL import Image, ImageDraw, ImageFont, features

    if not features.check("raqm"):
        raise RuntimeError("Pillow with libraqm is needed to render Bengali text")
    dest.mkdir(parents=True, exist_ok=True)
    for lang, lines in TEXT.items():
        font = ImageFont.truetype(str(ASSETS / ("latin.ttf" if lang == "eng" else "bengali.ttf")), 47)
        for case in CASES:
            stem = dest / f"{lang}-{case}"
            chosen = lines[-1:] if case == "short" else lines
            image = Image.new("L", (1216, 220 if case == "short" else 730), 245)
            draw = ImageDraw.Draw(image)
            for i, line in enumerate(chosen):
                assert draw.textlength(line, font=font) < image.width - 130
                draw.text((65, 65 + i * 98), line, fill=34, font=font)
            if case == "shadow":
                # Uneven lighting plus low contrast ink and deterministic sensor noise.
                y, x = np.indices((image.height, image.width))
                lighting = 0.45 + 0.55 / (1 + np.exp(-(x - y * 0.6 - 345) / 73))
                noise = np.random.default_rng(42).normal(0, 5, x.shape)
                data = (np.asarray(image) * 0.52 + 112) * lighting + noise
                image = Image.fromarray(np.clip(data, 0, 255).astype(np.uint8))
            if case == "skew":
                angle = -5 if lang == "eng" else 5
                image = image.rotate(angle, resample=Image.Resampling.BICUBIC, expand=True, fillcolor=245)
            image.convert("RGB").save(stem.with_suffix(".png"))
            stem.with_suffix(".txt").write_text("\n".join(chosen) + "\n", encoding="utf-8")


def normalize(text):
    return " ".join(unicodedata.normalize("NFC", text).split())


def edits(a, b):
    row = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        prev, row = row, [i]
        for j, cb in enumerate(b, 1):
            row.append(min(prev[j] + 1, row[-1] + 1, prev[j - 1] + (ca != cb)))
    return row[-1]


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--fixtures", type=Path, default=DEFAULT_DIR)
    source = ap.add_mutually_exclusive_group()
    source.add_argument("--images", type=Path)
    source.add_argument("--predictions", type=Path)
    ap.add_argument("--psm", type=int, default=3)
    ap.add_argument("--output", type=Path, help="Output directory for recognized text and scores.json")
    args = ap.parse_args()
    if not (args.images or args.predictions):
        generate(args.fixtures)
    images = args.images or args.fixtures
    output = args.output or (args.predictions or images) / f"scores-{args.psm}"
    if output.resolve() in [args.fixtures.resolve(), images.resolve()]:
        ap.error("Use a separate output directory to preserve the source files")
    output.mkdir(parents=True, exist_ok=True)
    scores = {}
    for lang in TEXT:
        for case in CASES:
            name = f"{lang}-{case}"
            ref = normalize((args.fixtures / f"{name}.txt").read_text(encoding="utf-8"))
            if args.predictions:
                raw = (args.predictions / f"{name}.txt").read_text(encoding="utf-8")
            else:
                raw = subprocess.run([
                    "tesseract", str(images / f"{name}.png"), "stdout",
                    "--tessdata-dir", str(ASSETS / "tessdata"), "-l", lang, "--psm", str(args.psm)
                ], env={**os.environ, "OMP_THREAD_LIMIT": "1"}, check=True,
                    stdout=subprocess.PIPE, encoding="utf-8").stdout
                (output / f"{name}.txt").write_text(raw, encoding="utf-8")
            errors = edits(ref, normalize(raw))
            scores[name] = {"edits": errors, "characters": len(ref), "cer": errors / len(ref)}
    total = sum(row["characters"] for row in scores.values())
    errors = sum(row["edits"] for row in scores.values())
    scores["total"] = {"edits": errors, "characters": total, "cer": errors / total}
    for name, row in scores.items():
        print(f"{name:12s} {row['edits']:4d}/{row['characters']:4d}  CER {row['cer']:7.2%}")
    (output / "scores.json").write_text(json.dumps(scores, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
