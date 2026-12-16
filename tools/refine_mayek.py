"""Fine-tune the two ScanAI 0.4.1 Mayek networks on degraded synthetic print.

Run train_mayek.py first. Its work directory holds the float checkpoints, line
files and starter alphabet. Never continue training from an integer APK file.
"""
import argparse
import io
import os
import random
import re
import shutil
import subprocess
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

from PIL import Image, ImageFilter, ImageOps, features

from train_mayek import NOTO, REGULAR, render, token, write_lines


def degraded(text, rng, fonts):
    # Include actual small rasters to teach pixel rounding at the vowel marks.
    size = rng.randint(18, 30) if rng.random() < .58 else rng.randint(31, 54)
    image = render(text, rng, fonts, size)
    if rng.random() < .35:
        # Fractional stroke thickening/thinning, preserving narrow gaps.
        other = image.filter(rng.choice([ImageFilter.MinFilter(3), ImageFilter.MaxFilter(3)]))
        image = Image.blend(image, other, rng.uniform(.12, .35))
    if rng.random() < .4:
        image = image.filter(ImageFilter.GaussianBlur(rng.uniform(.25, .72)))
    if rng.random() < .4:
        image = image.point(lambda x: x * .76 + 29)
    if rng.random() < .55:
        with io.BytesIO() as buf:
            image.save(buf, "JPEG", quality=rng.randint(45, 89))
            buf.seek(0)
            with Image.open(buf) as decoded:
                image = decoded.copy()
    # Simulate the app's bilinear enlargement of small print.
    if size <= 30 and rng.random() < .45:
        image = image.resize((image.width * 2, image.height * 2), Image.Resampling.BILINEAR)
    return image


def batch(job):
    index, fonts = job
    return write_lines(f"print-{index:03}", random.Random(61703 + index), fonts, degraded)


def generate(base, font_dir):
    fonts = [REGULAR, *(font_dir / f"NotoSansMeeteiMayek-{weight}.ttf" for weight in ("Regular", "Bold"))]
    for path in fonts:
        if not path.is_file():
            raise FileNotFoundError(path)
    with ProcessPoolExecutor(max_workers=3) as pool:
        batches = list(pool.map(batch, [(i, fonts) for i in range(86)]))
    # Retain clean print in the mix. Never include either evaluation list.
    original = (base / "train.list").read_text().splitlines()
    if len(original) != 80:
        raise ValueError("Expected the original 80 training batches")
    train = batches[:80] + [str(base / name) for name in original[::2]]
    random.Random(5192).shuffle(train)
    Path("train.list").write_text("\n".join(train) + "\n")
    Path("development.list").write_text("\n".join(batches[80:]) + "\n")


def prose(rng):
    # Teach the native full stop within a line, where it can resemble a
    # closing parenthesis. Keep genuine parentheses in the same contexts.
    words = [token(rng) for _ in range(rng.randint(4, 7))]
    middle = rng.randrange(1, len(words) - 1)
    if rng.random() < .18:
        words[middle] = "(" + words[middle] + ")"
    else:
        words[middle] += "꯫"
    if middle + 2 < len(words) and rng.random() < .4:
        words[middle + 2] += "꯫"
    return " ".join(words)


def prose_batch(job):
    index, fonts = job
    return write_lines(f"prose-{index:03}", random.Random(89210 + index), fonts, degraded, prose)


def generate_prose(base, font_dir):
    fonts = [REGULAR, *(font_dir / f"NotoSansMeeteiMayek-{weight}.ttf" for weight in ("Regular", "Bold"))]
    with ProcessPoolExecutor(max_workers=3) as pool:
        batches = list(pool.map(prose_batch, [(i, fonts) for i in range(36)]))
    # Rehearse ordinary lines to avoid adapting exclusively to punctuation.
    original = (base / "train.list").read_text().splitlines()
    train = batches[:32] + [f"print-{i:03}.lstmf" for i in range(32)] + [str(base / f) for f in original[:16]]
    random.Random(316).shuffle(train)
    Path("prose.list").write_text("\n".join(train) + "\n")
    Path("punctuation.list").write_text("\n".join(batches[32:]) + "\n")


def select_model(name):
    # Each validation set gets one vote regardless of how many lines it has.
    # Never select against the final page benchmark.
    log = Path(f"prose-{name}.log").read_text()
    errors = [float(s) for s in re.findall(r"BCER eval=([0-9.]+)", log)]
    if len(errors) != 9:
        raise ValueError(f"Expected three evaluations of each of three {name} models")
    first = min(range(0, 9, 3), key=lambda i: sum(errors[i:i+3]))
    return f"prose-{name}-{1000 * (first // 3 + 1)}"


def refine(job):
    name, base, steps, rate, prose_stage = job
    checkpoint = (Path.cwd() if prose_stage else base) / (name + "_checkpoint")
    interval = 1000 if prose_stage else 2000
    name = f"prose-{name}" if prose_stage else name
    training = "prose.list" if prose_stage else "train.list"
    evaluations = [(Path.cwd(), "development.list"), (base, "validation.list")]
    if prose_stage:
        evaluations.append((Path.cwd(), "punctuation.list"))
    starter = base / "mni/mni.traineddata"
    with open(name + ".log", "w") as log:
        for count in range(interval, steps + 1, interval):
            # Tesseract resets iteration and sample counters when starting from a
            # different prefix. Reuse one trainer prefix across evaluation points.
            prefix = f"{name}-{count}"
            restart = ["--reset_learning_rate", "--learning_rate", str(rate)] if count == interval else []
            subprocess.run(["lstmtraining", "--continue_from", checkpoint, "--traineddata", starter,
                            "--train_listfile", training, "--model_output", name,
                            *restart, "--max_iterations", str(count)], stdout=log, stderr=log, check=True)
            checkpoint = Path(name + "_checkpoint")
            if prose_stage:
                shutil.copyfile(checkpoint, prefix + ".checkpoint")
            model = Path(prefix + ".traineddata")
            subprocess.run(["lstmtraining", "--stop_training", "--convert_to_int",
                            "--traineddata", starter, "--continue_from", checkpoint,
                            "--model_output", model], check=True)
            for work, lines in evaluations:
                print(f"{model} on {lines}", file=log, flush=True)
                subprocess.run(["lstmeval", "--model", model.resolve(), "--eval_listfile", lines,
                                "--verbosity", "0"], cwd=work, stdout=log, stderr=log, check=True)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("base", type=Path, help="Completed train_mayek.py work directory")
    p.add_argument("output", type=Path, help="New directory outside the APK")
    p.add_argument("--font-dir", type=Path, default=NOTO)
    p.add_argument("--steps", type=int, default=8000)
    p.add_argument("--rate", type=float, default=.0006)
    args = p.parse_args()
    base = args.base.resolve()
    font_dir = args.font_dir.resolve()
    if args.steps <= 0 or args.steps % 2000 or args.rate <= 0:
        p.error("Use a positive multiple of 2000 steps and a positive learning rate")
    if not features.check("raqm"):
        p.error("Pillow with RAQM required")
    for name in ("quick_checkpoint", "scan_checkpoint", "mni/mni.traineddata", "train.list", "validation.list"):
        if not (base / name).is_file():
            p.error(f"Missing {base / name}")
    os.environ["OMP_THREAD_LIMIT"] = "1"
    args.output.mkdir(parents=True)
    os.chdir(args.output)
    generate(base, font_dir)
    generate_prose(base, font_dir)
    with ProcessPoolExecutor(max_workers=2) as pool:
        for steps, rate, second in [(args.steps, args.rate, False), (3000, .00045, True)]:
            list(pool.map(refine, [(name, base, steps, rate, second) for name in ("quick", "scan")]))
    for name, folder in [("quick", "tessdata"), ("scan", "accurate/tessdata")]:
        chosen = select_model(name)
        target = Path("selected") / folder
        target.mkdir(parents=True)
        shutil.copyfile(chosen + ".traineddata", target / "mni.traineddata")
        shutil.copyfile(chosen + ".checkpoint", Path("selected") / (name + "_checkpoint"))
        print(f"{chosen} selected for {target}")


if __name__ == "__main__":
    main()
