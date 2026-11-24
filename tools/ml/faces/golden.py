# SPDX-License-Identifier: GPL-3.0-or-later
"""The Mac's answer for People's runners on one public photo, for the emulator test to match.

Runs InsightFace's SCRFD and MobileFaceNet (the pinned buffalo_sc files) on an LFW image with the
app's own steps, written here again in Python: the photo top-left on a black 640 px square as
(v - 127.5) / 128, SCRFD's outputs decoded (score floor 0.5, NMS 0.4), the best face's 5 points
fitted to ArcFace's template (least-squares similarity) and warped to a 112 px chip, the chip as
(v - 127.5) / 127.5, the vector made unit length. LFW photos are 250 px, so nothing is resized.

Writes face.jpg and golden.json under .cache/ml/out/golden/, then pushes them with the two model
files to the emulator's /data/local/tmp/lightview-ml/, where engine/ml's PeopleRunnersTest finds them (and skips without).

Usage: tools/ml/env.sh python -I tools/ml/faces/golden.py [lfw/lfw/<person>/<image>.jpg]
"""

import json
import os
import shutil
import subprocess
import sys
from pathlib import Path

import cv2
import numpy as np
import onnxruntime

ROOT = Path(__file__).resolve().parents[3]
MODELS = ROOT / ".cache/ml/models/insightface-buffalo-sc"
OUT = ROOT / ".cache/ml/out/golden"
ARCFACE = np.array([[38.2946, 51.6963], [73.5318, 51.5014], [56.0252, 71.7366], [41.5493, 92.3655], [70.7299, 92.2041]])
SIDE, FLOOR, OVERLAP = 640, 0.5, 0.4


def session(name: str) -> onnxruntime.InferenceSession:
    return onnxruntime.InferenceSession(str(MODELS / name), providers=["CPUExecutionProvider"])


def iou(a: np.ndarray, b: np.ndarray) -> float:
    w = max(0.0, min(a[2], b[2]) - max(a[0], b[0]))
    h = max(0.0, min(a[3], b[3]) - max(a[1], b[1]))
    union = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - w * h
    return w * h / union if union > 0 else 0.0


def detect(rgb: np.ndarray) -> tuple[np.ndarray, np.ndarray, float]:
    """The best face: box (x0, y0, x1, y1) and 5 points in the photo's pixels, and its score."""
    canvas = np.zeros((SIDE, SIDE, 3), np.uint8)
    canvas[: rgb.shape[0], : rgb.shape[1]] = rgb
    blob = ((canvas.astype(np.float32) - 127.5) / 128.0).transpose(2, 0, 1)[None]
    det = session("det_500m.onnx")
    out = det.run(None, {det.get_inputs()[0].name: blob})
    found = []
    for i, stride in enumerate((8, 16, 32)):
        cells = SIDE // stride
        for a, score in enumerate(out[i][:, 0]):
            if score < FLOOR:
                continue
            cell = a // 2
            cx, cy = (cell % cells) * stride, (cell // cells) * stride
            d = out[i + 3][a] * stride
            k = out[i + 6][a].reshape(5, 2) * stride + [cx, cy]
            found.append((np.array([cx - d[0], cy - d[1], cx + d[2], cy + d[3]]), k, float(score)))
    found.sort(key=lambda f: -f[2])
    kept = []
    for f in found:
        if all(iou(k[0], f[0]) < OVERLAP for k in kept):
            kept.append(f)
    return kept[0]


def similarity(src: np.ndarray, dst: np.ndarray) -> np.ndarray:
    """Least-squares similarity taking src onto dst, no reflection, as a 2x3 matrix."""
    s, d = src - src.mean(0), dst - dst.mean(0)
    c = (d[:, 0] + 1j * d[:, 1]) @ np.conj(s[:, 0] + 1j * s[:, 1]) / (np.abs(s[:, 0] + 1j * s[:, 1]) ** 2).sum()
    a, b = c.real, c.imag
    t = dst.mean(0) - np.array([[a, -b], [b, a]]) @ src.mean(0)
    return np.array([[a, -b, t[0]], [b, a, t[1]]])


def main() -> None:
    image = ROOT / ".cache/ml/data" / (sys.argv[1] if len(sys.argv) > 1 else "lfw/lfw/Colin_Powell/Colin_Powell_0001.jpg")
    rgb = cv2.cvtColor(cv2.imread(str(image)), cv2.COLOR_BGR2RGB)
    box, points, score = detect(rgb)
    chip = cv2.warpAffine(rgb, similarity(points, ARCFACE), (112, 112), flags=cv2.INTER_LINEAR, borderValue=0)
    rec = session("w600k_mbf.onnx")
    vec = rec.run(None, {rec.get_inputs()[0].name: ((chip.astype(np.float32) - 127.5) / 127.5).transpose(2, 0, 1)[None]})[0][0]
    vec = vec / np.linalg.norm(vec)
    OUT.mkdir(parents=True, exist_ok=True)
    shutil.copy(image, OUT / "face.jpg")
    h, w = rgb.shape[:2]
    golden = {"width": w, "height": h, "box": box.tolist(), "points": points.tolist(), "score": score, "vector": vec.tolist()}
    (OUT / "golden.json").write_text(json.dumps(golden))
    print(f"{image.name}: face {np.round(box, 1).tolist()}, score {score:.3f}")
    serial = os.environ.get("ANDROID_SERIAL", "emulator-5554")
    for path in (OUT / "face.jpg", OUT / "golden.json", MODELS / "det_500m.onnx", MODELS / "w600k_mbf.onnx"):
        subprocess.run(["adb", "-s", serial, "push", str(path), f"/data/local/tmp/lightview-ml/{path.name}"], check=True, capture_output=True)
    print(f"pushed to {serial}:/data/local/tmp/lightview-ml/")


if __name__ == "__main__":
    main()
