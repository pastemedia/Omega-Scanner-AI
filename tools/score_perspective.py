#!/usr/bin/env python3
"""Score perspective_eval.py fixtures with the compiled Android imaging code.

    python tools/score_perspective.py PAGES app/build/tmp/kotlin-classes/debug OUTPUT

Use a fresh output directory. Supply the same OpenCV and Kotlin libraries as
for crop_eval.py. This desktop check uses the app's full-frame fallback on misses.
Corners are compared in sensor pixels. Aspect errors are absolute relative errors
in percent on the final Smart images. A registration mark is counted if at least
two teal pixels survive near its expected position. This checks for visible ink,
not complete reproduction of the dot. The position estimate assumes a planar
warp, so additional deskew or extreme misalignment can confound this measure.
"""
import argparse
import json
from pathlib import Path

import numpy as np
from PIL import Image

from crop_eval import TOLERANCE, metric, sha
from image_eval import add_libraries, run_bridge


BRIDGE = """
import android.graphics.Bitmap;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;
import org.scanai.*;
import java.util.List;
public class PerspectiveBridge {
    public static void main(String[] args) {
        System.load(args[0]);
        Core.setNumThreads(1);
        for(int i=1; i<args.length; i+=2) {
            Mat bgr = Imgcodecs.imread(args[i], Imgcodecs.IMREAD_COLOR);
            if (bgr.empty()) throw new IllegalArgumentException(args[i]);
            Bitmap image = new Bitmap();
            Imgproc.cvtColor(bgr, image.mat, Imgproc.COLOR_BGR2RGBA);
            bgr.release();
            List<Corner> corners = ImagingKt.detect(image);
            if(corners == null) System.out.println("-");
            else {
                for(Corner c : corners) System.out.print(c.getX()+" "+c.getY()+" ");
                System.out.println();
            }
            Bitmap result = ImagingKt.process(image,
                corners == null ? GeometryKt.getFrame() : corners, Filter.SMART);
            image.recycle();
            Imgproc.cvtColor(result.mat, bgr, Imgproc.COLOR_RGBA2BGR);
            result.recycle();
            if(!Imgcodecs.imwrite(args[i+1], bgr)) throw new IllegalStateException(args[i+1]);
            bgr.release();
        }
    }
}
"""


def visible_marks(output, meta, prediction):
    w, h = meta["dimensions"]
    corners = prediction or [(0, 0), (w-1, 0), (w-1, h-1), (0, h-1)]
    equations, targets = [], []
    for (x, y), (u, v) in zip(corners, [(0, 0), (1, 0), (1, 1), (0, 1)]):
        equations.extend([(x, y, 1, 0, 0, 0, -x*u, -y*u), (0, 0, 0, x, y, 1, -x*v, -y*v)])
        targets.extend([u, v])
    transform = np.append(np.linalg.solve(equations, targets), 1).reshape(3, 3)
    width, height = output.size
    # Allow a small extra text deskew. Rotation moves x in proportion to the
    # page height, especially on narrow receipts. Stay clear of the horizontal
    # rule printed 16% of the shorter side below the top of the sheet.
    short = min(width, height)
    rx = round(min(.13 * short, .04 * height + .01 * short))
    ry = round(min(.08 * short, .04 * width + .01 * short))
    marks = []
    for x, y in meta["marks"]:
        u, v, z = transform @ (x, y, 1)
        cx, cy = round(u / z * (width-1)), round(v / z * (height-1))
        window = output.crop((cx-rx, cy-ry, cx+rx+1, cy+ry+1))
        red, green, blue = np.asarray(window, dtype=np.int16).transpose(2, 0, 1)
        # The marks have green and blue of similar strength, both above red.
        teal = (np.minimum(green, blue) - red >= 16) & (abs(green-blue) < 24) & (red < 210)
        marks.append(int(np.count_nonzero(teal)))
    return marks


def summary(rows):
    pages = [row for row in rows if row["kind"] != "negative"]
    found = [row for row in pages if row["prediction"] is not None]
    hits = [row for row in pages if row["status"] == "hit"]
    controls = len(rows) - len(pages)
    rejected = sum(row["status"] == "rejected" for row in rows)
    stats = dict(pages=len(pages), hits=len(hits), misses=len(pages)-len(found),
                 misaligned=len(found)-len(hits), controls=controls, rejected=rejected)
    if controls:
        stats["rejection_rate"] = rejected / controls
    if pages:
        stats["hit_rate"] = len(hits) / len(pages)
    if found:
        stats["mean_corner_px"] = float(np.mean([r["mean_px"] for r in found]))
        stats["max_corner_px"] = max(r["max_px"] for r in found)
    for label, group in (("all_pages", pages), ("hits_only", hits)):
        if group:
            errors = [r["aspect_error_pct"] for r in group]
            stats[label] = dict(mean_aspect_error_pct=float(np.mean(errors)),
                                median_aspect_error_pct=float(np.median(errors)),
                                p90_aspect_error_pct=float(np.percentile(errors, 90)),
                                max_aspect_error_pct=max(errors),
                                marks_retained=sum(r["marks_retained"] for r in group),
                                marks_total=4*len(group))
    return stats


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    for name in ("pages", "classes", "output"):
        parser.add_argument(name, type=Path)
    add_libraries(parser)
    args = parser.parse_args()
    manifest = args.pages / "manifest.json"
    cases = json.loads(manifest.read_text())
    inputs = []
    for name, meta in cases.items():
        image = args.pages / (name + ".jpg")
        if image.name != meta["image"] or sha(image) != meta["sha256"]:
            raise ValueError(f"Changed fixture {name}")
        inputs.extend([image, args.output / (name + ".png")])
    args.output.mkdir(parents=True)
    predictions = run_bridge(args, "PerspectiveBridge", BRIDGE, inputs)
    results = {}
    for (name, meta), raw in zip(cases.items(), predictions, strict=True):
        row = metric(dict(size=meta["dimensions"], corners=meta["corners"]), raw)
        row.update(kind=meta["kind"], effect=meta["effect"], tilt=meta["tilt"], aspect=meta["aspect"])
        with Image.open(args.output / (name + ".png")) as output:
            row["dimensions"] = output.size
            if meta["aspect"] is not None:
                row["aspect_error_pct"] = 100 * abs((output.width/output.height)/meta["aspect"] - 1)
                row["teal_pixels"] = visible_marks(output, meta, row["prediction"])
                row["marks_retained"] = sum(count >= 2 for count in row["teal_pixels"])
        results[name] = row
    all_rows = list(results.values())
    totals = summary(all_rows)
    tilted = summary([row for row in all_rows if row["tilt"] is not None and row["tilt"] >= 30])
    report = dict(manifest_sha256=sha(manifest), tolerance=TOLERANCE, totals=totals, tilt_ge_30=tilted,
                  cases=results)
    (args.output / "scores.json").write_text(json.dumps(report, indent=2, allow_nan=False) + "\n")
    print(json.dumps({"totals": totals, "tilt_ge_30": tilted}, indent=2))


if __name__ == "__main__":
    main()
