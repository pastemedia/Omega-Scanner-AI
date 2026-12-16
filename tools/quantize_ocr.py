#!/usr/bin/env python3
"""Quantize the three v0.4 Deep OCR assets with Tesseract 5.5.0.

python tools/quantize_ocr.py v0.4/app/src/main/assets/accurate/tessdata /tmp/deep-int
"""

import argparse
import hashlib
from pathlib import Path
import subprocess
import tempfile


SOURCE_SHA256 = {
    "eng": "8280aed0782fe27257a68ea10fe7ef324ca0f8d85bd2fd145d1c2b560bcb66ba",
    "ben": "1cd0129288d1f74f6661c35e638e487bd146a66bb732ecd9e011e48dcb0df623",
    "mni": "1015dabea5c36c19e3d0cf50e1aebf2d13f818efa19513472f5ca8434e393251",
}


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def run(*args):
    return subprocess.check_output(args, stderr=subprocess.STDOUT, text=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("source", type=Path, help="Directory of original floating-point .traineddata files")
    parser.add_argument("output", type=Path, help="New directory for quantized models")
    args = parser.parse_args()
    if args.output.exists() or args.output.is_symlink():
        parser.error("Choose a new output directory")
    for code, checksum in SOURCE_SHA256.items():
        src = args.source / f"{code}.traineddata"
        if not src.is_file() or digest(src) != checksum:
            parser.error(f"Missing or unexpected v0.4 source file {src}")
    for tool in ("combine_tessdata", "lstmtraining"):
        if run(tool, "--version").strip() != "5.5.0":
            parser.error(f"Expected {tool} 5.5.0")

    args.output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.output.parent) as temp:
        for code in SOURCE_SHA256:
            src = args.source / f"{code}.traineddata"
            network = Path(temp) / f"{code}.lstm"
            model = Path(temp) / src.name
            run("combine_tessdata", "-e", src, network)
            run("lstmtraining", "--stop_training", "--convert_to_int", "--continue_from", network,
                "--traineddata", src, "--model_output", model)
            if "int_mode=1," not in run("combine_tessdata", "-l", model):
                parser.error(f"Integer model validation failed for {code}")
        args.output.mkdir()
        for model in sorted(Path(temp).glob("*.traineddata")):
            print(digest(model), model.name)
            model.rename(args.output / model.name)


if __name__ == "__main__":
    try:
        main()
    except subprocess.CalledProcessError as exc:
        raise SystemExit(exc.output) from exc
    except OSError as exc:
        raise SystemExit(str(exc)) from exc
