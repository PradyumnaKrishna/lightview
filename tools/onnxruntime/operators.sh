#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Writes operators.config: the operators of every ONNX model under a folder, as published and as
# ONNX Runtime optimises it when a session opens (fused operators such as FusedConv), with the
# instrumented tests' model. Run it when the model catalog gets an ONNX model, then build.sh.
#
#   tools/onnxruntime/operators.sh <model dir> [work dir]
#
# The model dir holds the catalog's .onnx files as the app downloads them, and nothing else.
# Needs Python 3.12 for PyPI's onnxruntime, and the source build.sh fetches.
set -euo pipefail

ORT_VERSION=1.31.1

root="$(cd "$(dirname "$0")/../.." && pwd)"
models="$(cd "${1:?model dir}" && pwd)"
work="$(mkdir -p "${2:-$root/.cache/onnxruntime}" && cd "${2:-$root/.cache/onnxruntime}" && pwd)"
venv="$work/operators-venv"
config="$root/tools/onnxruntime/operators.config"

[[ -d $work/src/.git ]] || { echo "Run tools/onnxruntime/build.sh first: it fetches the source" >&2; exit 1; }
if [[ ! -x $venv/bin/python ]]; then
  "${PYTHON:-python3.12}" -m venv "$venv"
  "$venv/bin/pip" install --quiet "onnxruntime==$ORT_VERSION" onnx==1.23.2 flatbuffers==25.12.19
fi

tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
cp "$root/engine/ml/src/androidTest/assets/double.onnx" "$tmp/"
find "$models" -name '*.onnx' | while read -r model; do
  cp "$model" "$tmp/published-$(basename "$model")"
  "$venv/bin/python" -I -c '
import sys, onnxruntime as ort
options = ort.SessionOptions()
options.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
options.optimized_model_filepath = sys.argv[2]
ort.InferenceSession(sys.argv[1], options, providers=["CPUExecutionProvider"])
' "$model" "$tmp/optimised-$(basename "$model")"
done
"$venv/bin/python" "$work/src/tools/python/create_reduced_build_config.py" "$tmp" "$tmp/operators.config"

{
  cat <<'EOF'
# SPDX-License-Identifier: GPL-3.0-or-later
# The operators ONNX Runtime keeps CPU kernels for in Light View's build, from tools/onnxruntime/operators.sh:
# every ONNX model in the model catalog, as published and as ONNX Runtime optimises it, and the
# instrumented tests' double.onnx. Other kernels are left out of libonnxruntime.so, so a model
# needing one fails to open (Inferred.ModelBroken).
#
# NhwcFusedConv is added too: on Arm CPUs with SME, ONNX Runtime rewrites Conv to it when its
# kernel is present, which a Mac can't show.
EOF
  grep -v '^#' "$tmp/operators.config"
  echo 'com.microsoft;1;NhwcFusedConv'
} >"$config"
cat "$config"
