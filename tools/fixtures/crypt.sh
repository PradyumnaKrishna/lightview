#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Encrypts known files with real rclone crypt, in each name mode, for the engine's crypt
# tests (engine/core/src/test/resources/crypt). Each case holds rclone.conf (the crypt
# section, passwords obscured as rclone stores them), the encrypted tree under cipher/,
# and manifest.tsv: plain path, size, SHA-256. Rerunning gives new nonces, same plaintext.
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
out="$root/engine/core/src/test/resources/crypt"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

# Deterministic plaintext of $2 bytes at $1.
plain() { mkdir -p "$(dirname "$1")"; python3 -c "import sys; n=int(sys.argv[1]); sys.stdout.buffer.write(bytes((i*131+7)%251 for i in range(n)))" "$2" > "$1"; }

# case name, filename_encryption, directory_name_encryption, filename_encoding, password2, sizes...
make_case() {
  local name=$1 names=$2 dirs=$3 encoding=$4 salt=$5; shift 5
  local src="$work/$name/plain" conf="$work/$name/rclone.conf"
  plain "$src/empty.bin" 0
  plain "$src/Ünïcode 写真.jpg" 100
  plain "$src/2024/Goa trip/IMG 0001.jpg" 100
  plain "$src/$(printf 'long-%.0s' {1..24})name.jpg" 100
  for size in "$@"; do plain "$src/sizes/$size.bin" "$size"; done
  {
    echo "[$name]"
    echo "type = crypt"
    echo "remote = $work/$name/cipher"
    echo "filename_encryption = $names"
    echo "directory_name_encryption = $dirs"
    echo "filename_encoding = $encoding"
    echo "password = $(rclone obscure "light view $name")"
    [[ -n "$salt" ]] && echo "password2 = $(rclone obscure "$salt")"
  } > "$conf"
  rclone --config "$conf" copy "$src" "$name:"
  rm -rf "${out:?}/$name"; mkdir -p "$out/$name"
  cp -R "$work/$name/cipher" "$out/$name/cipher"
  grep -v '^remote = ' "$conf" > "$out/$name/rclone.conf"
  (cd "$src" && find . -type f | sed 's|^\./||' | sort | while read -r f; do
    printf '%s\t%s\t%s\n' "$f" "$(wc -c < "$f" | tr -d ' ')" "$(shasum -a 256 "$f" | cut -d' ' -f1)"
  done) > "$out/$name/manifest.tsv"
}

make_case standard standard true base32 "a salt of our own" 1 65535 65536 65537 140000
make_case base64 standard true base64 ""
make_case obfuscate obfuscate true base32 ""
make_case off off true base32 ""
du -sh "$out"
