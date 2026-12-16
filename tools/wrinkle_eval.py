#!/usr/bin/env python3
"""Synthetic full-page Smart evaluation. Requires numpy, scipy, Pillow and DejaVu fonts.

python tools/wrinkle_eval.py make /tmp/folds --seed 9081
python tools/wrinkle_eval.py process /tmp/folds app/build/tmp/kotlin-classes/debug /tmp/result
python tools/wrinkle_eval.py score /tmp/folds /tmp/result

The optional process step uses the desktop Java / OpenCV adapter from cleanup_eval.py.
The score step accepts one or more directories of matching output PNGs. Use fresh
directories and the same input folder for all runs. Ground truth is the undeformed
digital print. The scenes are synthetic and do not simulate severe folds or tears.

Shadow, p95 and paper are residual darkness (255 minus brightness) in shadowed
blank areas, their dark tail and all blank areas. Ink, pale and rule are contrast
against nearby paper. Visible is the percentage of pale letter cores exceeding
20 levels of contrast. Stamp is mean RGB channel spread. Fill is gray background
darkness on a form. Tones and ramp are absolute errors on a clean gray chart.
Grid is darkness of one-pixel table dividers. Bend is RMS deviation from a
straight line in pixels and match is normalized correlation with reference text.
Means give each applicable sheet equal weight.
"""
import argparse
import hashlib
import io
import json
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont
from scipy import ndimage

W, H = 1024, 1360
# Separate the geometry test from the pixel-aligned measurements of ink and paper.
CONTROLS = ("flat", "form", "sparse", "table")
SHADOWS = ("narrow", "oblique", "broad", "cross", "crumple", "creases", "form_cross", "sparse_fold")
CURVES = ("bow", "arched", "ripple", "valley", "ridge", "waves")
# Keep the chart last to preserve the random sequence of the other fixtures.
CASES = CONTROLS[:3] + SHADOWS + CURVES + ("table",)
NOTES = (
    "Keep each bundle on a dry shelf away from direct sunlight.",
    "Sheets from the same batch should have matching grain.",
    "Check that every sheet lies flat before the first pass.",
    "Leave space for a handwritten date below the signature.",
    "Record the weight and size printed on the outer wrapper.",
    "Allow time for the ink to dry before binding the book.",
    "Check small letters with a lens under a steady light.",
    "A second reader should proofread the final copy today.",
    "Send the approved colour sample with the original order.",
    "Match the first page of each bundle to the signed proof.",
    "We need two copies of the revised list for the workshop.",
    "Confirm the quantity and delivery date with the customer.",
)


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def chart(case, rng, fonts):
    page = Image.new("RGB", (W, H), "white")
    draw = ImageDraw.Draw(page)
    dark, pale = (30,)*3, (193,)*3

    def line(x, y, content, size, tone=dark, face="Sans"):
        face = f"DejaVu{face}.ttf"
        font = ImageFont.truetype(str(fonts / face) if fonts else face, size)
        draw.text((x, y), content, font=font, fill=tone)

    form, sparse = case.startswith("form"), case.startswith("sparse")
    title = "Delivery record" if form or sparse else "Paper and print checks"
    line(65, 56, "Print samples" if case == "table" else title, 42, dark, "Sans-Bold")
    line(66, 119, f"Workshop copy     /     Order {rng.integers(10520, 99854)}     /     17 June 2026", 22)
    draw.line((65, 173, 953, 173), fill=(132,)*3)
    if case == "table":
        for i, value in enumerate((245, 225, 200, 165, 128)):
            x = 65 + 183*i
            draw.rectangle((x, 218, x+156, 337), fill=(value,)*3)
            line(x, 350, f"Gray {value}", 20)
        for x in range(65, 954):
            value = round(142 + 104*(x-65)/888)
            draw.line((x, 431, x, 553), fill=(value,)*3)
        line(65, 572, "Continuous gray scale", 21)
        for i in range(8):
            y = 696 + 64*i
            draw.line((65, y, 953, y), fill=(146,)*3)
            if i == 7:
                break
            line(84, y+16, f"Sheet {i+1}", 22)
            line(288, y+16, f"Offset paper      {70+5*i} gsm", 21)
            line(780, y+16, f"{500+50*i} pcs", 21)
        for x in (65, 263, 749, 953):
            draw.line((x, 696, x, 1144), fill=(146,)*3)
        line(65, 1210, "Sample only     /     Please keep for reference", 22, pale)
    elif form or sparse:
        line(65, 248, "Received by", 25)
        line(605, 249, "Batch 0245   /   Page 3", 23, pale)
        for k in range(8 if form else 1):
            y = 339 + k*84
            if form:
                draw.rectangle((65, y-14, 953, y+48), fill=(202,)*3 if k % 2 else (229,)*3)
                line(90, y, f"Item {27+k}          Packing list       120 gsm", 23)
                line(801, y, f"{33*k+54}.00", 23)
            else:
                draw.line((65, y, 953, y), fill=(182,)*3)
        line(65, 1062, "Checked against the signed proof", 22, pale)
        line(65, 1130, "Signature", 22, dark)
        draw.line((65, 1216, 535, 1216), fill=(141,)*3)
        red, blue = (176, 34, 54), (38, 79, 183)
        draw.rounded_rectangle((652, 1086, 946, 1198), 11, outline=red, width=6)
        line(720, 1108, "PAID", 54, red, "Sans-Bold")
        draw.ellipse((335, 202, 519, 386), outline=blue, width=4)
        line(377, 273, "FILED", 30, blue, "Sans-Bold")
    else:
        size = int(rng.integers(22, 25))
        face = rng.choice(["Sans", "Serif"])
        for i in range(25):
            y = 205 + i*39 + (i//5)*19
            text = f"{i+1:02d}    " + rng.choice(NOTES)
            line(73, y, text, size, pale if i in (7, 19) and case not in CURVES else dark, face)
        line(73, 1284, "End of checklist     /     Retain this copy", 19, pale)
    return page


def scene(page, case, rng, vary):
    y, x = np.ogrid[:H, :W]
    x, y = x.astype(np.float32)/W, y.astype(np.float32)/H
    if case in CURVES:
        bow = 1 - 8*(x-.5)**2
        bend = {
            "bow": bow*13,
            "arched": -bow*20,
            "ripple": 11*np.cos(2*np.pi*x),
            "valley": 22*np.exp(-((x-.47)/.17)**2) - 7,
            "ridge": 9 - 25*np.exp(-((x-.61)/.20)**2),
            "waves": 10*np.sin(3*np.pi*x+.20),
        }[case]
        bend = bend*rng.uniform(.90, 1.10)*(1 + rng.uniform(-.34, .34)*(y-.5))
        source = np.asarray(page.convert("L"))
        warped = ndimage.map_coordinates(source, np.broadcast_arrays(y*H-bend, x*W), order=1, mode="nearest")
        page = Image.fromarray(warped).convert("RGB")

    # A dark trough, a softer highlight and small variations along the fold.
    light = np.ones((H, W), np.float32)

    def fold(cx, cy, angle, width, depth, length=2.0):
        if vary:
            cx += rng.uniform(-.05, .05)
            cy += rng.uniform(-.05, .05)
            angle += rng.uniform(-13, 13)
            width *= rng.uniform(.8, 1.2)
            depth *= rng.uniform(.83, 1.17)
        a = np.radians(angle)
        u = (x-cx)*np.cos(a)+(y-cy)*np.sin(a)
        v = (y-cy)*np.cos(a)-(x-cx)*np.sin(a)
        t = (u + .003*np.sin(15*v+rng.uniform(0, 6)))/width
        shape = np.exp(-t*t) - .32*np.exp(-((t-1.8)/1.25)**2)
        light[:] *= 1 - depth*shape*np.exp(-(v/length)**2)

    if case in ("narrow", "sparse_fold", "valley"):
        fold(rng.uniform(.42, .49), .5, 2, .009, .37)
    elif case in ("oblique", "ridge"):
        fold(.59, .5, 27, .018, .31)
    elif case in ("broad", "arched"):
        fold(.43, .5, -9, .064, .42)
    elif case in ("cross", "form_cross", "ripple"):
        fold(.49, .5, 3, .024, .32)
        fold(.5, .57, 88, .011, .28)
    elif case in ("crumple", "creases", "waves"):
        for _ in range(24 if case == "crumple" else 10):
            fold(*rng.uniform(.05, .95, 2), rng.uniform(0, 180), rng.uniform(.006, .026),
                 rng.uniform(.17, .36), rng.uniform(.08, .33))
    if case in CONTROLS or case == "bow":
        return page, light
    # The shadow mask isolates dark paper independently of ink and sensor noise.
    lamp = (.93-.10*y+.035*x)*light
    pixels = np.asarray(page.filter(ImageFilter.GaussianBlur(.46)), np.float32)*lamp[..., None]
    pixels += rng.standard_normal(pixels.shape, dtype=np.float32)*1.20
    stream = io.BytesIO()
    Image.fromarray(pixels.clip(0, 255).round().astype("uint8")).save(stream, "JPEG", quality=93)
    return Image.open(stream).convert("RGB"), light


def make(args):
    rng = np.random.default_rng(args.seed)
    root = args.pages
    (root / "input").mkdir(parents=True)
    (root / "reference").mkdir()
    for case in CASES:
        page = chart(case, rng, args.fonts)
        photo, light = scene(page, case, rng, args.vary)
        photo.save(root / "input" / f"{case}.png")
        page.save(root / "reference" / f"{case}.png")
        if case in SHADOWS:
            Image.fromarray(light < .89).save(root / "reference" / f"{case}-shadow.png")
    hashes = {str(p.relative_to(root)): sha(p) for p in sorted(root.glob("*/*.png"))}
    manifest = dict(seed=args.seed, vary=args.vary, files=hashes)
    (root / "fixtures.json").write_text(json.dumps(manifest, indent=2)+"\n")


def verify(root):
    files = json.loads((root / "fixtures.json").read_text())["files"]
    cases = [case for case in CASES if f"input/{case}.png" in files]
    if not cases:
        raise ValueError("No wrinkle fixtures in manifest")
    for case in cases:
        names = [f"input/{case}.png", f"reference/{case}.png"]
        if case in SHADOWS:
            names.append(f"reference/{case}-shadow.png")
        for name in names:
            if sha(root / name) != files.get(name):
                raise ValueError(f"Changed fixture {name}")
    return cases


def process(args):
    from cleanup_eval import BRIDGE
    from image_eval import run_bridge
    cases = verify(args.pages)
    args.output.mkdir(parents=True)
    inputs = ["1"]
    for case in cases:
        inputs.extend([args.pages / "input" / f"{case}.png", args.output / f"{case}.png"])
    run_bridge(args, "CleanupBridge", BRIDGE, inputs)


def main():
    from image_eval import add_libraries
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    create = commands.add_parser("make")
    create.add_argument("pages", type=Path)
    create.add_argument("--seed", type=int, default=9081)
    create.add_argument("--fonts", type=Path)
    create.add_argument("--vary", action="store_true", help="Also vary fold depth, width, position and angle")
    scan = commands.add_parser("process")
    for name in ("pages", "classes", "output"):
        scan.add_argument(name, type=Path)
    add_libraries(scan)
    test = commands.add_parser("score")
    test.add_argument("pages", type=Path)
    test.add_argument("outputs", type=Path, nargs="+")
    args = parser.parse_args()
    {"make": make, "process": process, "score": score}[args.command](args)


def measure_tones(root, case, image, reference):
    """Only compare printed pixels on pages without simulated text displacement."""
    if image.size != (W, H):
        raise ValueError(f"Unexpected deskew of a straight sheet {case}: {image.size}")
    lum = np.asarray(image.convert("L"), np.float32)
    ref = np.asarray(reference.convert("L"))
    y, x = np.ogrid[:H, :W]
    paper = ndimage.minimum_filter(ref, 11) == 255
    paper[:8] = paper[-8:] = paper[:, :8] = paper[:, -8:] = False
    local = ndimage.uniform_filter(lum*paper, 65) / np.maximum(
        .001, ndimage.uniform_filter(paper.astype(np.float32), 65))
    contrast = local-lum
    scores = dict(paper=float(255-lum[paper].mean()))
    if case in SHADOWS:
        shadow = np.asarray(Image.open(root / "reference" / f"{case}-shadow.png"))
        dark = 255-lum[paper & shadow]
        scores.update(shadow=float(dark.mean()), p95=float(np.percentile(dark, 95)))

    marked = case.startswith(("form", "sparse"))
    bold = (ref <= 45) & ((y < 160) if marked or case == "table" else (y > 200))
    if case == "table":
        pale = (y > 1205) & (ref == 193)
        steps = (y >= 218) & (y <= 337) & (ref < 255)
        scores["tones"] = float(np.abs(ref[steps]-lum[steps]).mean())
        ramp = np.s_[431:554, 65:954]
        scores["ramp"] = float(np.abs(ref[ramp]-lum[ramp]).mean())
        scores["grid"] = float(255-lum[696:1145:64, 65:954].mean())
    elif marked:
        pale = (ref == 193) & (((x > 600) & (y > 245) & (y < 295)) |
                             ((x < 600) & (y > 1055) & (y < 1105)))
        rgb = np.asarray(image, np.float32)
        stamp = np.ptp(np.asarray(reference), axis=2) >= 130
        scores["stamp"] = float(np.ptp(rgb[stamp], axis=1).mean())
        if case.startswith("form"):
            # Alternate gray rows, well clear of text, measured against white.
            scores["fill"] = float(255-lum[(x > 612) & (x < 775) & (ref == 202)].mean())
    else:
        pale = (ref == 193) & (((y >= 497) & (y < 534)) | ((y >= 1003) & (y < 1040)) | (y >= 1280))
    scores.update(ink=float(contrast[bold].mean()), pale=float(contrast[pale].mean()),
                  visible=float(100*(contrast[pale] > 20).mean()),
                  rule=float(contrast[173, 65:954].mean()))
    return scores


def residual(page, ref):
    # Match small patches of the actual glyphs in each of five printed paragraphs.
    # Cross-correlate with the known original over ±30 px of vertical travel.
    errors, matches = [], []
    for top in range(200, 1200, 214):
        offsets, positions = [], []
        for x in range(72, 872, 32):
            mark = ref[top:top+196, x:x+32]
            if np.sum(mark < 160) < 120:
                continue
            candidates = np.lib.stride_tricks.sliding_window_view(
                page[top-30:top+226, x:x+32], mark.shape)[:, 0]
            norm = candidates-candidates.mean(axis=(1, 2), keepdims=True)
            target = mark-mark.mean()
            corr = np.einsum("ijk,jk->i", norm, target) / np.maximum(
                1., np.sqrt(np.einsum("ijk,ijk->i", norm, norm)*np.sum(target**2)))
            k = int(corr.argmax())
            peak = k-30
            if 0 < k < len(corr)-1:
                left, center, right = corr[k-1:k+2]
                peak += .5*(right-left)/max(1e-6, 2*center-left-right)
            matches.append(corr[k])
            positions.append(x)
            offsets.append(peak)
        # A global shift or straight slope is not curvature.
        line = np.polyval(np.polyfit(positions, offsets, 1), positions)
        errors.extend(offsets-line)
    return dict(bend=float(np.sqrt(np.mean(np.square(errors)))), match=float(np.mean(matches)))


def measure_curve(image, reference):
    page = np.asarray(image.convert("L"), np.float32)
    ref = np.asarray(reference.convert("L"), np.float32)
    if image.size == (W, H):
        return residual(page, ref)
    # The existing Smart deskew expands the bitmap. Recover its rotation from
    # the canvas size and choose the sign by the best match to the print.
    trials = []
    for radians in np.radians(np.arange(-100, 101)/10):
        c, s = np.cos(radians), np.sin(radians)
        matrix = np.array([[c, -s], [s, c]])
        if tuple(np.ceil(abs(matrix) @ [H, W])) != page.shape:
            continue
        shift = (np.array(page.shape)-1)/2 - matrix @ [(H-1)/2, (W-1)/2]
        restored = ndimage.affine_transform(page, matrix, shift, (H, W), order=1, cval=255)
        trials.append(residual(restored, ref))
    if not trials:
        raise ValueError(f"Unexpected output dimensions {image.size}")
    return max(trials, key=lambda row: row["match"])


def score(args):
    cases = verify(args.pages)
    fields = ("shadow", "p95", "paper", "ink", "pale", "visible", "rule",
              "stamp", "fill", "tones", "ramp", "grid", "bend", "match")

    def display(name, row):
        print(f"{name:14}", *(f"{row[k]:7.2f}" if k in row else "      -" for k in fields))

    for output in args.outputs:
        print(output)
        print(" "*14, *(f"{k:>7}" for k in fields))
        rows, means = {}, {}
        for label, group in (("control", CONTROLS), ("shadow", SHADOWS), ("curved", CURVES)):
            group = [name for name in group if name in cases]
            for case in group:
                ref = Image.open(args.pages / "reference" / f"{case}.png").convert("RGB")
                page = Image.open(output / f"{case}.png").convert("RGB")
                rows[case] = measure_curve(page, ref) if case in CURVES else measure_tones(args.pages, case, page, ref)
                display(case, rows[case])
            means[label] = {}
            for k in fields:
                values = [rows[case][k] for case in group if k in rows[case]]
                if values:
                    means[label][k] = float(np.mean(values))
            display(f"{label} mean", means[label])
        result = dict(fixtures_sha256=sha(args.pages / "fixtures.json"), means=means, cases=rows)
        (output / "scores.json").write_text(json.dumps(result, indent=2, allow_nan=False)+"\n")


if __name__ == "__main__":
    main()
