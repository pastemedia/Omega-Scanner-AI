"""Continue the two 0.6 Meitei Mayek networks on small, scanned printed lines.

Use the floating-point trainers from the 0.5 kit (also shipped in 0.6 as
integer models). The page benchmarks are never loaded here. Requires
Tesseract 5 training tools, Pillow with RAQM and Noto Sans Meetei Mayek.
"""
import argparse
from concurrent.futures import ProcessPoolExecutor
import hashlib
import io
import json
import os
from pathlib import Path
import random
import re
import shutil
import subprocess

from PIL import Image, ImageFilter, features
import train_mayek as base
import refine_mayek as prior

PARENTS = {
    "quick": ("tessdata", "af766a3e9b89da02ffb1e30c1c99e873b912c83ea0855a233c34ff1320e6bb02"),
    "scan": ("accurate/tessdata", "aa80b7e296259e43b83de11c3df13049fa4a11ce58ad3b1ce65913750f0bdc96"),
}
INTERVAL = 1200
# Separate seeds and renderers for print, numeric and rehearsal lines.
GROUPS = {"print": (56, 6), "number": (16, 4), "review": (24, 0)}


def print_line(rng):
    def word():
        if rng.random() < .52:
            return rng.choice(base.WORDS)
        if rng.random() < .35:
            # Preserve diacritics adjacent to final letters, including rare pairs.
            return rng.choice(base.BASES) + rng.choice(base.VOWELS) + rng.choice(base.FINALS)
        return base.token(rng)
    words = [word() for _ in range(rng.randint(3, 6))]
    if rng.random() < .35:
        i = rng.randrange(len(words)-1)
        words[i] += rng.choice("꯫꯫,:")
    if rng.random() < .74:
        words[-1] += rng.choice("꯫꯫꯫꯫꯫!?")
    return " ".join(words)


def numeric_line(rng):
    digits = "".join(rng.choices(base.DIGITS, k=rng.randint(1, 5)))
    if rng.random() < .45:
        digits += rng.choice("-:,") + "".join(rng.choices(base.DIGITS, k=rng.randint(2, 4)))
    if rng.random() < .4:
        digits = "(" + digits + ")"
    return " ".join((rng.choice(base.WORDS), digits, base.token(rng), rng.choice(base.WORDS))) + rng.choice(["", "꯫"])


def scan_line(text, rng, fonts):
    # Render small sizes directly as well as resampling larger type.
    size = rng.randint(17, 30) if rng.random() < .68 else rng.randint(31, 49)
    scale = rng.choice((1, 1, 2))
    im = base.render(text, rng, fonts, size*scale)
    if scale > 1:
        im = im.resize((im.width//scale, im.height//scale), Image.Resampling.LANCZOS)
    if rng.random() < .48:
        stroke = rng.choice((ImageFilter.MinFilter(3), ImageFilter.MaxFilter(3)))
        im = Image.blend(im, im.filter(stroke), rng.uniform(.10, .35))
    if rng.random() < .66:
        im = im.filter(ImageFilter.GaussianBlur(rng.uniform(.22, .83)))
    gamma = rng.uniform(.78, 1.52)
    ink = rng.randint(0, 92)
    white = rng.randint(222, 255)
    im = im.point([round(ink + (white-ink)*(x/255)**gamma) for x in range(256)])
    if rng.random() < .66:
        with io.BytesIO() as buf:
            im.save(buf, "JPEG", quality=rng.randint(53, 95))
            buf.seek(0)
            with Image.open(buf) as jpeg:
                im = jpeg.copy()
    if size <= 30 and rng.random() < .42:
        im = im.resize((im.width*2, im.height*2), Image.Resampling.BILINEAR)
    return im


def batch(job):
    group, index, fonts = job
    rng = random.Random(735201 + 1000*list(GROUPS).index(group) + index)
    name = f"{group}-{index:03}"
    if group == "review":
        return base.write_lines(name, rng, fonts, prior.degraded,
                                prior.prose if index % 2 == 0 else base.sentence)
    make_text = numeric_line if group == "number" else print_line
    return base.write_lines(name, rng, fonts, scan_line, make_text)


def make_data(font_dir):
    fonts = [base.REGULAR, *(font_dir / f"NotoSansMeeteiMayek-{w}.ttf" for w in ("Regular", "Bold"))]
    for path in fonts + [base.LATIN]:
        if not path.is_file():
            raise FileNotFoundError(path)
    training, validation = [], {}
    with ProcessPoolExecutor(max_workers=3) as workers:
        for group, (train, dev) in GROUPS.items():
            files = list(workers.map(batch, [(group, i, fonts) for i in range(train+dev)]))
            training.extend(files[:train])
            if dev:
                validation[group] = files[train:]
        # Rebuild the three legacy development sets using their original generators.
        clean_fonts = [base.REGULAR, *fonts]
        validation["clean"] = list(workers.map(base.batch, [(i, clean_fonts) for i in (80, 81)]))
        validation["degraded"] = list(workers.map(prior.batch, [(i, fonts) for i in range(80, 86)]))
        validation["punctuation"] = list(workers.map(prior.prose_batch, [(i, fonts) for i in range(32, 36)]))
    random.Random(86106).shuffle(training)
    for name, items in {"train": training, **validation}.items():
        Path(name + ".list").write_text("\n".join(items) + "\n")
    return list(validation)


def export(starter, checkpoint, output):
    subprocess.run(["lstmtraining", "--stop_training", "--convert_to_int", "--traineddata", starter,
                    "--continue_from", checkpoint, "--model_output", output], check=True)


def evaluate(model, sets, log):
    scores = {}
    for name in sets:
        result = subprocess.run(["lstmeval", "--model", model, "--eval_listfile", name+".list",
                                 "--verbosity", "0"], text=True, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, check=True)
        scores[name] = float(re.search(r"BCER eval=([0-9.]+)", result.stdout)[1])
    print(model, json.dumps(scores), file=log, flush=True)
    return scores


def objective(row):
    # Give equal total weight to the new tasks and the three legacy sets.
    return (row["print"]+row["number"])/4 + sum(row[k] for k in ("clean","degraded","punctuation"))/6


def select(results):
    # A candidate must also stay within 0.10 percentage points of each legacy result.
    eligible = [k for k, scores in results.items()
                if all(scores[s] <= results[0][s]+.10 for s in ("clean","degraded","punctuation"))]
    return min(eligible, key=lambda k: objective(results[k]))


def fit(starter, checkpoint, prefix, training_list, interval, steps, rate, parent, sets, log_path):
    # Keep a consistent prefix across evaluations. Tesseract resets its
    # counters on a different prefix, including for the clean-print stage.
    with open(log_path, "w") as log:
        results = {0: evaluate(parent, sets, log)}
        for count in range(interval, steps + 1, interval):
            options = ["--reset_learning_rate", "--learning_rate", rate] if count == interval else []
            subprocess.run(["lstmtraining", "--continue_from", checkpoint, "--traineddata", starter,
                            "--model_output", prefix, "--train_listfile", training_list,
                            *options, "--max_iterations", str(count)], stdout=log, stderr=log, check=True)
            checkpoint = Path(prefix + "_checkpoint")
            stem = f"{prefix}-{count}"
            shutil.copyfile(checkpoint, stem + ".checkpoint")
            export(starter, checkpoint, stem + ".traineddata")
            results[count] = evaluate(stem + ".traineddata", sets, log)
    return results


def train(job):
    name, parents, sets, steps = job
    folder, expected = PARENTS[name]
    starter = parents / "mni/mni.traineddata"
    checkpoint = parents / (name+"_checkpoint")
    prefix = f"page-{name}"
    parent = Path(prefix+"-0.traineddata")
    export(starter, checkpoint, parent)
    if hashlib.sha256(parent.read_bytes()).hexdigest() != expected:
        raise ValueError(f"The {name} parent does not reproduce the 0.6 model")
    results = fit(starter, checkpoint, prefix, "train.list", INTERVAL, steps, "0.00035",
                  parent, sets, name + ".log")
    best = select(results)
    target = Path("selected") / folder
    target.mkdir(parents=True)
    shutil.copyfile(f"{prefix}-{best}.traineddata", target / "mni.traineddata")
    source = Path(f"{prefix}-{best}.checkpoint") if best else parents / (name+"_checkpoint")
    shutil.copyfile(source, Path("selected") / (name+"_checkpoint"))
    return name, {"selected": best, "scores": results}


def rehearse_fast(font_dir, parents, steps):
    """Restore clean-print coverage when the first round fails a legacy limit."""
    sets = ["print","number","clean","degraded","punctuation"]
    fonts = [base.REGULAR, base.REGULAR] + [
        font_dir / f"NotoSansMeeteiMayek-{w}.ttf" for w in ("Regular", "Bold")]
    # Match the original high-resolution type distribution with fresh seeds.
    clean = [base.batch((i, fonts)) for i in range(120,152)]
    for group, count in [("number", 8), ("print", 12), ("review", 8)]:
        clean.extend(f"{group}-{i:03}.lstmf" for i in range(count))
    random.Random(15713).shuffle(clean)
    Path("rehearse.list").write_text("\n".join(clean)+"\n")
    starter = parents / "mni/mni.traineddata"
    checkpoint = Path(f"page-quick-{steps}.checkpoint")
    results = fit(starter, checkpoint, "rehearse", "rehearse.list", 800, 2400, "0.00030",
                  "page-quick-0.traineddata", sets, "rehearse.log")
    best = select(results)
    if best:
        shutil.copyfile(f"rehearse-{best}.traineddata", "selected/tessdata/mni.traineddata")
        shutil.copyfile(f"rehearse-{best}.checkpoint", "selected/quick_checkpoint")
    result = {"selected": best, "scores": results}
    Path("rehearsal.json").write_text(json.dumps(result, indent=2)+"\n")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("checkpoints", type=Path, help="0.5 kit checkpoints directory")
    parser.add_argument("output", type=Path, help="New directory outside the APK")
    parser.add_argument("--font-dir", type=Path, default=base.NOTO)
    parser.add_argument("--steps", type=int, default=4800)
    args = parser.parse_args()
    if args.steps < INTERVAL or args.steps % INTERVAL:
        parser.error(f"Use a positive multiple of {INTERVAL} steps")
    if not features.check("raqm"):
        parser.error("Pillow with RAQM is required")
    parents, fonts = args.checkpoints.resolve(), args.font_dir.resolve()
    for name in ("quick_checkpoint", "scan_checkpoint", "mni/mni.traineddata"):
        if not (parents / name).is_file():
            parser.error(f"Missing {parents/name}")
    os.environ["OMP_THREAD_LIMIT"] = "1"
    args.output.mkdir(parents=True)
    os.chdir(args.output)
    sets = make_data(fonts)
    with ProcessPoolExecutor(max_workers=2) as pool:
        data = dict(pool.map(train, [(name, parents, sets, args.steps) for name in PARENTS]))
    Path("scores.json").write_text(json.dumps(data, indent=2)+"\n")
    if not data["quick"]["selected"]:
        data["quick_rehearsal"] = rehearse_fast(fonts, parents, args.steps)
    print(json.dumps(data, indent=2))


if __name__ == "__main__":
    main()
