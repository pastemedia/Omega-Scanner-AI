"""Build fast and accurate Meitei Mayek LSTMs from scratch on synthetic lines."""
import argparse
import os
import random
import re
import subprocess
from concurrent.futures import ProcessPoolExecutor
from functools import lru_cache
from pathlib import Path

from PIL import Image, ImageDraw, ImageFilter, ImageFont, ImageOps, features

HERE = Path(__file__).resolve().parent
MAIN = HERE.parent / "app/src/main"
REGULAR = MAIN / "res/font/mayek.ttf"
LATIN = MAIN / "assets/latin.ttf"
NOTO = Path("/usr/share/fonts/truetype/noto")
WORDS = (HERE / "mayek_words.txt").read_text(encoding="utf-8").split()
BASES = "".join(map(chr, range(0xABC0, 0xABDB)))
FINALS = "ꯛꯜꯝꯞꯟꯠꯡꯢ"
VOWELS = "ꯣꯤꯥꯦꯧꯨꯩꯪ"
DIGITS = "꯰꯱꯲꯳꯴꯵꯶꯷꯸꯹"
PUNCT = ",-:()?!"


def token(rng):
    kind = rng.random()
    if kind < .36:
        return rng.choice(WORDS)
    if kind < .46:
        return "".join(rng.choices(DIGITS, k=rng.randint(2, 6)))
    # Random syllables teach low-frequency letters and new combinations.
    word = ""
    for _ in range(rng.randint(1, 4)):
        word += rng.choice(BASES)
        if rng.random() < .08:
            word += "꯭" + rng.choice(BASES)
        if rng.random() < .54:
            word += rng.choice(VOWELS)
        if rng.random() < .21:
            word += rng.choice(FINALS)
    return word


def sentence(rng):
    words = [token(rng) for _ in range(rng.randint(2, 5))]
    if rng.random() < .25:
        if rng.random() < .3:
            words[0] = "(" + words[0] + ")"
        else:
            words[0] += rng.choice(",-:")
    if rng.random() < .4:
        words[-1] += rng.choice("꯫꯫꯫꯫꯫꯬?!")
    return " ".join(words)


@lru_cache(maxsize=240)
def font(path, size):
    return ImageFont.truetype(str(path), size)


def render(text, rng, fonts, size=None):
    if size is None:
        size = rng.randint(28, 64)
    face = font(rng.choice(fonts), size)
    sheet = Image.new("L", ((len(text) + 4) * size * 2, size * 3), 255)
    draw = ImageDraw.Draw(sheet)
    x = size
    for run in re.findall(r"[\uabc0-\uabf9]+|[^\uabc0-\uabf9 ]+| ", text):
        if run == " ":
            x += size * rng.uniform(.22, .39)
            continue
        f = face if ord(run[0]) >= 0xABC0 else font(LATIN, size)
        draw.text((x, size * 2), run, font=f, anchor="ls", fill=0)
        x += f.getlength(run)
    # Training uses tight line crops as supplied by Tesseract's layout analysis.
    im = sheet.crop(ImageOps.invert(sheet).getbbox())
    im = im.resize((round(im.width * rng.uniform(.88, 1.12)), im.height), Image.Resampling.LANCZOS)
    im = ImageOps.expand(im, (4, 3), 255)
    if rng.random() < .22:
        im = im.rotate(rng.uniform(-.48, .48), Image.Resampling.BICUBIC, expand=True, fillcolor=255)
    if rng.random() < .36:
        im = im.filter(ImageFilter.GaussianBlur(rng.uniform(.3, 1.05)))
    return im


def batch(job):
    index, fonts = job
    return write_lines(f"lines-{index:03}", random.Random(2701 + index), fonts, render)


def write_lines(name, rng, fonts, renderer, make_text=sentence):
    images = []
    with open(name + ".box", "w", encoding="utf-8") as boxes:
        for page in range(64):
            text = make_text(rng)
            im = renderer(text, rng, fonts)
            images.append(im)
            for char in text + "\t":
                print(char, 0, 0, im.width, im.height, page, file=boxes)
    images[0].save(name + ".tif", save_all=True, append_images=images[1:])
    result = subprocess.run(["tesseract", name + ".tif", name, "--psm", "13", "lstm.train"],
                            stderr=subprocess.PIPE, text=True)
    if result.returncode or not Path(name + ".lstmf").is_file() or not Path(name + ".lstmf").stat().st_size:
        raise RuntimeError(f"Could not generate {name}: {result.stderr}")
    return name + ".lstmf"


def prepare(fonts):
    # Pure Unicode avoids mapping combining signs to a particular consonant.
    chars = list(BASES + FINALS + DIGITS + PUNCT) + ["ꯀ" + c for c in VOWELS + "꯫꯬꯭"]
    Path("alphabet.txt").write_text(" ".join(chars) + "\n", encoding="utf-8")
    subprocess.run(["unicharset_extractor", "--norm_mode", "3", "alphabet.txt"], check=True)
    # Required input even with the identity recoder. No Han radical decomposition.
    Path("radical-stroke.txt").write_text("\n")
    subprocess.run(["combine_lang_model", "--input_unicharset", "unicharset", "--script_dir", ".",
                    "--lang", "mni", "--output_dir", ".", "--pass_through_recoder",
                    "--version_str", "ScanAI Meitei Mayek 1"], check=True)
    with ProcessPoolExecutor(max_workers=3) as pool:
        names = list(pool.map(batch, [(i, fonts) for i in range(82)]))
    Path("train.list").write_text("\n".join(names[:80]) + "\n")
    Path("validation.list").write_text("\n".join(names[80:]) + "\n")


def train(name, spec, rate, iterations):
    starter = "mni/mni.traineddata"
    subprocess.run(["lstmtraining", "--traineddata", starter, "--train_listfile", "train.list",
                    "--model_output", name, "--net_spec", spec, "--learning_rate", str(rate),
                    "--max_iterations", str(iterations)], check=True)
    target = Path("tessdata" if name == "quick" else "accurate/tessdata")
    target.mkdir(parents=True)
    model = target / "mni.traineddata"
    subprocess.run(["lstmtraining", "--stop_training", "--convert_to_int", "--traineddata", starter,
                    "--continue_from", name + "_checkpoint", "--model_output", str(model)], check=True)
    subprocess.run(["lstmeval", "--model", str(model), "--eval_listfile", "validation.list",
                    "--verbosity", "0"], check=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("workdir", type=Path, help="New scratch directory for training")
    parser.add_argument("--font-dir", type=Path, default=NOTO)
    parser.add_argument("--fast-iterations", type=int, default=18000)
    parser.add_argument("--deep-iterations", type=int, default=20000)
    args = parser.parse_args()
    if not features.check("raqm"):
        parser.error("Pillow with RAQM complex text layout is required")
    fonts = [REGULAR, REGULAR] + [args.font_dir.resolve() / f"NotoSansMeeteiMayek-{weight}.ttf"
                                for weight in ("Regular", "Bold")]
    for path in fonts + [LATIN]:
        if not path.is_file():
            parser.error(f"Missing font: {path}")
    args.workdir.mkdir(parents=True, exist_ok=False)
    os.chdir(args.workdir)
    os.environ["OMP_THREAD_LIMIT"] = "1"
    prepare(fonts)
    train("quick", "[1,28,0,1 Ct3,3,10 Mp3,3 Lfys40 Lbx64 O1c1]", .0025, args.fast_iterations)
    train("scan", "[1,36,0,1 Ct3,3,12 Mp3,3 Lfys48 Lbx80 O1c1]", .002, args.deep_iterations)


if __name__ == "__main__":
    main()
