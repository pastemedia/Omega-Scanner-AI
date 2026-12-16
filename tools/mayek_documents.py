#!/usr/bin/env python3
"""Generate a fixed, independent test of Meitei Mayek numbers and punctuation.

    python tools/mayek_documents.py /tmp/scan7/documents
    python tools/mayek_holdout.py score /tmp/scan7/documents MODEL_DIR OUTPUT_DIR

Requires NumPy, Pillow with RAQM and Noto Sans Meetei Mayek Regular and Bold.
Each JPEG has a UTF-8 line transcript. Keep all pages out of training and model
selection. Reuse a single generated set and compare manifest hashes across
builds. The school records are synthetic OCR fixtures with invented quantities.
"""
import argparse
from itertools import product
import json
from pathlib import Path
import random
import re

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont, features

from mayek_holdout import DIGITS, sha

SEED = 70190423
LATIN = Path(__file__).resolve().parents[1] / "app/src/main/assets/latin.ttf"
MAYEK = re.compile(r"[\uabc0-\uabed\uabf0-\uabf9]+")
ASCII = " ,-:()?!"
# Render at double resolution before simulating the camera sampling grid.
SHEETS = {
    "small": (704, 880, (21, 24, 23, 25, 22)),
    "full": (1216, 1540, (39, 42, 37, 45, 40)),
}
# Blur radius at output resolution, JPEG quality, tilt magnitude, paper noise.
CONDITIONS = {
    "clean": (0, 96, 0, 0),
    "soft": (.63, 73, 0, 1.5),
    "shadow": (.38, 80, 0, 2.5),
    "worn": (.42, 69, .35, 3.0),
    "tilt": (.34, 78, 1.55, 1.8),
}
TOWNS = ("ꯏꯝꯐꯥꯜ", "ꯊꯧꯕꯥꯜ", "ꯀꯥꯛꯆꯤꯡ", "ꯃꯣꯏꯔꯥꯡ", "ꯎꯈ꯭ꯔꯨꯜ", "ꯖꯤꯔꯤꯕꯥꯝ")
SUBJECTS = ("ꯏꯁꯩ", "ꯋꯥꯔꯤ", "ꯋꯥꯐꯝ", "ꯂꯥꯏꯔꯤꯛ", "ꯋꯥꯍꯩ", "ꯁꯩꯔꯦꯡ", "ꯆꯦꯐꯣꯡ")
GOODS = ("ꯂꯥꯏꯔꯤꯛ", "ꯀꯣꯂꯣꯝ", "ꯆꯦ", "ꯆꯦꯐꯣꯡ", "ꯂꯥꯏꯔꯤꯛ ꯑꯅꯧꯕ", "ꯆꯤꯊꯤ")
PEOPLE = ("ꯑꯣꯖꯥꯁꯤꯡꯅꯥ", "ꯃꯍꯩꯔꯣꯏꯁꯤꯡꯅꯥ", "ꯑꯉꯥꯡꯁꯤꯡꯅꯥ", "ꯑꯩꯈꯣꯏꯅꯥ", "ꯃꯈꯣꯏꯅꯥ")
# The same line type recurs with different content across these compact records.
ROWS = (
    "{town} ({year}) ꯃꯍꯩꯔꯣꯏ {n}꯫",
    "{who} {goods} {n} ꯂꯧꯔꯦ꯫",
    "ꯅꯨꯃꯤꯠ {date}, {town}꯫",
    "{who} {topic} {few} ꯇꯝꯂꯦ꯫",
    "{goods} ({id}) ꯃꯃꯜ: {price}",
    "ꯆꯦꯐꯣꯡ {n}꯫ {goods} {m}꯫",
    "{town}ꯗꯥ {goods} ꯀꯌꯥ ꯂꯩ?",
    "{topic} {few} ({page}-{end}) ꯄꯥꯔꯣ꯫",
    "{goods} {n}, {other} {m} ꯂꯩ꯫",
    "{who} {topic} {few} ꯏꯔꯦ꯫",
    "ꯆꯍꯤ {year} ꯃꯁꯤꯡ: {id}",
    "{town}ꯗꯥ {n}꯫ {town2}ꯗꯥ {m}꯫",
    "{who} {goods} {m} ꯂꯩꯈꯤ꯫",
    "{goods} {n} ꯐꯪꯂꯦ꯫ ꯊꯥꯒꯠꯆꯔꯤ!",
)
NUMBERS = str.maketrans("0123456789", DIGITS)


def record(row, rng):
    town, town2 = rng.sample(TOWNS, 2)
    goods, other = rng.sample(GOODS, 2)
    year, first = rng.randint(1992, 2030), rng.randint(1, 240)
    date = f"{rng.randint(1, 28):02}-{rng.randint(1, 12):02}-{year}"
    line = row.format(town=town, town2=town2, goods=goods, other=other, who=rng.choice(PEOPLE),
                      topic=rng.choice(SUBJECTS), n=rng.randint(2, 375), m=rng.randint(1, 85),
                      few=rng.randint(1, 12), page=first, end=first + rng.randint(1, 10),
                      price=rng.randint(10, 9999), year=year, date=date, id=f"{rng.randrange(10000):04}")
    return line.translate(NUMBERS)


def draw_line(text, fonts, size):
    # Noto Sans Meetei Mayek lacks ASCII punctuation. Switch faces for those
    # runs only, retaining shaping and a common baseline for both fonts.
    sheet = Image.new("L", (size * (len(text) + 4) * 2, size * 3))
    draw = ImageDraw.Draw(sheet)
    x = size
    for run in re.split(f"({MAYEK.pattern})", text):
        if not run:
            continue
        if not MAYEK.fullmatch(run) and set(run).difference(ASCII):
            raise ValueError(f"Unsupported symbol in {run!r}")
        font = fonts[0 if MAYEK.fullmatch(run) else 1]
        draw.text((x, 2 * size), run, font=font, anchor="ls", fill=255)
        x += font.getlength(run)
    return sheet.crop(sheet.getbbox())


def render(index, band, weight, effect, font, seen):
    width, height, sizes = SHEETS[band]
    size = sizes[(list(CONDITIONS).index(effect) + 2 * (weight == "Bold")) % len(sizes)]
    rng = random.Random(SEED + index)
    fonts = [ImageFont.truetype(str(f), size * 2, layout_engine=ImageFont.Layout.RAQM) for f in (font, LATIN)]
    paper = Image.new("L", (width * 2, height * 2), 245)
    top, margin = round(height * .085) * 2, round(width * .075) * 2
    advance = (paper.height - top * 2) // len(ROWS)
    lines = []
    for i, row in enumerate(ROWS):
        for _ in range(100):
            text = record(row, rng)
            if text in seen:
                continue
            mask = draw_line(text, fonts, size * 2)
            if mask.width <= paper.width - 2 * margin and mask.height < advance:
                break
        else:
            raise ValueError(f"Line does not fit in document {index}, row {i}")
        seen.add(text)
        lines.append(text)
        y = top + i * advance + (advance - mask.height) // 2
        ink = (113 if i % 3 else 68) if effect == "worn" else 32
        paper.paste(ink, (margin, y), mask)

    blur, quality, angle, noise = CONDITIONS[effect]
    if effect == "soft":
        paper = Image.blend(paper, paper.filter(ImageFilter.MinFilter(3)), .34)
    if effect == "worn":
        paper = Image.blend(paper, paper.filter(ImageFilter.MaxFilter(3)), .33)
    if angle:
        angle *= (-1 if weight == "Bold" else 1) * rng.uniform(.85, 1.15)
        paper = paper.rotate(angle, resample=Image.Resampling.BICUBIC, fillcolor=245)
    if blur:
        paper = paper.filter(ImageFilter.GaussianBlur(2 * blur))
    paper = paper.resize((width, height), Image.Resampling.LANCZOS)
    if noise:
        y, x = np.ogrid[:height, :width]
        shade = 1 - .05 * x / width - .08 * y / height
        if effect == "shadow":
            shade -= .34 / (1 + np.exp((x / width - .25 * y / height - .31) / .055))
        pixels = np.asarray(paper) * shade
        pixels += np.random.default_rng(SEED + index).normal(0, noise, pixels.shape)
        paper = Image.fromarray(np.clip(pixels, 0, 255).astype("uint8"))
    return paper.convert("RGB"), lines, size, quality, angle


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("pages", type=Path)
    parser.add_argument("--font-dir", type=Path, default=Path("/usr/share/fonts/truetype/noto"))
    args = parser.parse_args()
    if not features.check("raqm"):
        parser.error("Pillow with RAQM is required")
    args.pages.mkdir(parents=True)
    seen = set()
    manifest = {}
    for i, (band, weight, effect) in enumerate(product(SHEETS, ("Regular", "Bold"), CONDITIONS)):
        font = args.font_dir / f"NotoSansMeeteiMayek-{weight}.ttf"
        page, lines, size, quality, angle = render(i, band, weight, effect, font, seen)
        name = f"document-{i:02}"
        image, text = args.pages / (name + ".jpg"), args.pages / (name + ".txt")
        page.save(image, quality=quality)
        text.write_text("\n".join(lines) + "\n", encoding="utf-8")
        manifest[name] = dict(band=band, weight=weight, effect=effect, size=size,
                              dimensions=page.size, lines=len(lines), angle=angle, quality=quality,
                              image=sha(image), text=sha(text), font=sha(font), latin=sha(LATIN))
    (args.pages / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print(f"{len(manifest)} documents, {len(seen)} distinct lines")


if __name__ == "__main__":
    main()
