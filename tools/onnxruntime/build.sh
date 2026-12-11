#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Builds the ONNX Runtime AAR the engine uses, from source, for Android arm64 only: the CPU and
# XNNPACK providers, CPU kernels for operators.config's operators only, no traditional ML operators
# and no telemetry. Microsoft's published AAR carries every operator, NNAPI, WebGPU and four ABIs.
#
#   tools/onnxruntime/build.sh [work dir]    writes engine/ml/libs/onnxruntime-android.aar
#
# Beside it, the .sha256 file holds its sum and operators.config's; tools/check.sh verifies both,
# so the operator list can't change without a rebuilt AAR.
#
# Needs git, CMake 3.28 or later, Ninja, Python 3, a JDK 17, the Android SDK (ANDROID_HOME, or
# sdk.dir in local.properties) with NDK $NDK_VERSION. The work dir (default .cache/onnxruntime)
# holds the source and the build, about 2 GB; a rebuild reuses them. Takes about an hour.
set -euo pipefail

ORT_COMMIT=6af1a932e2286d5c58166085d24c68783033edee  # v1.31.1
NDK_VERSION=${NDK_VERSION:-28.2.13676358}
JOBS=${JOBS:-4}

root="$(cd "$(dirname "$0")/../.." && pwd)"
work="$(mkdir -p "${1:-$root/.cache/onnxruntime}" && cd "${1:-$root/.cache/onnxruntime}" && pwd)"
src="$work/src"
build="$work/android-arm64"
out="$root/engine/ml/libs/onnxruntime-android.aar"

sdk="${ANDROID_HOME:-$(sed -n 's/^sdk\.dir=//p' "$root/local.properties" 2>/dev/null || true)}"
[[ -d $sdk ]] || { echo "No Android SDK: set ANDROID_HOME or sdk.dir in local.properties" >&2; exit 1; }
ndk="$sdk/ndk/$NDK_VERSION"
[[ -d $ndk ]] || { echo "No NDK $NDK_VERSION in $sdk/ndk (sdkmanager --install 'ndk;$NDK_VERSION')" >&2; exit 1; }

# Fetched by commit, not by tag: a tag can be moved.
if [[ $(git -C "$src" rev-parse -q --verify HEAD 2>/dev/null) != "$ORT_COMMIT" ]]; then
  if [[ ! -d $src/.git ]]; then
    git init -q "$src"
    git -C "$src" remote add origin https://github.com/microsoft/onnxruntime.git
  fi
  git -C "$src" fetch -q --depth 1 origin "$ORT_COMMIT"
  git -C "$src" checkout -q --detach "$ORT_COMMIT"
fi

# The operator reduction reads the config with flatbuffers' Python package.
if [[ ! -x $work/venv/bin/python ]]; then
  python3 -m venv "$work/venv"
  "$work/venv/bin/pip" install --quiet flatbuffers==25.12.19
fi

# Ninja takes its job count from --parallel; nice keeps a shared machine usable. Only the AAR's
# targets: ONNX Runtime's own tests fail to compile (-Werror) when kernels are left out.
(cd "$src" && ANDROID_HOME="$sdk" ANDROID_NDK_HOME="$ndk" nice -n 10 "$work/venv/bin/python" tools/ci_build/build.py \
  --build_dir "$build" --config Release --update --build \
  --android --android_abi arm64-v8a --android_api 31 --android_sdk_path "$sdk" --android_ndk_path "$ndk" \
  --cmake_generator Ninja --parallel "$JOBS" --skip_tests --targets onnxruntime4j_jni \
  --build_shared_lib --build_java --use_xnnpack --enable_lto \
  --include_ops_by_config "$root/tools/onnxruntime/operators.config" --disable_ml_ops --no_telemetry)

aar="$(find "$build/Release/java" -name 'onnxruntime-release.aar' -path '*outputs/aar*' | head -1)"
[[ -f $aar ]] || { echo "No AAR under $build/Release/java" >&2; exit 1; }
mkdir -p "$(dirname "$out")"
cp "$aar" "$out"
(cd "$root" && {
  echo "# ONNX Runtime $ORT_COMMIT, NDK $NDK_VERSION, from tools/onnxruntime/build.sh"
  shasum -a 256 "${out#"$root"/}" tools/onnxruntime/operators.config
} >"$out.sha256")
unzip -l "$out" | grep '\.so$'
