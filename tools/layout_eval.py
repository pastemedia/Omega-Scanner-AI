#!/usr/bin/env python3
"""Count false nonlinear remaps on 245 synthetic layouts with no page curvature.

python tools/layout_eval.py make layouts
python tools/layout_eval.py score layouts app/build/tmp/kotlin-classes/debug result.json

Generate once with Pillow and DejaVu Sans. Reuse the same PNGs across builds.
Scoring needs a JDK, compiled app classes, Kotlin stdlib and matching OpenCV
Java and native libraries. Set OPENCV_JAR and OPENCV_NATIVE or use score --help.
By default this calls the production flattenText stage on grayscale fixtures.
Add --smart to apply Smart lighting first and record ordinary deskew separately.
"""
import argparse
import hashlib
import json
import math
from pathlib import Path
import random

from image_eval import add_libraries, run_bridge

WIDTH, HEIGHT = 840, 1096
WORDS = ("Calibrated image alignment four corners and edges. Camera recognition of printed "
         "text in several languages from digital photographs and diagrams.").split()
COUNTS = {"ruled": 45, "tilted": 135, "unruled": 45, "waves": 20}


def fixtures(font_path):
    from PIL import Image, ImageDraw, ImageFont

    rng = random.Random(37)
    font = ImageFont.truetype(str(font_path), 17)
    for columns in range(2, 11):
        width = 745 // columns
        end = 45 + width * columns
        for variant in range(5):
            for ruled in (False, True):
                page = Image.new("L", (WIDTH, HEIGHT), 255)
                draw = ImageDraw.Draw(page)
                for k in range(columns):
                    x = 45 + k * width
                    # Stagger the padding in otherwise perfectly flat columns.
                    offset = rng.randint(-7, 7) if variant else round(7 * math.cos(math.tau * k / (columns - 1)))
                    if ruled:
                        draw.line((x, 40, x, 1031), fill=40)
                    for y in range(40, 1030, 45):
                        text = " ".join(rng.choices(WORDS, k=8))
                        while font.getlength(text) > width - 5:
                            text = text[:-1]
                        draw.text((x + 4, y + 11 + offset), text, font=font, fill=28)
                label = f"{columns:02d}-{variant}"
                if not ruled:
                    yield f"unruled-{label}.png", page
                    continue
                draw.line((end, 40, end, 1031), fill=40)
                for y in range(40, 1031, 45):
                    draw.line((45, y, end, y), fill=40)
                yield f"ruled-{label}.png", page
                for angle in (1.4, 3.2, 5.0):
                    tilted = page.rotate(angle, resample=Image.Resampling.BILINEAR, fillcolor=255)
                    yield f"tilted-{label}-{angle}.png", tilted

    for amplitude in range(4, 19, 3):
        for thickness in range(1, 5):
            page = Image.new("L", (WIDTH, HEIGHT), 255)
            draw = ImageDraw.Draw(page)
            for y in range(56, HEIGHT - 56, 27):
                draw.line([(x, y + round(amplitude * math.sin(5 * math.pi * x / WIDTH)))
                           for x in range(48, WIDTH - 48)], fill=50, width=thickness)
            yield f"waves-{amplitude:02d}-{thickness}.png", page


BRIDGE = """
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;
import org.scanai.*;
public class LayoutBridge {
    public static void main(String[] args) {
        System.load(args[0]);
        Core.setNumThreads(1);
        for (int i = 2; i < args.length; i++) {
            Mat page = Imgcodecs.imread(args[i], Imgcodecs.IMREAD_GRAYSCALE);
            if (page.empty()) throw new IllegalArgumentException(args[i]);
            Mat dst = new Mat(), result = null;
            try {
                Mat input = page;
                if (Boolean.parseBoolean(args[1])) {
                    Imgproc.cvtColor(page, page, Imgproc.COLOR_GRAY2RGBA);
                    input = EnhancementKt.enhance(page, Filter.SMART, dst, true);
                }
                double angle = 0;
                if (input.channels() != 4) {
                    result = CurvatureKt.flattenText(input);
                    if (result == null && Boolean.parseBoolean(args[1]))
                        angle = StraightenKt.skewDegrees(input);
                }
                System.out.println((result == null ? "0 " : "1 ") + angle);
            } finally {
                if (result != null) result.release();
                dst.release();
                page.release();
            }
        }
    }
}
"""


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="action", required=True)
    make = commands.add_parser("make")
    make.add_argument("pages", type=Path)
    make.add_argument("--font", type=Path, default=Path("DejaVuSans.ttf"))
    score = commands.add_parser("score")
    for name in ("pages", "classes", "output"):
        score.add_argument(name, type=Path)
    score.add_argument("--smart", action="store_true", help="Enable Smart lighting before measuring curvature")
    add_libraries(score)
    args = parser.parse_args()
    manifest = args.pages / "fixtures.json"
    if args.action == "make":
        args.pages.mkdir(parents=True)
        files = {}
        for name, page in fixtures(args.font):
            page.save(args.pages / name)
            files[name] = digest(args.pages / name)
        manifest.write_text(json.dumps(files, indent=2) + "\n")
        print(f"Generated {len(files)} synthetic layouts")
        return

    files = json.loads(manifest.read_text())
    for name, expected in files.items():
        if Path(name).name != name or digest(args.pages / name) != expected:
            raise ValueError(f"Changed fixture {name}")
    rows = run_bridge(args, "LayoutBridge", BRIDGE, [str(args.smart), *(args.pages / name for name in files)])
    results, angles = {}, {}
    for name, row in zip(files, rows, strict=True):
        remap, angle = row.split()
        results[name] = int(remap)
        angles[name] = float(angle)
    totals = {}
    for group, count in COUNTS.items():
        group_rows = [v for name, v in results.items() if name.startswith(group + "-")]
        if len(group_rows) != count:
            raise ValueError(f"Expected {count} {group} layouts")
        totals[group] = dict(remapped=sum(group_rows), pages=count)
        print(f"{group:10} {sum(group_rows):3}/{count} nonlinear remaps")
        if args.smart:
            rotated = sum(bool(v) for name, v in angles.items() if name.startswith(group + "-"))
            totals[group]["rotated"] = rotated
            print(f"{'':10} {rotated:3}/{count} rotations (expected only on tilted tables)")
    report = dict(fixtures_sha256=digest(manifest), smart=args.smart, totals=totals, cases=results)
    if args.smart:
        report["deskew_degrees"] = angles
    args.output.write_text(json.dumps(report, indent=2) + "\n")


if __name__ == "__main__":
    main()
