# SPDX-License-Identifier: GPL-3.0-or-later
"""Runs every .onnx model under a folder on fixed inputs, or compares two such runs; see parity.sh.

  parity.py run <model dir> <out.npz> [file…]  with the onnxruntime this Python imports; the files
                                               named also run with XNNPACK, if it has it
  parity.py compare <full.npz> <reduced.npz>   fails unless the reduced build matches
"""

import sys
from pathlib import Path

import numpy as np
import onnxruntime as ort

# The app's sessions: every optimisation, on the CPU, and with XNNPACK for the models it accelerates.
CPU = ["CPUExecutionProvider"]
XNNPACK = ["XnnpackExecutionProvider", "CPUExecutionProvider"]

TYPES = {"tensor(float)": np.float32, "tensor(int64)": np.int64, "tensor(float16)": np.float16}


def inputs(session, rng):
    feed = {}
    for i in session.get_inputs():
        # Dynamic dimensions (a batch of faces) take 2, so batching is covered.
        shape = [d if isinstance(d, int) else 2 for d in i.shape]
        if i.type == "tensor(int64)":
            feed[i.name] = rng.integers(0, 1000, size=shape, dtype=np.int64)
        else:
            feed[i.name] = rng.uniform(-1, 1, size=shape).astype(TYPES[i.type])
    return feed


def run(models, out, *accelerated):
    results = {}
    for model in sorted(Path(models).rglob("*.onnx")):
        for providers in [CPU, XNNPACK] if model.name in accelerated else [CPU]:
            if providers[0] not in ort.get_available_providers():
                continue
            options = ort.SessionOptions()
            options.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
            options.log_severity_level = 3
            session = ort.InferenceSession(str(model), options, providers=providers)
            rng = np.random.default_rng(7)
            for name, value in zip(
                [o.name for o in session.get_outputs()], session.run(None, inputs(session, rng)), strict=True
            ):
                results[f"{model.name}|{providers[0]}|{name}"] = value
            print(f"{model.name} on {providers[0]}: {len(session.get_outputs())} outputs")
    np.savez(out, **results)


def compare(full, reduced):
    """The reduced build on the CPU must give the full build's outputs; with XNNPACK, close to them."""
    full, reduced = np.load(full), np.load(reduced)
    failed = 0
    for key in sorted(k for k in full.files if k.split("|")[1] == "CPUExecutionProvider"):
        model, _, output = key.split("|")
        expected = full[key].astype(np.float64)
        scale = max(1.0, float(np.max(np.abs(expected))))
        for provider, tolerance in [("CPUExecutionProvider", 1e-6), ("XnnpackExecutionProvider", 1e-3)]:
            name = f"{model}|{provider}|{output}"
            if name not in reduced.files:
                failed += provider == "CPUExecutionProvider"
                continue
            found = reduced[name].astype(np.float64)
            diff = float(np.max(np.abs(found - expected))) if found.shape == expected.shape else float("inf")
            ok = diff <= tolerance * scale
            failed += not ok
            print(f"{model} {output} on {provider}: {'ok' if ok else 'DIFFERENT'}, largest difference {diff:.3g}")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    {"run": run, "compare": compare}[sys.argv[1]](*sys.argv[2:])
