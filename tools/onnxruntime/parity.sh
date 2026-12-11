#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Checks on this machine that ONNX Runtime with only operators.config's kernels opens every model
# in the catalog and gives the outputs Microsoft's full build gives: the same reduced build as
# build.sh's, for the host as a Python wheel, against the onnxruntime wheel from PyPI.
#
#   tools/onnxruntime/parity.sh <model dir> [work dir]
#
# The model dir holds the catalog's .onnx files as the app downloads them (any layout). Needs what
# build.sh needs except the Android SDK, and Python 3.12 for the PyPI wheels.
set -euo pipefail

ORT_VERSION=1.31.1

root="$(cd "$(dirname "$0")/../.." && pwd)"
models="$(cd "${1:?model dir}" && pwd)"
work="$(mkdir -p "${2:-$root/.cache/onnxruntime}" && cd "${2:-$root/.cache/onnxruntime}" && pwd)"
src="$work/src"
build="$work/host"
python="${PYTHON:-python3.12}"

[[ -d $src/.git ]] || { echo "Run tools/onnxruntime/build.sh first: it fetches the source" >&2; exit 1; }

for venv in full reduced; do
  if [[ ! -x $work/parity-$venv/bin/python ]]; then
    "$python" -m venv "$work/parity-$venv"
    "$work/parity-$venv/bin/pip" install --quiet numpy==2.5.4 flatbuffers==25.12.19 \
      packaging==26.3 setuptools==84.2.1 wheel==0.48.0
  fi
done
[[ -n $(ls "$work/parity-full/lib/"*/site-packages/onnxruntime 2>/dev/null) ]] ||
  "$work/parity-full/bin/pip" install --quiet "onnxruntime==$ORT_VERSION"

# Built every time, like build.sh's, so the wheel has the current operators.config's kernels. With
# the config unchanged it takes under a minute.
(cd "$src" && nice -n 10 "$work/parity-reduced/bin/python" tools/ci_build/build.py \
  --build_dir "$build" --config Release --update --build \
  --cmake_generator Ninja --parallel "${JOBS:-4}" --skip_tests --targets onnxruntime_pybind11_state \
  --build_wheel --use_xnnpack \
  --include_ops_by_config "$root/tools/onnxruntime/operators.config" --disable_ml_ops --no_telemetry)
"$work/parity-reduced/bin/pip" install --quiet --force-reinstall --no-deps "$build"/Release/dist/onnxruntime-*.whl

out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
"$work/parity-full/bin/python" -I "$root/tools/onnxruntime/parity.py" run "$models" "$out/full.npz"
# The catalog's models with Accelerator.Xnnpack.
"$work/parity-reduced/bin/python" -I "$root/tools/onnxruntime/parity.py" run "$models" "$out/reduced.npz" w600k_r50.onnx
"$work/parity-full/bin/python" -I "$root/tools/onnxruntime/parity.py" compare "$out/full.npz" "$out/reduced.npz"
