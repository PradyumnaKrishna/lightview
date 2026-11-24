#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Runs a command in the pinned environment (.cache/ml/venv), creating it from
# uv.lock first if needed. Example: tools/ml/env.sh python -I script.py
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
export UV_PROJECT_ENVIRONMENT="$here/../../.cache/ml/venv"
exec uv run --project "$here" --frozen "$@"
