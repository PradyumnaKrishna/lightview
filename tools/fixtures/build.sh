#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
# Builds the local test-media fixtures the tests use. Nothing personal is
# involved: public camera samples are downloaded, edge cases are generated with
# ffmpeg and ExifTool, and ExifTool's reading of every file is recorded as
# ground truth (ExifTool is the extractor Immich's server uses).
#
# Usage: tools/fixtures/build.sh [--large]
#   --large  also generate a ~1.2 GB video for seek and download-budget tests
#
# Output (git-ignored):
#   .cache/fixtures/public/       pinned public samples
#   .cache/fixtures/generated/    generated edge cases
#   .cache/fixtures/ground-truth.json
#   .cache/fixtures/models/       SigLIP 2's tokenizer, pinned (Apache 2.0)
#
# Requires: git, jq, ffmpeg, exiftool, cwebp (Homebrew: webp), curl, shasum.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
OUT="$ROOT/.cache/fixtures"
PUB="$OUT/public"
GEN="$OUT/generated"
LARGE=false
[[ "${1:-}" == "--large" ]] && LARGE=true

for tool in git jq ffmpeg exiftool cwebp curl shasum; do
  command -v "$tool" >/dev/null || { echo "missing tool: $tool" >&2; exit 1; }
done
mkdir -p "$PUB" "$GEN"

# Sparse git checkout of only the listed files at the pinned commit. Git transfers
# these far faster than per-file raw downloads, which GitHub throttles heavily.
fetch_public() {
  local list="$ROOT/tools/fixtures/public-samples.txt" repo="$OUT/.public-repo" commit files
  commit="$(sed -n 's/^@commit //p' "$list")"
  files="$(grep -vE '^(#|@|$)' "$list")"

  if [[ ! -d "$repo/.git" ]]; then
    git init -q "$repo"
    git -C "$repo" remote add origin https://github.com/drewnoakes/metadata-extractor-images.git
  fi
  # Leading "/" anchors each pattern; listed names contain no glob characters.
  # shellcheck disable=SC2001  # prefixes every line, which ${var//} cannot do
  sed 's|^|/|' <<< "$files" | git -C "$repo" sparse-checkout set --no-cone --stdin
  if [[ "$(git -C "$repo" rev-parse -q --verify HEAD 2>/dev/null)" != "$commit" ]]; then
    git -C "$repo" fetch -q --depth 1 --filter=blob:none origin "$commit"
    git -C "$repo" checkout -q --detach "$commit"
  fi

  while IFS= read -r file; do
    [[ -f "$repo/$file" ]] || { echo "missing sample: $file" >&2; exit 1; }
    mkdir -p "$PUB/$(dirname "$file")"
    cp -p "$repo/$file" "$PUB/$file"
  done <<< "$files"
}

tag() { exiftool -q -q -overwrite_original "$@"; }

# A synthetic 12 MP photo; testsrc2 gives each fixture recognisable pixels.
photo() { ffmpeg -loglevel error -y -f lavfi -i "testsrc2=size=${2:-4032x3024}" -frames:v 1 -q:v 3 "$1"; }

# A short H.264 clip. ffmpeg leaves the moov box at the end unless faststart is
# requested, which is the case that forces tail reads through crypt.
video() {
  local out="$1" seconds="$2"; shift 2
  ffmpeg -loglevel error -y -f lavfi -i "testsrc2=size=1920x1080:rate=30" \
    -f lavfi -i "sine=frequency=440:sample_rate=48000" -t "$seconds" \
    -c:v libx264 -preset ultrafast -pix_fmt yuv420p -c:a aac "$@" "$out"
}

# Pixel-style motion photo: JPEG, MP4 appended, XMP Container directory giving the
# MP4 length so readers can locate it from the end of the file.
motion_photo() {
  local out="$1" tmp; tmp="$(mktemp -d)"
  photo "$tmp/still.jpg"
  video "$tmp/clip.mp4" 2 -movflags +faststart
  local len; len=$(wc -c < "$tmp/clip.mp4" | tr -d " ")
  cat > "$tmp/motion.xmp" <<EOF
<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
<rdf:Description rdf:about="" xmlns:GCamera="http://ns.google.com/photos/1.0/camera/" xmlns:Container="http://ns.google.com/photos/1.0/container/" xmlns:Item="http://ns.google.com/photos/1.0/container/item/" GCamera:MotionPhoto="1" GCamera:MotionPhotoVersion="1" GCamera:MotionPhotoPresentationTimestampUs="1000000">
<Container:Directory><rdf:Seq>
<rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0" Item:Padding="0"/></rdf:li>
<rdf:li rdf:parseType="Resource"><Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$len" Item:Padding="0"/></rdf:li>
</rdf:Seq></Container:Directory></rdf:Description></rdf:RDF></x:xmpmeta>
EOF
  tag "-xmp<=$tmp/motion.xmp" -Make=Google "-Model=Pixel 9a" \
    "-DateTimeOriginal=2025:08:15 07:45:00" -OffsetTimeOriginal=+05:30 "$tmp/still.jpg"
  cat "$tmp/still.jpg" "$tmp/clip.mp4" > "$out"
  rm -rf "$tmp"
}

generate() {
  local g="$GEN"
  rm -rf "$g"; mkdir -p "$g/2025/trip" "$g/2024" "$g/misc" "$g/videos"

  photo "$g/2025/trip/PXL_20250714_130210123.jpg"
  tag -Make=Google "-Model=Pixel 9a" "-DateTimeOriginal=2025:07:14 18:32:10" -SubSecTimeOriginal=123 \
    -OffsetTimeOriginal=+05:30 -GPSLatitude=19.0760 -GPSLatitudeRef=N -GPSLongitude=72.8777 -GPSLongitudeRef=E \
    "$g/2025/trip/PXL_20250714_130210123.jpg"

  photo "$g/2024/no-offset-with-gps.jpg"     # timezone must be inferred from GPS (Paris)
  tag "-DateTimeOriginal=2024:12:31 23:59:59" -GPSLatitude=48.8566 -GPSLatitudeRef=N \
    -GPSLongitude=2.3522 -GPSLongitudeRef=E "$g/2024/no-offset-with-gps.jpg"

  photo "$g/2024/no-offset-no-gps.jpg"       # wall clock only, timezone unknown
  tag "-DateTimeOriginal=2024:06:01 12:00:00" "$g/2024/no-offset-no-gps.jpg"

  photo "$g/2024/xmp-utc.jpg"                # explicit UTC in XMP, no EXIF date
  tag -EXIF:all= "-XMP-exif:DateTimeOriginal=2023:03:01 10:00:00Z" "$g/2024/xmp-utc.jpg"

  photo "$g/2024/createdate-only.jpg"
  tag -EXIF:all= "-CreateDate=2022:02:02 08:00:00" "$g/2024/createdate-only.jpg"

  photo "$g/2024/gps-datetime-only.jpg"
  tag -EXIF:all= -GPSDateStamp=2021:05:05 -GPSTimeStamp=14:30:00 "$g/2024/gps-datetime-only.jpg"

  photo "$g/misc/no-date.jpg"                # falls back to file modification time
  tag -all= "$g/misc/no-date.jpg"
  touch -t 201905051200 "$g/misc/no-date.jpg"

  # Orientation: stored landscape, displayed according to the tag
  for o in 3 6 8; do
    photo "$g/2024/orientation-$o.jpg"
    tag -n -Orientation=$o "-DateTimeOriginal=2024:03:0$o 09:00:00" "$g/2024/orientation-$o.jpg"
  done

  photo "$g/2024/rated-described.jpg"
  tag -Rating=5 "-ImageDescription=Sunset over the bay" -Keywords=beach -Keywords=sunset \
    "-DateTimeOriginal=2024:09:09 19:10:00" "$g/2024/rated-described.jpg"

  # Burst: three frames sharing one burst ID
  for i in 1 2 3; do
    photo "$g/2025/trip/burst_0$i.jpg"
    tag -XMP-GCamera:BurstID=burst-0001 "-DateTimeOriginal=2025:07:15 10:00:0$i" "$g/2025/trip/burst_0$i.jpg"
  done

  motion_photo "$g/2025/trip/PXL_20250815_021500000.MP.jpg"

  # EXIF thumbnails, as most cameras write them (stored unrotated, like the image):
  # instant grid previews from header bytes alone.
  ffmpeg -loglevel error -y -f lavfi -i testsrc2=size=160x120 -frames:v 1 -q:v 5 "$g/thumb.tmp.jpg"
  for f in 2025/trip/PXL_20250714_130210123.jpg 2024/orientation-6.jpg 2025/trip/burst_01.jpg; do
    tag "-ThumbnailImage<=$g/thumb.tmp.jpg" "$g/$f"
  done
  rm "$g/thumb.tmp.jpg"

  # XMP sidecar whose date must win over the file's own date
  photo "$g/2024/with-sidecar.jpg"
  tag "-DateTimeOriginal=2000:01:01 00:00:00" "$g/2024/with-sidecar.jpg"
  cat > "$g/2024/with-sidecar.jpg.xmp" <<'XMP'
<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
<rdf:Description rdf:about="" xmlns:exif="http://ns.adobe.com/exif/1.0/" exif:DateTimeOriginal="2024-04-04T16:00:00"/>
</rdf:RDF></x:xmpmeta>
XMP

  ffmpeg -loglevel error -y -f lavfi -i testsrc2=size=1080x2400 -frames:v 1 "$g/misc/Screenshot_20240707-101010.png"
  # Homebrew's ffmpeg has no WebP encoder, so encode a PNG frame with cwebp.
  ffmpeg -loglevel error -y -f lavfi -i testsrc2=size=1080x1080 -frames:v 1 "$g/misc/webp-source.png"
  cwebp -quiet "$g/misc/webp-source.png" -o "$g/misc/image.webp" && rm "$g/misc/webp-source.png"
  ffmpeg -loglevel error -y -f lavfi -i testsrc2=size=320x240:rate=10 -t 2 "$g/misc/animated.gif"

  photo "$g/misc/Café 東京 🎉 (1).jpg" 1600x1200
  photo "$g/misc/$(printf 'very-long-name-%.0s' {1..8})end.jpg" 1600x1200

  # A TIFF, for the route TIFF-family files take: its tags must match ExifTool's.
  ffmpeg -loglevel error -y -f lavfi -i testsrc2=size=1600x1200 -frames:v 1 "$g/misc/scan.tif"
  tag "-DateTimeOriginal=2024:03:03 15:30:00" -Make=Scanner "$g/misc/scan.tif"

  # Image data in pieces smaller than a crypt block, which a walk through them would read whole:
  # megabytes of extended XMP (as depth and panorama cameras write), PNG chunks and GIF frames.
  photo "$g/misc/depth-map.jpg" 1600x1200
  photo "$g/misc/depth-source.tmp.jpg" 4032x3024
  tag "-DateTimeOriginal=2024:05:05 10:00:00" -XMP-GDepth:Mime=image/jpeg \
    "-XMP-GDepth:DepthImage<=$g/misc/depth-source.tmp.jpg" -XMP-GImage:ImageMimeType=image/jpeg \
    "-XMP-GImage:ImageData<=$g/misc/depth-source.tmp.jpg" "$g/misc/depth-map.jpg"
  rm "$g/misc/depth-source.tmp.jpg"
  ffmpeg -loglevel error -y -f lavfi -i "nullsrc=size=1024x1024,geq=lum=random(1)*255:cb=128:cr=128" \
    -frames:v 1 -pix_fmt gray "$g/misc/noise.png"
  ffmpeg -loglevel error -y -f lavfi -i testsrc2=size=320x240:rate=10 -t 15 "$g/misc/long-animation.gif"

  # Unreadable: a truncated JPEG
  photo "$g/misc/truncated.jpg"
  head -c 20000 "$g/misc/truncated.jpg" > "$g/misc/truncated.tmp" && mv "$g/misc/truncated.tmp" "$g/misc/truncated.jpg"

  # Not media: must be ignored by the scanner
  echo "notes" > "$g/misc/notes.txt"
  echo '{"photoTakenTime":{"timestamp":"1600000000"}}' > "$g/misc/no-date.jpg.json"

  video "$g/videos/moov-at-end.mp4" 10 -metadata creation_time=2025-01-20T08:30:00Z
  video "$g/videos/faststart.mp4" 10 -movflags +faststart -metadata creation_time=2025-01-21T08:30:00Z
  # Portrait phone video: landscape frames plus a 90° track rotation, as phones record it.
  video "$g/videos/portrait-rotated.mp4" 5 -metadata creation_time=2025-01-22T08:30:00Z
  tag -Rotation=90 "$g/videos/portrait-rotated.mp4"
  video "$g/videos/with-location.mp4" 5 -metadata creation_time=2025-01-23T08:30:00Z \
    -metadata "location=+19.0760+072.8777/"
  video "$g/videos/IMG_0042.MOV" 3 -f mov
  tag -Keys:ContentIdentifier=3F2504E0-4F89-11D3-9A0C-0305E82C3301 "$g/videos/IMG_0042.MOV"

  if $LARGE; then
    video "$g/videos/large-1080p.mp4" 120 -b:v 80M -maxrate 80M -bufsize 160M \
      -metadata creation_time=2025-02-01T08:30:00Z
  fi
}

# The file Photo search downloads, pinned as ModelCatalog pins it, for SentencePieceTest.
fetch_tokenizer() {
  local out="$OUT/models/siglip2-tokenizer.model"
  local sha=61a7b147390c64585d6c3543dd6fc636906c9af3865a5548f27f31aee1d4c8e2
  if [[ -f "$out" ]] && shasum -a 256 "$out" | grep -q "^$sha "; then return; fi
  mkdir -p "$OUT/models"
  curl -fsSL -o "$out.part" \
    https://huggingface.co/google/siglip2-base-patch16-224/resolve/75de2d55ec2d0b4efc50b3e9ad70dba96a7b2fa2/tokenizer.model
  shasum -a 256 "$out.part" | grep -q "^$sha " || { echo "tokenizer.model: hash mismatch" >&2; rm -f "$out.part"; exit 1; }
  mv "$out.part" "$out"
}

ground_truth() {
  # Same options Immich passes for videos (-ee) plus numeric values for comparison.
  # -api geolocation adds the nearest town's time zone, an independent check of ours.
  exiftool -q -q -json -G1 -a -n -ee -api largefilesupport=1 -api geolocation -r "$PUB" "$GEN" > "$OUT/ground-truth.json" || true
  echo "ground truth: $(jq length "$OUT/ground-truth.json") files → $OUT/ground-truth.json"
}

fetch_public
generate
fetch_tokenizer
ground_truth
echo "fixtures: $(find "$PUB" "$GEN" -type f | wc -l | tr -d ' ') files, $(du -sh "$OUT" | cut -f1)"
