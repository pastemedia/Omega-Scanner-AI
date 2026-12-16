"""Generate the low-contrast, interrupted-side and heavy-frame development set.

Run tools/crop_eval.py score on the output to test both detection paths.
"""
import argparse
import json
from pathlib import Path

from PIL import Image, ImageDraw
from crop_eval import DESK, TILT, ANGLE, FLAT, photograph, sha


def generate(output):
    output.mkdir(parents=True)
    labels = {}

    def save(name, image, corners=None):
        path = output/(name+".jpg")
        image.save(path, quality=90)
        labels[name] = dict(size=image.size, corners=corners, sha256=sha(path))

    cases = [
        ("faint", "#d4d4d4", "#e1e1e1", "wood gradient"),
        ("shaded", "#969696", "#e9e9e9", "gradient wood shade clutter"),
        ("faint_shaded", "#a6a6a6", "#b8b8b8", "gradient wood shade clutter"),
        ("occlusions", "#555555", "#e9e9e9", "gradient wood"),
        ("broken", "#666666", "#e9e9e9", ""),
    ]
    for index, quad in enumerate([DESK, TILT, ANGLE, FLAT]):
        for kind, desk, stock, style in cases:
            scene = photograph(101+index, quad, desk, stock, style)
            if kind in ("occlusions", "broken"):
                draw = ImageDraw.Draw(scene)
                for i, (x, y) in enumerate(quad):
                    u, v = quad[(i+1) % 4]
                    cx, cy = (x+u)//2, (y+v)//2
                    if kind == "occlusions":
                        draw.ellipse((cx-83, cy-86, cx+83, cy+86), fill="#5d4735", outline="#2d2117", width=5)
                    else:
                        draw.rectangle((cx-78, cy-78, cx+78, cy+78), fill="#666666")
            save(kind+str(index), scene, quad)
    for thickness in [2, 6, 11, 19, 33, 45, 60]:
        paper = Image.new("RGB", (1200, 1600), "#eeeeee")
        ImageDraw.Draw(paper).rectangle((140, 159, 1010, 1430), outline="#333333", width=thickness)
        save("border"+str(thickness), paper)
    for q, name in [(DESK, "grid"), (ANGLE, "frame"), (TILT, "ledger")]:
        page = photograph(len(labels), q, "#eeeeee", "#eeeeee", name+" gradient shade")
        save(name, page)
    (output/"labels.json").write_text(json.dumps(labels))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    generate(parser.parse_args().output)
