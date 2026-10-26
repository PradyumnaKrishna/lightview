#!/usr/bin/env bash
# Mock "Drive + rclone crypt" for development without Google access.
#
# A local folder holds real rclone-crypt ciphertext (standing in for Drive).
# `serve` exposes that ciphertext read-only over WebDAV on 127.0.0.1, which the
# Android emulator reaches as 10.0.2.2. RSAF (or the app's embedded rclone) on
# the emulator layers a crypt remote over it and decrypts on the device, exactly
# as it will with Drive.
#
# Usage: tools/mockcloud/mockcloud.sh <command>
#   init              create mock credentials and rclone configs (idempotent)
#   load              encrypt the fixtures into the mock cloud under Photos/
#   serve [BWLIMIT]   serve ciphertext read-only, e.g. `serve 2M` for 2 MiB/s
#   check             list and range-read through WebDAV + crypt from the host
#
# Files (git-ignored), under .cache/mockcloud/:
#   encrypted/            ciphertext, the "Drive" contents
#   rclone.conf           Mac-side remotes
#   rsaf-emulator.conf    import into RSAF on the emulator (WebDAV at 10.0.2.2)
#   rsaf-device.conf      import into RSAF on a real device (WebDAV at 127.0.0.1,
#                         forwarded with `adb reverse tcp:8099 tcp:8099`)
#
# Credentials are random, mock-only, and never leave .cache/.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
STATE="$ROOT/.cache/mockcloud"
ENC="$STATE/encrypted"
CONF="$STATE/rclone.conf"
EMU_CONF="$STATE/rsaf-emulator.conf"
DEVICE_CONF="$STATE/rsaf-device.conf"
FIXTURES="$ROOT/.cache/fixtures"
PORT="${MOCKCLOUD_PORT:-8099}"
DAV_USER="lightview"
# Match the most common crypt setup; override to mirror a different library.
FILENAME_ENCRYPTION="${MOCKCLOUD_FILENAME_ENCRYPTION:-standard}"
DIRECTORY_NAME_ENCRYPTION="${MOCKCLOUD_DIRECTORY_NAME_ENCRYPTION:-true}"

rc() { rclone --config "$CONF" "$@"; }
secret() { sed -n "s/^$1 = //p" "$STATE/secrets"; }

cmd_init() {
  command -v rclone >/dev/null || { echo "missing tool: rclone" >&2; exit 1; }
  mkdir -p "$ENC"
  if [[ ! -f "$STATE/secrets" ]]; then
    umask 077
    {
      echo "crypt_password = $(rclone obscure "$(openssl rand -hex 24)")"
      echo "crypt_salt = $(rclone obscure "$(openssl rand -hex 24)")"
      echo "dav_password = $(openssl rand -hex 16)"
    } > "$STATE/secrets"
  fi

  local crypt_opts
  crypt_opts="password = $(secret crypt_password)
password2 = $(secret crypt_salt)
filename_encryption = $FILENAME_ENCRYPTION
directory_name_encryption = $DIRECTORY_NAME_ENCRYPTION"
  local dav_pass; dav_pass="$(rclone obscure "$(secret dav_password)")"

  umask 077
  cat > "$CONF" <<EOF
# Writes ciphertext straight into the mock cloud folder (used by "load").
[mock-writer]
type = crypt
remote = $ENC
$crypt_opts

# What a client sees: WebDAV ciphertext, decrypted by crypt.
[mockdav]
type = webdav
url = http://127.0.0.1:$PORT
vendor = other
user = $DAV_USER
pass = $dav_pass

[gcrypt]
type = crypt
remote = mockdav:
$crypt_opts
EOF

  cat > "$EMU_CONF" <<EOF
[mockdav]
type = webdav
url = http://10.0.2.2:$PORT
vendor = other
user = $DAV_USER
pass = $dav_pass

[gcrypt]
type = crypt
remote = mockdav:
$crypt_opts
EOF
  sed "s#url = http://10.0.2.2:#url = http://127.0.0.1:#" "$EMU_CONF" > "$DEVICE_CONF"
  echo "configs: $CONF, $EMU_CONF, $DEVICE_CONF"
}

cmd_load() {
  [[ -f "$CONF" ]] || cmd_init
  [[ -d "$FIXTURES/public" ]] || { echo "run tools/fixtures/build.sh first" >&2; exit 1; }
  # copy, not sync: deleting mock-cloud files is done deliberately by scenario tests.
  rc copy "$FIXTURES/public" mock-writer:Photos/public
  rc copy "$FIXTURES/generated" mock-writer:Photos/generated
  echo "mock cloud: $(rc size mock-writer:Photos | tr '\n' ' ')"
}

cmd_serve() {
  [[ -f "$CONF" ]] || cmd_init
  local limit=()
  [[ -n "${1:-}" ]] && limit=(--bwlimit "$1")
  # Bound to loopback: the emulator's 10.0.2.2 maps to the host's 127.0.0.1, so
  # nothing is exposed to the network. --read-only refuses every write method.
  # serve's VFS caches listings for 5 minutes by default, which would hide the
  # edits scenario tests make to the mock cloud; real Drive has no such cache.
  exec rclone serve webdav "$ENC" --addr "127.0.0.1:$PORT" --read-only --dir-cache-time 1s \
    --user "$DAV_USER" --pass "$(secret dav_password)" "${limit[@]}"
}

cmd_check() {
  echo "ciphertext names (first 3):"
  # "|| true": head closing the pipe early is not a failure.
  rc lsf -R --files-only "$ENC" | head -3 || true
  echo "decrypted through WebDAV + crypt (first 3):"
  rc lsf -R --files-only gcrypt:Photos | head -3 || true
  local file="Photos/generated/2025/trip/PXL_20250815_021500000.MP.jpg"
  echo "range read of $file (bytes 0-3, then last 8):"
  rc cat --offset 0 --count 4 "gcrypt:$file" | xxd | head -1
  rc cat --tail 8 "gcrypt:$file" | xxd | head -1
}

case "${1:-}" in
  init) cmd_init ;;
  load) cmd_load ;;
  serve) shift; cmd_serve "$@" ;;
  check) cmd_check ;;
  *) sed -n '2,24p' "$0"; exit 1 ;;
esac
