#!/usr/bin/env python3
"""Generate held-out perspective checks for the offline scanner.

    python tools/perspective_eval.py /tmp/scanai-perspective

Requires Pillow, NumPy and the bundled Latin font. Each rectangle is a rigid
plane viewed by an ideal pinhole camera. The sensor has square pixels, zero
lens distortion and principal point ((width-1)/2, (height-1)/2). Coordinates
are in sensor pixels, ordered TL, TR, BR, BL in the original paper's frame.
The marks are centered 2% of the shorter paper dimension from either edge.
Controls show only printed lines or frames without an outer sheet boundary.
Generate once and reuse identical JPEGs for every comparison. Reserve these
pages for testing, separate from training, tuning and model selection.
"""
import argparse
import hashlib
from itertools import product
import json
import math
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

FONT = Path(__file__).resolve().parents[1] / "app/src/main/assets/latin.ttf"
SEED = 8130421
# Width and height in millimetres. No paper format is inferred from the frame.
FORMATS = {
    "portrait": ((210, 297), (216, 279), (148, 210), (216, 356), (176, 250), (203, 254)),
    "landscape": ((297, 210), (279, 216), (254, 203), (210, 148), (356, 216), (250, 176)),
    "receipt": ((80, 192), (58, 146), (76, 254), (80, 230), (58, 190), (76, 164)),
}
TILTS = ((0, 8), (11, 22), (24, 34), (37, 47))
EFFECTS = ("clear", "wood", "window", "clutter", "pale", "cast")
CONTROLS = ("border", "nested", "ruling", "grid", "text", "framed-grid")
SIGNS = np.array([[-1, -1], [1, -1], [1, 1], [-1, 1]])


def around_z(angle):
    c, s = math.cos(angle), math.sin(angle)
    return np.array([[c, -s, 0], [s, c, 0], [0, 0, 1]])


def pose(rng, sensor, paper, interval):
    """Rotate and translate a physical sheet, then project corners and marks."""
    tilt = rng.uniform(*interval)
    roll = rng.uniform(-17, 17)
    axis = rng.uniform(0, math.tau)
    t = math.radians(tilt)
    ry = np.array([[math.cos(t), 0, math.sin(t)], [0, 1, 0], [-math.sin(t), 0, math.cos(t)]])
    # Conjugating by an in-plane rotation varies the direction of foreshortening.
    rotation = around_z(math.radians(roll) + axis) @ ry @ around_z(-axis)
    half = np.array(paper) / 2
    points = np.vstack([SIGNS * half, SIGNS * (half - .02 * min(paper))])
    xyz = points @ rotation[:, :2].T
    xyz[:, :2] += rng.uniform(-.09, .09, 2) * min(paper)
    f = rng.uniform(.72, 1.25) * max(sensor)
    center = (np.array(sensor) - 1) / 2
    # Back the camera away until the outermost corner meets the target framing.
    radius = center * rng.uniform(.78, .96)
    depth = np.max(np.abs(xyz[:4, :2]) * f / radius - xyz[:4, 2:])
    xyz[:, 2] += depth
    if np.min(xyz[:, 2]) <= 0:
        raise ValueError("Sheet passes behind the camera")
    pixels = center + f * xyz[:, :2] / xyz[:, 2:]
    return dict(corners=pixels[:4].tolist(), marks=pixels[4:].tolist(), focal=f,
                tilt=tilt, roll=roll, distance_mm=float(depth))


def print_sheet(size, kind, index, rng):
    w, h = size
    page = Image.new("RGB", size, rng.choice(["#f7f6ef", "#fffaf1", "#f4f4f4"]).item())
    d = ImageDraw.Draw(page)
    short = min(size)
    ink = "#183032"
    # Small coloured registration marks make accidental clipping visible.
    for sx, sy in SIGNS:
        x, y = (.02 * short if sx < 0 else w - .02 * short,
                .02 * short if sy < 0 else h - .02 * short)
        r = max(3, round(.005 * short))
        d.ellipse((x-r, y-r, x+r, y+r), fill="#087778")
    def face(height):
        return ImageFont.truetype(str(FONT), round(short * height))

    margin = round(short * .072)
    d.text((margin, .02 * short), f"FIELD RECORD     /     {index+1:03}",
           font=face(.023), fill=ink, anchor="lm")
    d.text((w-margin, h - .02 * short), "END OF RECORD", font=face(.023), fill=ink, anchor="rm")
    heading = {"receipt": "Supply list", "landscape": "Stock report", "portrait": "Library notes"}[kind]
    d.text((margin, margin), heading, font=face(.053), fill=ink, anchor="lt")
    y = round(.16 * short)
    d.line((margin, y, w-margin, y), fill="#087778", width=4)
    font = face(.034 if kind == "receipt" else .026)
    step = round(short * (.072 if kind == "receipt" else .049))
    statements = (
        "A new shelf now holds the books for this term.",
        "Visitors can collect their cards each morning.",
        "The reading room opens at eight on weekdays.",
        "Please return all maps to the desk after use.",
        "The library will host a workshop this weekend.",
    )
    goods = ("Folders", "Drawing pens", "Index cards", "Paper clips", "Notepads", "File labels")
    for row, y in enumerate(range(y+step, h-margin, step)):
        if kind == "portrait":
            d.text((margin, y), statements[row % len(statements)], font=font, fill=ink, anchor="lm")
        else:
            d.text((margin, y), goods[row % len(goods)], font=font, fill=ink, anchor="lm")
            for x in ((.90,) if kind == "receipt" else (.42, .58, .74, .90)):
                d.text((x*w, y), str(rng.integers(10, 970)), font=font, fill=ink, anchor="rm")
            if kind == "landscape":
                d.line((margin, y+step//2, w-margin, y+step//2), fill="#a4b3af", width=2)
    return page


def photograph(index, sensor, kind, effect, paper, camera, rng):
    w, h = sensor
    color = {"clear": "#44535c", "window": "#778078", "wood": "#956c51",
             "clutter": "#b69d83", "pale": "#e7e5df", "cast": "#b0aea0"}[effect]
    desk = Image.new("RGB", sensor, color)
    if effect in ("wood", "clutter"):
        d = ImageDraw.Draw(desk)
        for x in range(0, w, 4):
            shade = int(rng.integers(-8, 9))
            tint = tuple(c + shade for c in desk.getpixel((x, 0)))
            d.line((x, 0, x+18, h), fill=tint, width=3)
        for x in range(70, w, 223):
            d.line((x, 0, x+18, h), fill="#674837", width=3)
        if effect == "clutter":
            d.ellipse((w-249, -76, w+64, 237), fill="#50372b", outline="#fff4d4", width=17)
            d.rounded_rectangle((-40, h-510, 149, h-184), radius=20, fill="#2f383e")
            d.line((w-90, h-580, w-193, h-17), fill="#f1c75d", width=32)

    size = tuple(round(v * 1850 / max(paper)) for v in paper)
    sheet = print_sheet(size, kind, index, rng)
    # Pillow uses pixel edges as its coordinate origin. Convert ground truth
    # from sensor pixel centres before solving the inverse projective warp.
    rows, target = [], []
    for (x, y), (u, v) in zip(np.asarray(camera["corners"])+.5, ((0, 0), (size[0], 0), size, (0, size[1]))):
        rows.extend(((x, y, 1, 0, 0, 0, -u*x, -u*y), (0, 0, 0, x, y, 1, -v*x, -v*y)))
        target.extend((u, v))
    warp = np.linalg.solve(rows, target)
    projected = sheet.convert("RGBA").transform(sensor, Image.Transform.PERSPECTIVE,
                                                 warp, resample=Image.Resampling.BILINEAR)
    mask = projected.getchannel("A")
    if effect == "cast":
        shade = Image.new("L", sensor)
        shade.paste(mask, (18, 23))
        desk.paste((36, 27, 20), mask=shade.filter(ImageFilter.GaussianBlur(9)).point(lambda k: k*.56))
    desk.paste(projected, mask=mask)
    return desk


def control(sensor, style):
    w, h = sensor
    image = Image.new("RGB", sensor, "#f5f1ec")
    d = ImageDraw.Draw(image)
    ink = "#363535"
    if style in ("border", "nested", "framed-grid"):
        d.rectangle((140, 150, w-140, h-150), outline=ink, width=12)
    if style == "nested":
        d.rectangle((180, 190, w-180, h-190), outline=ink, width=5)
    if style in ("grid", "ruling", "framed-grid"):
        for y in range(250, h-249, 50):
            d.line((180, y, w-180, y), fill=ink, width=3)
        if style != "ruling":
            for x in range(180, w-179, 105):
                d.line((x, 250, x, h-250), fill=ink, width=3)
    if style in ("text", "nested"):
        font = ImageFont.truetype(str(FONT), 25)
        for y in range(250, h-250, 34):
            d.text((230, y), "This printed paragraph fills a section of the sheet.", font=font, fill=ink)
    return image


def save(image, effect, path, rng):
    w, h = image.size
    image = image.filter(ImageFilter.GaussianBlur(rng.uniform(.5, 1.35)))
    canvas = np.asarray(image, dtype=np.float32)
    y, x = np.ogrid[:h, :w]
    light = 1 - rng.uniform(.02, .18) * y/h - rng.uniform(.02, .14) * x/w
    if effect == "window":
        light -= .36 / (1 + np.exp((x/w - .44*y/h - .27) / .016))
    canvas *= light[:, :, None]
    canvas += rng.normal(0, rng.uniform(1, 3), (h, w, 1))
    Image.fromarray(np.clip(canvas, 0, 255).astype("uint8")).save(path, quality=int(rng.integers(80, 96)))
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("output", type=Path)
    parser.add_argument("--seed", type=int, default=SEED, help="Camera and lighting seed (default %(default)s)")
    args = parser.parse_args()
    args.output.mkdir(parents=True)
    manifest = {}
    for i, (kind, band, j) in enumerate(product(FORMATS, range(len(TILTS)), range(len(EFFECTS)))):
        rng = np.random.default_rng(args.seed + i)
        effect = EFFECTS[(j + band) % len(EFFECTS)]
        sensor = (1600, 1200) if kind == "landscape" else (1200, 1600)
        paper = FORMATS[kind][j]
        camera = pose(rng, sensor, paper, TILTS[band])
        image = photograph(i, sensor, kind, effect, paper, camera, rng)
        path = args.output / f"page-{i:02}.jpg"
        digest = save(image, effect, path, rng)
        manifest[path.stem] = dict(image=path.name, dimensions=sensor, kind=kind, effect=effect,
                                   paper_mm=paper, aspect=paper[0]/paper[1], sha256=digest, **camera)
    for i, style in enumerate(CONTROLS):
        sensor = (1200, 1600)
        path = args.output / f"control-{i:02}.jpg"
        digest = save(control(sensor, style), style, path, np.random.default_rng(args.seed + 500 + i))
        manifest[path.stem] = dict(image=path.name, dimensions=sensor, kind="negative", effect=style,
                                   paper_mm=None, aspect=None, corners=None, marks=None, focal=None,
                                   tilt=None, roll=None, distance_mm=None, sha256=digest)
    (args.output / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print(f"Generated {len(manifest) - len(CONTROLS)} perspective scenes and {len(CONTROLS)} controls")


if __name__ == "__main__":
    main()
