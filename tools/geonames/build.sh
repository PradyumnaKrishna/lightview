#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Builds the offline place table the engine uses to name where photos were taken, to find them
# by country, region, district and city, and to infer their time zone, from GeoNames (CC BY 4.0,
# https://www.geonames.org): every populated place with at least 1,000 people.
#
# Output: engine/android/src/main/assets/places.tsv.gzip, gzipped: a line naming the source and
# the day of its dumps (@source geonames 2026-12-01), then three sections, each after a line
# naming it:
#   @zones   one IANA time zone per line; places refer to one by its line number, from 0
#   @areas   key (country code, then admin1 and admin2 codes, '.'-joined: IN, IN.19, IN.19.536),
#            name, other names ('|'-separated: "Coorg" for the district of Kodagu)
#   @places  GeoNames ID, latitude, longitude, name, feature code, population, country code,
#            admin1 code, admin2 code, time zone number, other names ('|'-separated: Latin-script
#            alternate names of places of 15,000 or more and of regional and national seats, so
#            "Bangalore" finds Bengaluru)
# Areas have their own section because ~170,000 rows repeating them took a quarter of the file.
# When a rebuild changes what photos are given, bump Places.VERSION (PlacesTest pins the table to
# it) and MediaRules.RULES_VERSION in engine/core, so places and capture times are derived again
# (locally; no downloads).
#
# Usage: tools/geonames/build.sh   (GEONAMES_CACHE=<dir> reads the downloads from another folder)
set -euo pipefail

root="$(cd "$(dirname "$0")/../.." && pwd)"
cache="${GEONAMES_CACHE:-$root/.cache/geonames}"
# Not .gz: Android's asset packager gunzips .gz assets and drops the extension.
out="$root/engine/android/src/main/assets/places.tsv.gzip"
base=https://download.geonames.org/export/dump
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$cache" "$(dirname "$out")"

for f in cities1000.zip alternateNamesV2.zip admin1CodesASCII.txt admin2Codes.txt countryInfo.txt; do
  [[ -f "$cache/$f" ]] || curl -fsSLR -o "$cache/$f" "$base/$f"
done
unzip -oq "$cache/cities1000.zip" -d "$tmp"

# cities1000.txt columns: 1 ID, 2 name, 4 alternate names, 5 latitude, 6 longitude,
# 8 feature code, 9 country code, 11 admin1 code, 12 admin2 code, 15 population, 18 time zone.
# alternateNamesV2.txt: 2 ID, 3 language, 4 name, 7 colloquial, 8 historic; read only for regions, districts
# and countries, in English or no language, neither nicknames nor former names.
# Byte-wise (LC_ALL=C): a name with a byte from \312 up is outside Latin script, and one starting
# in lowercase is a transliteration from another script.
unzip -p "$cache/alternateNamesV2.zip" alternateNamesV2.txt | LC_ALL=C awk -F'\t' -v areas="$tmp/areas" '
  function latin(a, name) {
    return a != "" && a != name && a ~ /^[A-Z\303-\311]/ && a !~ /[\312-\377]/ && a !~ /^[A-Z0-9]+$/ &&
      split(a, words, " ") <= 4
  }
  function add(list, a) { return index("|" list "|", "|" a "|") ? list : list (list == "" ? "" : "|") a }
  FILENAME ~ /admin1CodesASCII/ { label[$1] = $2; area[$4] = $1; name[$4] = $2; next }
  FILENAME ~ /admin2Codes/ { label[$1] = $2; area[$4] = $1; name[$4] = $2; next }
  FILENAME ~ /countryInfo/ { if ($0 !~ /^#/) { label[$1] = $5; area[$17] = $1; name[$17] = $5 }; next }
  FILENAME == "-" {
    if (($2 in area) && ($3 == "" || $3 == "en") && $7 != 1 && $8 != 1 && latin($4, name[$2])) {
      known[area[$2]] = add(known[area[$2]], $4)
    }
    next
  }
  {
    others = ""
    if ($15 >= 15000 || $8 ~ /^PPL(A[0-9]?|C)$/) {
      n = split($4, names, ",")
      for (i = 1; i <= n; i++) if (latin(names[i], $2)) others = add(others, names[i])
    }
    used[$9]; used[$9 "." $11]; used[$9 "." $11 "." $12]
    printf "%s\t%.4f\t%.4f\t%s\t%s\t%d\t%s\t%s\t%s\t%s\t%s\n", $1, $5, $6, $2, $8, $15, $9, $11, $12, $18, others
  }
  END {
    for (key in used) {
      if (label[key] != "" || known[key] != "") printf "%s\t%s\t%s\n", key, label[key], known[key] > areas
    }
  }
' "$cache/admin1CodesASCII.txt" "$cache/admin2Codes.txt" "$cache/countryInfo.txt" - "$tmp/cities1000.txt" \
  | LC_ALL=C sort -t$'\t' -k2,2g -k3,3g > "$tmp/places"

cut -f10 "$tmp/places" | LC_ALL=C sort -u > "$tmp/zones"
{
  # -R above keeps the server's date on each download.
  echo "@source geonames $(date -u -r "$cache/cities1000.zip" +%F)"
  echo @zones
  cat "$tmp/zones"
  echo @areas
  LC_ALL=C sort "$tmp/areas"
  echo @places
  LC_ALL=C awk -F'\t' -v OFS='\t' 'FILENAME == ARGV[1] { zone[$1] = FNR - 1; next } { $10 = zone[$10]; print }' \
    "$tmp/zones" "$tmp/places"
} | gzip -9n > "$out"

echo "$(wc -l < "$tmp/places" | tr -d ' ') places, $(wc -c < "$out" | tr -d ' ') bytes: $out"
