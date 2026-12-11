#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Exports the website's icons and the store and consent-screen logos from the brand icon.
# Needs rsvg-convert and ImageMagick (`brew install librsvg imagemagick`).
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
src="$root/app/assets/brand/light_view_icon.svg"
site="$root/site"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

# Google's consent screen and Play mask the logo themselves, so theirs fill the square
# instead of carrying the app's own rounded shape with transparent corners.
sed 's|<g clip-path="url(#m)">|<g>|' "$src" > "$tmp/square.svg"

mkdir -p "$site/brand"
cp "$src" "$site/icon.svg"
rsvg-convert -w 512 -h 512 "$tmp/square.svg" | magick - -background white -flatten -strip "$site/brand/play-icon-512.png"
magick "$site/brand/play-icon-512.png" -filter Lanczos -resize 120x120 -strip "$site/brand/consent-logo-120.png"
rsvg-convert -w 180 -h 180 "$tmp/square.svg" | magick - -background white -flatten -strip "$site/apple-touch-icon.png"
for s in 16 32 48; do rsvg-convert -w $s -h $s "$src" -o "$tmp/$s.png"; done
magick "$tmp/16.png" "$tmp/32.png" "$tmp/48.png" "$site/favicon.ico"
