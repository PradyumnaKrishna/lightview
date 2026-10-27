#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Builds the offline place table the engine uses to name where photos were taken and
# to infer their time zone, from GeoNames (CC BY 4.0, https://www.geonames.org): every
# populated place with at least 1,000 people, with its region and country names and
# its IANA time zone (as ExifTool's geolocation does).
#
# Output: engine/android/src/main/assets/places.tsv.gzip, gzipped, one place per line:
#   latitude <TAB> longitude <TAB> name <TAB> region <TAB> country <TAB> time zone
# After rebuilding it, bump Places.VERSION and MediaRules.RULES_VERSION in engine/core,
# so places and capture times are derived again (locally; no downloads).
#
# Usage: tools/geonames/build.sh
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
cache="$root/.cache/geonames"
# Not .gz: Android's asset packager gunzips .gz assets and drops the extension.
out="$root/engine/android/src/main/assets/places.tsv.gzip"
base=https://download.geonames.org/export/dump
mkdir -p "$cache" "$(dirname "$out")"

for f in cities1000.zip admin1CodesASCII.txt countryInfo.txt; do
  [[ -f "$cache/$f" ]] || curl -fsSL -o "$cache/$f" "$base/$f"
done
unzip -oq "$cache/cities1000.zip" -d "$cache"

# cities1000.txt columns: 2 name, 5 latitude, 6 longitude, 9 country code, 11 admin1 code,
# 18 time zone.
awk -F'\t' '
  FILENAME ~ /admin1CodesASCII/ { region[$1] = $2; next }
  FILENAME ~ /countryInfo/ { if ($0 !~ /^#/) country[$1] = $5; next }
  {
    printf "%.4f\t%.4f\t%s\t%s\t%s\t%s\n", $5, $6, $2, region[$9 "." $11], country[$9], $18
  }
' "$cache/admin1CodesASCII.txt" "$cache/countryInfo.txt" "$cache/cities1000.txt" \
  | LC_ALL=C sort -t$'\t' -k1,1g -k2,2g | gzip -9n > "$out"

echo "$(gzip -dc "$out" | wc -l | tr -d ' ') places, $(wc -c < "$out" | tr -d ' ') bytes: $out"
