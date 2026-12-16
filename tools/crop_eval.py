#!/usr/bin/env python3
"""Fixed synthetic page detection checks using compiled Kotlin and OpenCV.

python tools/crop_eval.py generate /tmp/cropbench6/pages
python tools/crop_eval.py score /tmp/cropbench6/pages app/build/tmp/kotlin-classes/debug /tmp/cropbench6/run

The generator needs Pillow, NumPy and the project's latin.ttf. The scorer
uses JDK 21, a matching OpenCV 4.10 Java jar and native library, and Kotlin
stdlib. Set OPENCV_JAR and OPENCV_NATIVE or pass --opencv and --native.
Desktop bitmap conversion approximates the camera and Android resize paths.
"""
import argparse
import hashlib
import json
import math
import os
from image_eval import add_libraries, run_bridge
from pathlib import Path

for var in ("OMP_NUM_THREADS", "OMP_THREAD_LIMIT", "OPENBLAS_NUM_THREADS", "MKL_NUM_THREADS"):
    os.environ[var] = "1"
if hasattr(os, "sched_setaffinity"):
    os.sched_setaffinity(0, {max(os.sched_getaffinity(0))})

FONT = Path(__file__).resolve().parents[1] / "app/src/main/assets/latin.ttf"
# TL, TR, BR, BL in sensor pixels. Corners for a rounded page refer to
# the intersection of its straight edges, not the rounded arc.
FLAT = [(147, 125), (1048, 125), (1048, 1468), (147, 1468)]
DESK = [(215, 111), (1061, 213), (982, 1485), (89, 1345)]
TILT = [(93, 244), (938, 74), (1124, 1300), (287, 1486)]
ANGLE = [(281, 193), (1020, 101), (1130, 1457), (51, 1400)]
# Name, quadrilateral, desk color, paper color, simulated effects.
CASES = [
    ("flat", FLAT, "#343b3c", "#fcfaf5", ""),
    ("perspective", ANGLE, "#74726a", "#faf9f2", "wood"),
    ("angled-letter", TILT, "#406461", "#faf9f7", "blur"),
    ("colored", DESK, "#8b3347", "#f5dd98", "grain"),
    ("white-on-light", FLAT, "#dedddd", "#eeeded", ""),
    ("pale-wood", TILT, "#e1d7c8", "#f0ece5", "wood"),
    ("faint-dense", ANGLE, "#e0e0df", "#f1f2f0", "dense blur"),
    ("uneven", DESK, "#aaa799", "#f6f4ef", "gradient"),
    ("window-shadow", ANGLE, "#6d706a", "#f5f3ed", "shade"),
    ("cast-shadow", DESK, "#b5aca0", "#f8f6ea", "wood cast"),
    ("soft-corners", TILT, "#b2b3a9", "#f5f5f3", "rounded blur"),
    ("blue-stock", DESK, "#dbe1e1", "#457186", "reverse"),
    ("busy-desk", TILT, "#98673d", "#f6f5ef", "wood clutter"),
    ("ledger", DESK, "#756f62", "#eae6dd", "ledger cast"),
    ("framed", ANGLE, "#c5c8c7", "#f4f5f1", "frame gradient"),
    ("receipt", [(414, 177), (764, 135), (838, 1382), (373, 1410)],
     "#5b5348", "#f9f8f5", "narrow wood"),
    ("landscape", [(109, 158), (1370, 64), (1512, 987), (166, 1122)],
     "#466874", "#ede8df", "wide shade"),
    ("near-frame", [(27, 53), (1118, 32), (1172, 1519), (57, 1549)],
     "#dad1c1", "#faf8f3", "cast"),
]
# No outer sheet boundary is visible. Printed material must remain uncropped.
NEGATIVES = ("blank", "thin-frame", "bold-frame", "grid", "dense-print",
             "ruled", "table-print", "empty-desk")
TOLERANCE = .03


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def printed(image, style):
    from PIL import ImageDraw, ImageFont
    draw = ImageDraw.Draw(image)
    w, h = image.size
    ink = "#eeeacb" if "reverse" in style else "#29292a"
    x, y = round(w * .095), round(h * .085)
    edge = (x, y, w - x, h - y)
    if "frame" in style:
        draw.rectangle(edge, outline=ink, width=16 if "bold" in style else 4)
        if "bold" in style:
            draw.rectangle((x+26, y+26, w-x-26, h-y-26), outline=ink, width=3)
        x, y = x + 45, y + 45
    if "grid" in style or "ledger" in style or "ruled" in style:
        for i in range(22):
            row = y + i * (h - 2*y) // 21
            draw.line((x, row, w-x, row), fill="#748499", width=3)
        if "ruled" not in style:
            for i in range(9):
                col = x + i * (w - 2*x) // 8
                draw.line((col, y, col, h-y), fill="#526579", width=3)
        if "ledger" in style:
            face = ImageFont.truetype(str(FONT), 21)
            for j in range(21):
                for i in range(8):
                    draw.text((x + i*(w-2*x)//8+7, y + j*(h-2*y)//21+7),
                              str((j+11) * (i+2)), fill=ink, font=face)
        return
    if "blank" in style or "frame-only" in style:
        return
    size = 18 if "dense" in style or "narrow" in style else 26
    face = ImageFont.truetype(str(FONT), size)
    heading = ImageFont.truetype(str(FONT), round(size * 1.5))
    draw.text((x, y), "Monthly report", fill=ink, font=heading)
    y += round(size * 2.6)
    lines = [
        "Notes from the community library and reading room",
        "The shelves in the back room were moved on Friday.",
        "The committee approved an order for new stationery.",
        "We will open the side entrance at nine each morning.",
        "Please sign the register before borrowing any books.",
        "The office will send a reminder when books are due.",
        "Readers may return items at the counter by the door.",
        "Tables and chairs are available in the meeting room.",
    ]
    if "narrow" in style:
        lines = ["Notebooks       240.00", "Blue ink              38.50", "Paper               140.00"]
    while max(face.getlength(line) for line in lines) > w - 2*x:
        size -= 1
        face = ImageFont.truetype(str(FONT), size)
    n = 0
    while y < h * .90 - 2 * size:
        draw.text((x, y), lines[n % len(lines)], fill=ink, font=face)
        y += round(size * (1.25 if "dense" in style else 1.65))
        n += 1
        if n % 6 == 0 and "dense" not in style:
            y += size


def warp(im, quad, canvas, rounded):
    import numpy as np
    from PIL import Image, ImageDraw
    # Pillow maps each output position back into the unwarped page.
    rows, uv = [], []
    for (x, y), (u, v) in zip(quad, ((0, 0), (im.width, 0), im.size, (0, im.height))):
        rows.extend(([x, y, 1, 0, 0, 0, -u*x, -u*y], [0, 0, 0, x, y, 1, -v*x, -v*y]))
        uv.extend((u, v))
    transform = np.linalg.solve(rows, uv)
    alpha = Image.new("L", im.size)
    ImageDraw.Draw(alpha).rounded_rectangle((0, 0, im.width-1, im.height-1),
                                          radius=40 if rounded else 0, fill=255)
    im.putalpha(alpha)
    return im.transform(canvas, Image.Transform.PERSPECTIVE, transform,
                        resample=Image.Resampling.BILINEAR)


def photograph(index, quad, desk, stock, style):
    from PIL import Image, ImageDraw, ImageFilter
    import numpy as np
    rng = np.random.default_rng(56000 + index)
    w, h = (1600, 1200) if "wide" in style else (1200, 1600)
    scene = Image.new("RGB", (w, h), desk)
    x, y = np.arange(w, dtype=np.float32)[None, :], np.arange(h, dtype=np.float32)[:, None]
    if "wood" in style:
        grain = 4 * np.sin(x*.094 + np.sin(y*.015)) + 6*np.sin(x*.031+y*.0018)
        grain += (np.mod(x, 212) < 4) * -36
        scene = Image.fromarray(np.clip(np.asarray(scene) + grain[:, :, None], 0, 255).astype("uint8"))
    if "clutter" in style:
        draw = ImageDraw.Draw(scene)
        draw.ellipse((928, -78, 1325, 338), fill="#edece2", outline="#6d604f", width=13)
        draw.ellipse((957, -44, 1299, 312), fill="#583624")
        draw.line((35, 810, 154, 1489), fill="#dfb444", width=42)
        for i in range(4):
            draw.line((11+i*17, 392, 24+i*17, 680), fill="#423938", width=4)
    if quad:
        size = (456, 1390) if "narrow" in style else ((1400, 970) if "wide" in style else (970, 1400))
        page = Image.new("RGB", size, stock)
        printed(page, style)
        warped = warp(page, quad, scene.size, "rounded" in style)
        if "cast" in style:
            shadow = Image.new("L", scene.size)
            shadow.paste(warped.getchannel("A"), (25, 36))
            scene.paste((30, 20, 17), mask=shadow.filter(ImageFilter.GaussianBlur(11)).point(lambda a: a*.45))
        scene.paste(warped, mask=warped.getchannel("A"))
    elif "wood" not in style:
        printed(scene, style)
    if "blur" in style:
        scene = scene.filter(ImageFilter.GaussianBlur(2.6))
    else:
        scene = scene.filter(ImageFilter.GaussianBlur(.72))
    data = np.array(scene, dtype=np.float32)
    if "gradient" in style:
        data *= (.54 + .46*(x/w*.65+y/h*.35))[:, :, None]
    if "shade" in style:
        data *= (.58 + .42/(1+np.exp(-(x-.54*y-.18*w)/19)))[:, :, None]
    data += rng.normal(0, 5 if "grain" in style else 1.5, (h, w, 1)).astype(np.float32)
    return Image.fromarray(np.clip(data, 0, 255).astype("uint8"))


def generate(args):
    args.pages.mkdir(parents=True)
    cases = list(CASES)
    for name, style in zip(NEGATIVES, ("blank", "frame-only", "bold frame-only", "grid",
                                      "dense", "ruled", "ledger gradient", "wood")):
        cases.append((name, None, "#986743" if "wood" in style else "#f1f1ee", None, style))
    labels = {}
    for index, (name, quad, desk, paper, style) in enumerate(cases):
        photo = photograph(index, quad, desk, paper, style)
        path = args.pages / f"{name}.jpg"
        photo.save(path, quality=89)
        labels[name] = {"size": photo.size, "corners": quad, "sha256": sha(path)}
    (args.pages / "labels.json").write_text(json.dumps(labels, indent=2) + "\n")
    print(f"Generated {len(CASES)} page scenes and {len(NEGATIVES)} controls")

# The Android bitmap adapters use OpenCV's linear interpolation to imitate
# Bitmap.createScaledBitmap and expose the original, unscaled RGBA pixels.
BRIDGE = """
import android.graphics.Bitmap;
import org.scanai.*;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;
import java.nio.ByteBuffer;
import java.util.List;
public class CropBridge {
    static void output(List<Corner> q) {
        if (q == null) { System.out.println("-"); return; }
        for (Corner c: q) System.out.print(c.getX()+" "+c.getY()+" ");
        System.out.println();
    }
    public static void main(String[] args) {
        System.load(args[0]);
        Core.setNumThreads(1);
        for (int i=1;i<args.length;i++) {
            Mat bgr=Imgcodecs.imread(args[i],Imgcodecs.IMREAD_COLOR);
            if (bgr.empty()) throw new IllegalArgumentException(args[i]);
            Bitmap image = new Bitmap();
            Imgproc.cvtColor(bgr,image.mat,Imgproc.COLOR_BGR2RGBA);
            output(ImagingKt.detect(image));
            image.recycle();
            int w=bgr.cols(), h=bgr.rows(), stride=w+32;
            ByteBuffer bytes=ByteBuffer.allocateDirect(h*stride);
            Mat luma=new Mat(h,w,CvType.CV_8UC1,bytes,stride);
            Imgproc.cvtColor(bgr,luma,Imgproc.COLOR_BGR2GRAY);
            output(DetectionKt.detectLuma(bytes,stride,w,h));
            luma.release();
            bgr.release();
        }
    }
}
"""

def predict(args, inputs):
    outputs = run_bridge(args, "CropBridge", BRIDGE, inputs)
    if len(outputs) != len(inputs)*2:
        raise RuntimeError("Unexpected number of detection results")
    return iter(outputs)


def metric(case, raw):
    w, h = case["size"]
    quad = case["corners"]
    if raw == "-":
        return dict(status="miss" if quad else "rejected", prediction=None)
    xy = [float(v) for v in raw.split()]
    if len(xy) != 8 or not all(0 <= v <= 1 for v in xy):
        raise ValueError(f"Invalid detected corners: {raw}")
    prediction = [(x*(w-1), y*(h-1)) for x, y in zip(xy[::2], xy[1::2])]
    if not quad:
        return dict(status="false-positive", prediction=prediction)
    distances = [math.dist(a, b) for a, b in zip(prediction, quad)]
    relative = max(distances) / min(w, h)
    return dict(status="hit" if relative <= TOLERANCE else "misaligned",
                prediction=prediction, errors_px=distances, mean_px=sum(distances)/4,
                max_px=max(distances), worst_fraction=relative)


def score(args):
    labels = args.pages / "labels.json"
    cases = json.loads(labels.read_text())
    images = []
    for name, case in cases.items():
        image = args.pages / (name + ".jpg")
        if sha(image) != case["sha256"]:
            raise RuntimeError(f"Changed fixture: {name}")
        images.append(image)
    args.output.mkdir(parents=True)
    outputs = predict(args, images)
    result = dict(labels_sha256=sha(labels), tolerance=TOLERANCE, cases={}, totals={})
    modes = ("photo", "luma")
    print("Case                  Photo (max pixel error)   Luma (max pixel error)")
    for name, case in cases.items():
        row = result["cases"][name] = {mode: metric(case, next(outputs)) for mode in modes}
        def label(m):
            return m["status"] + (f" {m['max_px']:.1f}px" if "max_px" in m else "")
        print(f"{name:22}" + "".join(f"{label(row[mode]):26}" for mode in modes))
    for mode in modes:
        totals = result["totals"][mode] = {}
        for key in ("hit", "misaligned", "miss", "false-positive", "rejected"):
            totals[key] = sum(r[mode]["status"] == key for r in result["cases"].values())
        print(mode, totals)
    (args.output / "scores.json").write_text(json.dumps(result, indent=2) + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    create = commands.add_parser("generate")
    create.add_argument("pages", type=Path)
    test = commands.add_parser("score")
    for name in ("pages", "classes", "output"):
        test.add_argument(name, type=Path)
    add_libraries(test)
    args = parser.parse_args()
    (generate if args.command == "generate" else score)(args)


if __name__ == "__main__":
    main()
