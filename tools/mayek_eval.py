#!/usr/bin/env python3
"""Held-out synthetic smoke tests for direct Meitei Mayek recognition.

Run from the project with Python 3, Pillow with RAQM, NumPy and Tesseract 5.
    python tools/mayek_eval.py --generate-only
    python tools/mayek_eval.py --tessdata-dir app/src/main/assets/tessdata
Keep these original test lines, image files and results out of OCR training data.
The pages test one bundled typeface. Scores do not estimate real-camera accuracy.
"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import unicodedata

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont, features


MAIN = Path(__file__).resolve().parents[1] / "app" / "src" / "main"
FONT = MAIN / "res" / "font" / "mayek.ttf"

# All strings are direct Unicode. U+ABEB is the native sentence terminator.
# Each case has different text. No paired clean and degraded duplicates.
CASES = {
    "device": (56, 96, [
        "ꯑꯩ ꯂꯥꯏꯔꯤꯛ ꯄꯥꯔꯤ꯫",
        "ꯏꯃꯥ ꯀꯩꯊꯦꯜꯗꯥ ꯆꯠꯂꯤ꯫",
        "ꯏꯄꯥ ꯌꯨꯃꯗꯥ ꯂꯩ꯫",
        "ꯑꯩꯈꯣꯏ ꯏꯁꯩ ꯁꯛꯂꯤ꯫",
    ]),
    "small": (29, 90, [
        "ꯉꯔꯥꯡ ꯑꯩꯈꯣꯏ ꯂꯣꯛꯇꯥꯛ ꯄꯥꯠꯇꯥ ꯆꯠꯈꯤ꯫",
        "ꯄꯥꯠꯇꯥ ꯍꯤ ꯀꯌꯥ ꯂꯩ꯫",
        "ꯑꯩꯅꯥ ꯎꯆꯦꯛ ꯑꯉꯧꯕ ꯑꯃ ꯎꯈꯤ꯫",
        "ꯅꯨꯡꯊꯤꯜꯗꯥ ꯑꯩꯈꯣꯏ ꯌꯨꯃꯗꯥ ꯍꯜꯂꯛꯈꯤ꯫",
    ]),
    "shadow": (43, 75, [
        "ꯉꯁꯤ ꯑꯌꯨꯛꯇꯥ ꯅꯣꯡ ꯆꯨꯈꯤ꯫",
        "ꯂꯩꯀꯣꯜꯗꯥ ꯂꯩ ꯑꯉꯥꯡꯕ ꯀꯌꯥ ꯁꯥꯠꯂꯤ꯫",
        "ꯑꯩꯒꯤ ꯃꯔꯨꯞ ꯑꯃ ꯌꯨꯃꯗꯥ ꯂꯥꯛꯈꯤ꯫",
        "ꯑꯩꯈꯣꯏ ꯑꯅꯤ ꯋꯥꯔꯤ ꯁꯥꯈꯤ꯫",
    ]),
    "tilt": (37, 82, [
        "ꯑꯣꯖꯥꯅꯥ ꯋꯥꯔꯤ ꯑꯃ ꯄꯥꯔꯤ꯫",
        "ꯑꯉꯥꯡꯁꯤꯡꯅꯥ ꯋꯥꯔꯤ ꯑꯗꯨ ꯇꯥꯔꯤ꯫",
        "ꯑꯩꯅꯥ ꯃꯤꯇꯩ ꯃꯌꯦꯛ ꯏꯔꯤ꯫",
        "ꯍꯌꯦꯡ ꯑꯩꯅꯥ ꯂꯥꯏꯔꯤꯛ ꯑꯅꯧꯕ ꯑꯃ ꯄꯥꯒꯅꯤ꯫",
    ]),
    "numbers": (50, 88, [
        "ꯂꯥꯏꯔꯤꯛ ꯱꯸",
        "ꯀꯣꯂꯣꯝ ꯴꯲",
        "ꯃꯃꯜ ꯹꯷꯰",
        "ꯆꯦ ꯳꯶꯵",
    ]),
}


def render(name, dest):
    size, quality, lines = CASES[name]
    font = ImageFont.truetype(str(FONT), size, layout_engine=ImageFont.Layout.RAQM)
    # Size by shaped ink extents so ascenders and combining marks fit.
    bounds = [font.getbbox(line) for line in lines]
    top = min(b[1] for b in bounds)
    height = max(b[3] for b in bounds) - top
    width = max(b[2] for b in bounds)
    advance = height + round(0.55 * size)
    pad = round(size * 1.3)
    im = Image.new("L", (width + 2 * pad, height + (len(lines) - 1) * advance + 2 * pad), 248)
    draw = ImageDraw.Draw(im)
    for i, line in enumerate(lines):
        draw.text((pad, pad - top + i * advance), line, fill=27, font=font)
    if name == "shadow":
        data = np.asarray(im.filter(ImageFilter.GaussianBlur(0.62)), dtype=float)
        y, x = np.indices(data.shape)
        dim = 0.73 + 0.27 / (1 + np.exp(-(x - y * 0.5 - 0.2 * im.width) / 52))
        noise = np.random.default_rng(1403).normal(0, 3.4, data.shape)
        im = Image.fromarray(np.clip(data * dim + noise, 0, 255).astype("uint8"))
    if name == "tilt":
        im = im.rotate(1.8, resample=Image.Resampling.BICUBIC, expand=True, fillcolor=248)
    im.convert("RGB").save(dest / f"{name}.jpg", quality=quality)
    (dest / f"{name}.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")


def render_alphabet(font_dir, dest):
    """Stress test spacing and signs at three print sizes in two weights."""
    lines = [
        "ꯀꯁꯂꯃꯄꯅꯆꯇꯈ ꯉꯊꯋꯌꯍꯎꯏꯐꯑ ꯒꯓꯔꯕꯖꯗꯘꯙꯚ",
        "ꯃꯛ ꯃꯜ ꯃꯝ ꯃꯞ ꯃꯟ ꯃꯠ ꯃꯡ ꯃꯢ",
        "ꯁꯣ ꯁꯤ ꯁꯥ ꯁꯦ ꯁꯧ ꯁꯨ ꯁꯩ ꯁꯪ ꯁ꯭ꯇꯦꯝ꯫",
        "꯰꯱꯲꯳꯴ ꯵꯶꯷꯸꯹ ꯲꯰꯲꯶ ꯃꯅꯤꯄꯨꯔ",
        "ꯃꯤꯇꯩ ꯃꯌꯦꯛ ꯏꯕꯥ ꯑꯃꯁꯨꯡ ꯄꯥꯕꯥ꯫",
    ]
    references = {}
    for face in ("Regular", "Bold"):
        for size in (22, 38, 56):
            name = f"{face}-{size}"
            font = ImageFont.truetype(str(font_dir / f"NotoSansMeeteiMayek-{face}.ttf"), size)
            width = int(max(font.getlength(line) for line in lines)) + size * 4
            im = Image.new("L", (width, int(size * (len(lines) * 1.68 + 2))), 252)
            draw = ImageDraw.Draw(im)
            for j, line in enumerate(lines):
                draw.text((2 * size, int((1 + 1.68 * j) * size)), line, font=font, fill=24)
            im.filter(ImageFilter.GaussianBlur(.45)).save(dest / f"{name}.jpg", quality=86)
            (dest / f"{name}.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")
            references[name] = lines
    return references


def normalized(text):
    return " ".join(unicodedata.normalize("NFC", text).split())


def errors(ref, hyp):
    """Unit-cost Levenshtein distance over NFC Unicode code points."""
    row = list(range(len(hyp) + 1))
    for i, c in enumerate(ref, 1):
        prev, row = row, [i]
        for j, d in enumerate(hyp, 1):
            row.append(min(row[-1] + 1, prev[j] + 1, prev[j - 1] + (c != d)))
    return row[-1]


def evaluate(args, psm, references):
    result = {}
    edits = chars = 0
    for name, lines in references.items():
        proc = subprocess.run([
            "tesseract", str(args.output / f"{name}.jpg"), "stdout",
            "--tessdata-dir", str(args.tessdata_dir), "-l", "mni",
            "--oem", "1", "--psm", str(psm),
        ], check=True, stdout=subprocess.PIPE, encoding="utf-8",
            env={**os.environ, "OMP_THREAD_LIMIT": "1"})
        ref = normalized(" ".join(lines))
        hyp = normalized(proc.stdout)
        count = errors(ref, hyp)
        edits += count
        chars += len(ref)
        (args.output / f"{name}.psm{psm}.txt").write_text(proc.stdout, encoding="utf-8")
        result[name] = {"edits": count, "characters": len(ref), "cer": count / len(ref),
                        "reference": ref, "reading": hyp}
        print(f"PSM {psm} {name:8} CER {count/len(ref):7.2%} ({count}/{len(ref)})")
        print("    ", hyp or "[empty]")
    print(f"PSM {psm} total    CER {edits/chars:7.2%} ({edits}/{chars})")
    result["total"] = {"edits": edits, "characters": chars, "cer": edits / chars}
    return result


def digest(file):
    return hashlib.sha256(file.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--output", type=Path, default=Path("/tmp/mayek-eval"))
    parser.add_argument("--tessdata-dir", type=Path, default=MAIN / "assets" / "tessdata")
    parser.add_argument("--generate-only", action="store_true")
    parser.add_argument("--alphabet-font-dir", type=Path,
                        help="Run alphabet and digit checks using this Noto font directory")
    args = parser.parse_args()
    if not features.check("raqm"):
        parser.error("Install Pillow with RAQM support")
    model = args.tessdata_dir / "mni.traineddata"
    if not (args.generate_only or model.is_file()):
        parser.error(f"Missing {model}. Use --generate-only to create fixtures.")
    args.output.mkdir(parents=True, exist_ok=True)
    if args.alphabet_font_dir:
        references = render_alphabet(args.alphabet_font_dir, args.output)
        fonts = [args.alphabet_font_dir / f"NotoSansMeeteiMayek-{face}.ttf"
                 for face in ("Regular", "Bold")]
    else:
        references = {name: lines for name, (_, _, lines) in CASES.items()}
        fonts = [FONT]
        for name in CASES:
            render(name, args.output)
    print(f"Rendered {len(references)} test pages in {args.output}")
    if args.generate_only:
        return
    scores = {
        "model_sha256": digest(model), "font_sha256": {f.name: digest(f) for f in fonts},
        "engine": subprocess.check_output(["tesseract", "--version"], encoding="utf-8").splitlines()[0],
        "psm3": evaluate(args, 3, references), "psm6": evaluate(args, 6, references),
    }
    (args.output / "scores.json").write_text(json.dumps(scores, indent=2, ensure_ascii=False) + "\n",
                                            encoding="utf-8")


if __name__ == "__main__":
    main()
