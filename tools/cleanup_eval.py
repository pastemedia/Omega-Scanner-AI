#!/usr/bin/env python3
"""Compare Smart cleanup on eight lighting variants and two photo controls.

python tools/cleanup_eval.py generate /tmp/charts
python tools/cleanup_eval.py score /tmp/charts app/build/tmp/kotlin-classes/debug /tmp/smart

Install numpy, scipy, Pillow, scikit-learn and DejaVu Sans regular and bold.
The sample photos come from the local scikit-learn installation. Use --fonts
to specify a DejaVu directory. Reuse the generated pages for comparisons
because rendering may vary with font, JPEG library and package versions.

Scoring runs compiled ImagingKt.process on full pages. It needs JDK 21,
matching OpenCV Java and native libraries and Kotlin stdlib. Set OPENCV_JAR
and OPENCV_NATIVE or pass --opencv and --native. The bitmap adapters approximate Android.
CPU times exclude loading and encoding. This measures neither live capture
nor phone speed. Optional --ocr tests desktop Tesseract 5 on a mixed
dark/faded English block in one pass without ScanAI's retry logic.

Use fresh directories. Compare scores.json across builds with matching
fixture hashes. Paper brightness and stroke contrast use 0–255 luma.
Lower paper variation (standard deviation) and cast (RGB channel spread)
are preferable. Color errors use ΔE76 against the clean chart or, for
standalone photos, against the shaded input. Lower values mean less drift.
"""
import argparse
import hashlib
from importlib.util import find_spec
import json
import os
from image_eval import add_libraries, run_bridge
from pathlib import Path
import subprocess

for var in ("OMP_NUM_THREADS", "OMP_THREAD_LIMIT", "OPENBLAS_NUM_THREADS", "MKL_NUM_THREADS"):
    os.environ[var] = "1"
if hasattr(os, "sched_setaffinity"):
    os.sched_setaffinity(0, {max(os.sched_getaffinity(0))})

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

CHARTS = ("00_clean", "01_warm", "02_cool", "03_gradient",
          "04_fold", "05_mixed", "06_jpeg", "07_dim")
PHOTOS = ("08_color_photo", "09_muted_photo")
TEXT = (
    "Delivery note  A2074      12 May 2025",
    "The shipment includes thirty notebooks.",
    "Please check the total of 12,408.35.",
    "Paper weight  80 gsm      Size A4",
    "Second copy  004971",
    "Payment received on 14 June 2025.",
    "Batch ID  KZ8192    Balance 380.20",
    "Store in a dry place away from light.",
)


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def chart(fonts, photo):
    image = Image.new("RGB", (1152, 1536), "white")
    labels = Image.new("L", image.size, 0)

    def write(tag, x, y, text, size, color, bold=False):
        name = "DejaVuSans-Bold.ttf" if bold else "DejaVuSans.ttf"
        font = ImageFont.truetype(str(fonts / name) if fonts else name, size)
        ImageDraw.Draw(image).text((x, y), text, font=font, fill=color)
        ImageDraw.Draw(labels).text((x, y), text, font=font, fill=tag)

    write(1, 72, 48, "Dispatch record", 54, (19, 22, 28), True)
    for k, text in enumerate(TEXT):
        write(1 if k < 4 else 2, 72, 155+64*k, text, 38 if k < 4 else 34,
              (30, 30, 30) if k < 4 else (191, 191, 191))
    for target, mask in ((image, False), (labels, True)):
        draw = ImageDraw.Draw(target)
        draw.rounded_rectangle((72, 693, 773, 755), radius=6, fill=4 if mask else (255, 242, 93))
        draw.rounded_rectangle((835, 698, 1080, 820), radius=12, outline=5 if mask else (179, 38, 46), width=9)
        draw.ellipse((830, 890, 1092, 1152), outline=6 if mask else (27, 87, 184), width=8)
        for y in range(1205, 1306, 25):
            draw.line((79, y, 722, y), fill=3 if mask else (93, 93, 93), width=1)
        for x in range(765, 1080, 28):
            draw.line((x, 1200, x, 1390), fill=3 if mask else (118, 118, 118), width=1)
    write(7, 84, 703, "Please retain this copy", 31, (58, 60, 51))
    write(5, 866, 731, "PAID", 49, (179, 38, 46), True)
    write(6, 870, 994, "FILED", 48, (27, 87, 184), True)
    write(1, 75, 1350, "Authorised signature", 23, (37, 37, 37))
    image.paste(photo.resize((476, 324), Image.Resampling.LANCZOS), (82, 824))
    ImageDraw.Draw(labels).rectangle((82, 824, 557, 1147), fill=8)
    write(1, 591, 849, "Field notes", 30, (23, 27, 32))
    write(2, 591, 927, "Archive", 25, (191, 191, 191))
    write(2, 591, 972, "Item 928", 25, (191, 191, 191))
    return image, labels


def generate(args):
    sklearn = find_spec("sklearn")
    if not sklearn:
        raise SystemExit("Install scikit-learn for the local sample photos.")
    samples = Path(sklearn.origin).parent / "datasets/images"
    flower, scene = (Image.open(samples / name).convert("RGB") for name in ("flower.jpg", "china.jpg"))
    image, labels = chart(args.fonts, scene)
    args.pages.mkdir(parents=True)
    image.save(args.pages / "reference.png")
    labels.save(args.pages / "labels.png")
    y, x = np.ogrid[:image.height, :image.width]
    x, y = x.astype("float32") / image.width, y.astype("float32") / image.height
    shade = 1 - .45*np.exp(-((x-.19)**2/.11 + (y-.38)**2/.25))
    band = 1 - .40*np.exp(-((x-.50-.14*y)/.058)**2)
    # Illumination field, RGB tint, sensor noise, blur radius, JPEG quality.
    white = (1, 1, 1)
    settings = [
        (.99, white, .6, .18, 97),
        (.93, (1, .91, .78), 1.9, .50, 92),
        (.96, (.85, .93, 1), 1.5, .42, 94),
        (.49+.43*x+.05*y, white, 3, .48, 90),
        (band*(.95-.18*y), white, 2, .56, 90),
        (shade*(.98-.10*x), (1, .93, .84), 4, .6, 83),
        (.86-.13*y, white, 10, .7, 56),
        ((.62+.13*x)*shade, (.9, .97, 1), 7, .6, 76),
    ]
    rng = np.random.default_rng(9017)
    for name, (lamp, tint, sigma, blur, quality) in zip(CHARTS, settings):
        arr = np.array(image.filter(ImageFilter.GaussianBlur(blur)), dtype="float32")
        arr *= np.asarray(lamp, dtype="float32")[..., None]
        arr *= np.array(tint, dtype="float32")
        arr += rng.standard_normal(arr.shape, dtype=np.float32)*sigma
        Image.fromarray(arr.clip(0, 255).round().astype("uint8")).save(args.pages / f"{name}.jpg", quality=quality)
    muted = Image.blend(scene.convert("L").convert("RGB"), scene, .38)
    for name, photo in zip(PHOTOS, (flower, muted)):
        raw = np.array(photo, dtype="float32")
        raw *= np.linspace(.60, 1, photo.width, dtype="float32")[None, :, None]
        Image.fromarray(raw.round().astype("uint8")).save(args.pages / f"{name}.jpg", quality=93)
    hashes = {p.name: sha(p) for p in sorted(args.pages.iterdir())}
    (args.pages / "fixtures.json").write_text(json.dumps(hashes, indent=2) + "\n")
    print(f"Generated {len(CHARTS)} chart variants and {len(PHOTOS)} photo controls")


BRIDGE = """
import android.graphics.Bitmap;
import org.scanai.*;
import java.lang.management.ManagementFactory;
import java.util.Arrays;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;
public class CleanupBridge {
    static Bitmap process(Bitmap image){ return ImagingKt.process(image,GeometryKt.getFrame(),Filter.SMART); }
    public static void main(String[] args) {
        System.load(args[0]);
        Core.setNumThreads(1);
        var timer=ManagementFactory.getThreadMXBean();
        long[] times=new long[Integer.parseInt(args[1])];
        Bitmap photo=new Bitmap();
        photo.mat=new Mat(400,320,CvType.CV_8UC4,Scalar.all(231));
        for(int i=0;i<3;i++) process(photo).recycle();
        photo.recycle();
        for(int i=2;i<args.length;i+=2){
            Mat bgr=Imgcodecs.imread(args[i],Imgcodecs.IMREAD_COLOR);
            Imgproc.cvtColor(bgr,photo.mat,Imgproc.COLOR_BGR2RGBA);
            bgr.release();
            for(int k=0;k<times.length;k++){
                long start=timer.getCurrentThreadCpuTime();
                Bitmap result=process(photo);
                times[k]=timer.getCurrentThreadCpuTime()-start;
                if(k==times.length-1){
                    Imgproc.cvtColor(result.mat,bgr,Imgproc.COLOR_RGBA2BGR);
                    if(!Imgcodecs.imwrite(args[i+1],bgr)) throw new IllegalStateException(args[i+1]);
                    bgr.release();
                }
                result.recycle();
            }
            photo.recycle();
            Arrays.sort(times);
            System.out.println(times[times.length/2]/1e6);
        }
    }
}
"""


def process(args):
    inputs = [str(args.repeat)]
    for name in CHARTS + PHOTOS:
        inputs.extend([args.pages / f"{name}.jpg", args.output / f"{name}.png"])
    return list(map(float, run_bridge(args, "CleanupBridge", BRIDGE, inputs)))


def lab(rgb):
    """sRGB to CIELAB, D65 reference white."""
    rgb = rgb / 255
    rgb = np.where(rgb > .04045, ((rgb+.055)/1.055)**2.4, rgb/12.92)
    xyz = rgb @ np.array([[.4124564, .2126729, .0193339], [.3575761, .7151522, .119192],
                          [.1804375, .072175, .9503041]], dtype="float32")
    xyz /= np.array([.95047, 1., 1.08883], dtype="float32")
    f = np.where(xyz > .008856, np.cbrt(xyz), 7.787*xyz+16/116)
    return np.stack([116*f[..., 1]-16, 500*(f[..., 0]-f[..., 1]), 200*(f[..., 1]-f[..., 2])], -1)


def delta_e(a, b):
    return float(np.linalg.norm(lab(a) - lab(b), axis=-1).mean())


def luma(rgb):
    return rgb[..., 0]*.299 + rgb[..., 1]*.587 + rgb[..., 2]*.114


def measure(rgb, ref, labels):
    from scipy.ndimage import maximum_filter, uniform_filter
    # Sample blank paper beyond a six-pixel halo around all marks.
    lum = luma(ref)
    paper = maximum_filter((lum < 253) | (labels > 0), size=13) == 0
    paper[:8] = paper[-8:] = paper[:, :8] = paper[:, -8:] = False
    blank = rgb[::3, ::3][paper[::3, ::3]]
    values = luma(blank)
    scores = dict(paper=float(values.mean()), variation=float(values.std()),
                  cast=float(np.ptp(blank, axis=1).mean()), p05=float(np.percentile(values, 5)))

    # Compare each known stroke core to actual blank paper within a 61-pixel square.
    y, x = np.ogrid[:rgb.shape[0], :rgb.shape[1]]
    ink = {"black": (labels == 1) & (lum < 48) & (y < 410),
           "faded": (labels == 2) & (lum < 198) & (y < 675), "thin": labels == 3}
    a = luma(rgb)
    local = uniform_filter(a*paper, 61) / np.maximum(.001, uniform_filter(paper.astype("float32"), 61))
    for key, mask in ink.items():
        contrast = (local-a)[mask]
        scores[key] = float(contrast.mean())
        scores[key+"_p10"] = float(np.percentile(contrast, 10))

    colors = {"red": (labels == 5) & (ref[:, :, 0] < 185) & (ref[:, :, 2] < 66) & (x > 780),
              "blue": (labels == 6) & (ref[:, :, 0] < 44) & (ref[:, :, 2] < 200),
              "marker": (labels == 4) & (ref[:, :, 2] < 100) & (y < 770) & (x < 770),
              "print": np.s_[828:1144:2, 86:554:2]}
    for key, mask in colors.items():
        scores[key+"_de"] = delta_e(rgb[mask], ref[mask])
    scores["stamp_de"] = (scores["red_de"] + scores["blue_de"])/2
    return scores


def ocr(path):
    from ocr_eval import ASSETS, edits, normalize
    block = path.with_name(path.stem+"-block.png")
    Image.open(path).crop((48, 138, 1090, 676)).save(block)
    cmd = ["tesseract", block, "stdout", "-l", "eng", "--psm", "6", "--tessdata-dir", ASSETS/"tessdata"]
    text = normalize(subprocess.check_output(cmd, encoding="utf8"))
    block.with_suffix(".txt").write_text(text, encoding="utf8")
    expected = normalize(" ".join(TEXT))
    return edits(expected, text) / len(expected)


def score(args):
    def image(path):
        return np.asarray(Image.open(path).convert("RGB"), dtype="float32")

    manifest = args.pages / "fixtures.json"
    for name, digest in json.loads(manifest.read_text()).items():
        if sha(args.pages / name) != digest:
            raise RuntimeError(f"Changed fixture: {name}")
    args.output.mkdir(parents=True)
    times = process(args)
    ref = image(args.pages / "reference.png")
    labels = np.asarray(Image.open(args.pages / "labels.png"))
    rows = {}
    fields = ["paper", "cast", "variation", "black", "faded", "thin", "stamp_de", "marker_de", "print_de", "cpu_ms"]
    if args.ocr:
        fields.append("cer")
    print(f"{'Chart':16}", *(f"{field:>9}" for field in fields))
    for name, ms in zip(CHARTS + PHOTOS, times, strict=True):
        path = args.output / f"{name}.png"
        output = image(path)
        target = ref if name in CHARTS else image(args.pages / f"{name}.jpg")
        if output.shape != target.shape:
            raise RuntimeError(f"Unexpected size for {name}, possibly false deskew: {output.shape}")
        if name in PHOTOS:
            # A standalone photo should be preserved, even if it is shaded.
            change = delta_e(output[::2, ::2], target[::2, ::2])
            rows[name] = dict(photo_change_de=change, change_mae=float(abs(output-target).mean()), cpu_ms=ms)
            continue
        rows[name] = dict(measure(output, ref, labels), cpu_ms=ms)
        if args.ocr:
            rows[name]["cer"] = ocr(path)
        print(f"{name:16}", *(f"{rows[name][field]:9.2f}" for field in fields))
    chart = {k: float(np.mean([rows[name][k] for name in CHARTS])) for k in rows[CHARTS[0]]}
    print(f"{'Mean':16}", *(f"{chart[field]:9.2f}" for field in fields))
    for name in PHOTOS:
        print(f"{name:16} photo change ΔE76 {rows[name]['photo_change_de']:.2f}")
    result = dict(fixtures_sha256=sha(manifest), cases=rows, chart_mean=chart)
    (args.output / "scores.json").write_text(json.dumps(result, indent=2) + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    create = commands.add_parser("generate")
    create.add_argument("pages", type=Path)
    create.add_argument("--fonts", type=Path)
    test = commands.add_parser("score")
    for name in ("pages", "classes", "output"):
        test.add_argument(name, type=Path)
    add_libraries(test)
    test.add_argument("--repeat", type=int, default=3, help="Odd number of timed passes per page")
    test.add_argument("--ocr", action="store_true", help="Measure character error rate with Tesseract")
    args = parser.parse_args()
    if args.command == "score" and (args.repeat <= 0 or args.repeat % 2 == 0):
        parser.error("--repeat must be a positive odd number")
    (generate if args.command == "generate" else score)(args)


if __name__ == "__main__":
    main()
