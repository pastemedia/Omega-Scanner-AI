#!/usr/bin/env python3
"""Fixed synthetic regression pages for single-block Meitei Mayek OCR.

Run with Tesseract 5.5, NumPy and Pillow with RAQM.
    python tools/mayek_holdout.py generate /tmp/holdout/pages
    python tools/mayek_holdout.py score /tmp/holdout/pages MODEL_DIR OUTPUT_DIR

Keep the text and images out of training. Generate once, then score exactly the
same files across models. Sentences are constructed OCR fixtures, not a corpus
of human-edited prose. These tests use two weights of one font family.
"""
import argparse
import hashlib
from itertools import product
import json
import os
from pathlib import Path
import random
import subprocess

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont, features

from mayek_eval import errors, normalized


SEED = 48033
DIGITS = "꯰꯱꯲꯳꯴꯵꯶꯷꯸꯹"
# Time, actor and verb phrases form unique lines, with no training data input.
WHEN = (
    "ꯉꯔꯥꯡ ꯑꯌꯨꯛꯇꯥ", "ꯑꯌꯨꯛ ꯉꯟꯅꯥ", "ꯅꯨꯡꯊꯤꯜꯗꯥ", "ꯉꯁꯤ ꯑꯌꯨꯛꯇꯥ", "ꯉꯔꯥꯡ",
    "ꯅꯨꯃꯤꯠ ꯑꯃꯗꯥ", "ꯑꯗꯨꯒꯥ", "ꯉꯔꯥꯡ ꯅꯨꯡꯊꯤꯜꯗꯥ", "ꯉꯁꯤ", "",
)
ACTOR = (
    "ꯃꯍꯩꯔꯣꯏꯁꯤꯡꯅꯥ", "ꯑꯩꯒꯤ ꯃꯔꯨꯞꯅꯥ", "ꯑꯩꯈꯣꯏꯅꯥ", "ꯃꯍꯥꯛꯅꯥ", "ꯑꯣꯖꯥ ꯑꯗꯨꯅꯥ",
    "ꯑꯉꯥꯡꯁꯤꯡꯅꯥ", "ꯑꯩꯅꯥ", "ꯑꯩꯒꯤ ꯏꯄꯥꯅꯥ", "ꯃꯈꯣꯏ ꯑꯅꯤꯅꯥ", "ꯅꯨꯄꯤꯃꯆꯥ ꯑꯃꯅꯥ",
    "ꯑꯩꯒꯤ ꯏꯃꯥꯅꯥ", "ꯅꯨꯄꯥꯃꯆꯥ ꯑꯗꯨꯅꯥ", "ꯃꯔꯨꯞ ꯑꯃꯅꯥ", "ꯃꯈꯣꯏꯅꯥ",
)
ACTION = (
    "ꯆꯤꯊꯤ ꯑꯃ ꯏꯈꯤ", "ꯆꯦꯐꯣꯡ ꯑꯗꯨ ꯄꯥꯈꯤ", "ꯑꯔꯤꯕ ꯋꯥꯔꯤ ꯑꯃ ꯇꯥꯈꯤ",
    "ꯃꯤꯇꯩ ꯃꯌꯦꯛ ꯇꯝꯈꯤ", "ꯎꯆꯦꯛ ꯑꯄꯤꯛꯄ ꯑꯃ ꯎꯈꯤ", "ꯄꯥꯎ ꯑꯃ ꯐꯪꯈꯤ",
    "ꯂꯩ ꯑꯉꯧꯕ ꯀꯌꯥ ꯎꯈꯤ", "ꯋꯥꯍꯩ ꯑꯅꯧꯕ ꯀꯌꯥ ꯇꯝꯈꯤ", "ꯂꯥꯏꯔꯤꯛ ꯑꯃ ꯂꯧꯈꯤ",
    "ꯏꯁꯩ ꯑꯃ ꯁꯛꯈꯤ", "ꯏꯁꯤꯡ ꯊꯛꯈꯤ", "ꯆꯥꯛ ꯆꯥꯈꯤ", "ꯎꯍꯩ ꯀꯌꯥ ꯆꯥꯈꯤ",
    "ꯈꯨꯜ ꯑꯗꯨ ꯎꯈꯤ", "ꯂꯩꯀꯣꯜꯗꯥ ꯂꯩ ꯊꯥꯈꯤ", "ꯏꯁꯩ ꯑꯅꯧꯕ ꯑꯃ ꯇꯝꯈꯤ",
    "ꯋꯥꯔꯤ ꯑꯃ ꯏꯈꯤ", "ꯑꯔꯤꯕ ꯂꯥꯏꯔꯤꯛ ꯑꯗꯨ ꯐꯪꯈꯤ", "ꯏꯝꯐꯥꯜꯗꯥ ꯃꯔꯨꯞ ꯑꯃ ꯊꯦꯡꯅꯈꯤ",
    "ꯂꯣꯛꯇꯥꯛ ꯄꯥꯠ ꯎꯈꯤ", "ꯃꯤꯡ ꯑꯗꯨ ꯏꯈꯤ", "ꯌꯨꯃꯗꯥ ꯊꯕꯛ ꯇꯧꯈꯤ",
    "ꯀꯩꯊꯦꯜꯗꯥ ꯉꯥ ꯂꯩꯈꯤ", "ꯀꯥ ꯑꯗꯨ ꯁꯦꯡꯗꯣꯛꯈꯤ", "ꯃꯤꯇꯩꯂꯣꯟꯗꯥ ꯆꯤꯊꯤ ꯏꯈꯤ",
)
SHEETS = {
    "small": (672, 800, (21, 23, 25, 27)),
    "normal": (960, 1140, (31, 35, 40, 44)),
    "full": (1360, 1800, (36, 42, 48, 53)),
}
EFFECTS = ("plain", "blur", "faint", "tilt")
STOCK = (
    ("꯱꯶", "꯲꯷꯹", "꯱꯰꯴"),
    ("꯸꯰", "꯵꯴꯱", "꯳꯷"),
    ("꯴꯹꯶", "꯵꯲", "꯸꯳꯱"),
    ("꯲꯵꯰", "꯷꯷", "꯶꯴꯹"),
    ("꯹꯸", "꯱꯲꯳", "꯳꯹꯵"),
    ("꯶꯱", "꯴꯲꯵", "꯸꯷꯰"),
)


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def sentence(rng, number):
    last = rng.choice(ACTION)
    if number:
        last = rng.choice(("ꯂꯥꯏꯔꯤꯛ", "ꯆꯦ", "ꯀꯣꯂꯣꯝ")) + " " + number + " ꯂꯩꯈꯤ"
    return " ".join(filter(None, (rng.choice(WHEN), rng.choice(ACTOR), last))) + "꯫"


def render(index, band, weight, effect, font_path, seen):
    rng = random.Random(SEED + index)
    width, height, sizes = SHEETS[band]
    size = sizes[(EFFECTS.index(effect) + (weight == "Bold") * 2 + list(SHEETS).index(band)) % 4]
    face = ImageFont.truetype(str(font_path), size, layout_engine=ImageFont.Layout.RAQM)
    advance = round(size * rng.uniform(1.67, 1.86))
    margin = round(width * .082)
    sheet = Image.new("L", (width, height), 241)
    ink = 134 if effect == "faint" else 32
    draw = ImageDraw.Draw(sheet)
    stock = dict(zip((2, 6, 9), STOCK[index // 4])) if index % 4 == (index // 4) % 4 else {}
    lines = []
    for y in range(margin, height - margin - advance + 1, advance):
        for _ in range(200):
            line = sentence(rng, stock.get(len(lines)))
            box = face.getbbox(line)
            if line not in seen and box[2] < width - 2 * margin and box[3] < advance:
                break
        else:
            raise ValueError("No suitable line found")
        if any(c != " " and not 0xABC0 <= ord(c) <= 0xABF9 for c in line):
            raise ValueError("Unexpected non-Mayek code point")
        draw.text((margin, y), line, fill=ink, font=face)
        lines.append(line)
        seen.add(line)
    if effect == "blur":
        sheet = sheet.filter(ImageFilter.GaussianBlur(.035 * size))
    elif effect == "tilt":
        sheet = sheet.rotate((-1 if weight == "Regular" else 1) * rng.uniform(1.1, 2.2),
                             resample=Image.Resampling.BICUBIC, fillcolor=241)
    elif effect == "faint":
        y, x = np.ogrid[:height, :width]
        shade = .78 + .22 / (1 + np.exp(-(x / width - .3 * y / height - .33) / .075))
        noise = np.random.default_rng(SEED + index).normal(0, 3, (height, width))
        pixels = np.asarray(sheet) * shade + noise
        sheet = Image.fromarray(np.clip(pixels, 0, 255).astype("uint8"))
    return sheet, lines, size


def generate(args):
    if not features.check("raqm"):
        raise RuntimeError("Pillow with RAQM is required")
    args.pages.mkdir(parents=True)
    seen = set()
    inventory = {}
    for i, (band, weight, effect) in enumerate(product(SHEETS, ("Regular", "Bold"), EFFECTS)):
        font = args.font_dir / f"NotoSansMeeteiMayek-{weight}.ttf"
        page, lines, size = render(i, band, weight, effect, font, seen)
        name = f"page-{i:02}"
        image, text = args.pages / (name + ".jpg"), args.pages / (name + ".txt")
        page.convert("RGB").save(image, quality=92 if effect == "plain" else 83)
        text.write_text("\n".join(lines) + "\n", encoding="utf-8")
        inventory[name] = dict(band=band, weight=weight, effect=effect, size=size, dimensions=page.size,
                               lines=len(lines), image=sha(image), text=sha(text), font=sha(font))
    (args.pages / "manifest.json").write_text(json.dumps(inventory, indent=2) + "\n")
    print(f"{len(inventory)} pages, {len(seen)} unique lines")


def score(args):
    inventory = json.loads((args.pages / "manifest.json").read_text())
    args.output.mkdir(parents=True)
    result = dict(manifest=sha(args.pages / "manifest.json"), model=sha(args.model / "mni.traineddata"),
                  version=subprocess.check_output(["tesseract", "--version"], text=True).splitlines()[0],
                  psm=6, pages={})
    for name, meta in inventory.items():
        image, text = args.pages / (name + ".jpg"), args.pages / (name + ".txt")
        if sha(image) != meta["image"] or sha(text) != meta["text"]:
            raise ValueError(f"Fixture changed: {name}")
        ref = normalized(text.read_text(encoding="utf-8"))
        raw = subprocess.check_output(
            ["tesseract", str(image), "stdout", "--tessdata-dir", str(args.model),
             "-l", "mni", "--oem", "1", "--psm", "6"],
            env={**os.environ, "OMP_THREAD_LIMIT": "1"}, encoding="utf-8")
        hyp = normalized(raw)
        (args.output / (name + ".txt")).write_text(raw, encoding="utf-8")
        expected, predicted = ("".join(c for c in value if c in DIGITS) for value in (ref, hyp))
        result["pages"][name] = dict(characters=len(ref), edits=errors(ref, hyp),
                                     native_digits=len(expected), digit_edits=errors(expected, predicted))
    totals = {key: sum(p[key] for p in result["pages"].values()) for key in
              ("characters", "edits", "native_digits", "digit_edits")}
    totals["cer"] = totals["edits"] / totals["characters"]
    result["total"] = totals
    (args.output / "scores.json").write_text(json.dumps(result, indent=2) + "\n")
    print(totals)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    create = commands.add_parser("generate")
    create.add_argument("pages", type=Path)
    create.add_argument("--font-dir", type=Path, default=Path("/usr/share/fonts/truetype/noto"))
    test = commands.add_parser("score")
    for arg in ("pages", "model", "output"):
        test.add_argument(arg, type=Path)
    args = parser.parse_args()
    (generate if args.command == "generate" else score)(args)


if __name__ == "__main__":
    main()
