#!/usr/bin/env python3
"""Bundle the pinned Khatkhan models and runtime without downloading at build time."""
import gzip
import hashlib
import json
import re
import shutil
import sys
import tarfile
import zipfile
from pathlib import Path

source, destination = map(Path, sys.argv[1:])
model_zip = source / "khatkhan-k8.zip"
ort_tgz = source / "onnxruntime-web-1.31.1.tgz"
bidi_tgz = source / "bidi-js-1.0.3.tgz"
for archive, expected in {
    model_zip: "16b9ded6dce81bab1cddeaad3a7e1ef5d237ffbf9c59daf416dd373f049c1a4e",
    ort_tgz: "bdccdb9fbb9ab537247c0c734e9b1d2b1b338b4f2a09faa58f0dc1cfa27c312c",
    bidi_tgz: "a7cc59b071f40782b660352e57da68863510c842d93c0f42efe40c1394658cd2",
}.items():
    with archive.open("rb") as stream:
        digest = hashlib.sha256()
        for chunk in iter(lambda: stream.read(65536), b""):
            digest.update(chunk)
    if digest.hexdigest() != expected:
        raise SystemExit(f"SHA-256 mismatch: {archive.name}")

models = destination / "models"
vendor = destination / "vendor"
models.mkdir(parents=True, exist_ok=True)
vendor.mkdir(parents=True, exist_ok=True)
with zipfile.ZipFile(model_zip) as archive:
    for name in ("rec.onnx", "rec.dict.txt", "numbers.onnx"):
        (models / name).write_bytes(archive.read(name))
    # AGP treats .gz assets as inputs to expand. Give the reader stable, plain-text paths.
    for name in ("lexicon.txt", "words.tsv"):
        (models / (name + ".gz")).unlink(missing_ok=True)
        (models / name).write_bytes(gzip.decompress(archive.read(name + ".gz")))
    (models / "det.onnx").write_bytes(archive.read("det/inference.onnx"))
    detector = archive.read("det/inference.yml").decode()
    keys = {"thresh": "thresh", "boxThresh": "box_thresh", "unclipRatio": "unclip_ratio"}
    thresholds = {target: float(re.search(rf"^\s+{key}:\s*([\d.]+)", detector, re.M)[1])
                  for target, key in keys.items()}
    (models / "detector.json").write_text(json.dumps(thresholds), encoding="utf-8")
    (models / "LICENSE").write_bytes(archive.read("LICENSE"))
    (models / "NOTICE").write_bytes(archive.read("NOTICE"))
for file, selected in (
    (ort_tgz, ("dist/ort.wasm.min.mjs", "dist/ort-wasm-simd-threaded.mjs", "dist/ort-wasm-simd-threaded.wasm")),
    (bidi_tgz, ("dist/bidi.min.mjs", "LICENSE.txt")),
):
    with tarfile.open(file) as archive:
        for member in selected:
            (vendor / Path(member).name).write_bytes(archive.extractfile(f"package/{member}").read())
for name in ("onnxruntime-LICENSE", "onnxruntime-ThirdPartyNotices.txt"):
    shutil.copyfile(source / name, vendor / name)
