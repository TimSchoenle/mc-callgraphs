#!/usr/bin/env bash
# check-starts.sh <version>   everything of a run up to the point where the solve would begin, for both sides. Then the analysis of
# the client itself, until it has read all settings, lists and notes.
# Each start is made in three time zones of the machine. What the run is told must be the same in all of them.
# The solver must be built before. The log is public, so only the public lines of the solver are shown.
set -uo pipefail
version="${1:-}"
[[ "$version" =~ ^[0-9]+(\.[0-9]+)+$ && -d "solve/versions/$version" ]] || { echo "::error::no such version"; exit 2; }
places="$RUNNER_TEMP/starts"
mkdir -p "$places"
bad=0
for side in client server; do
  folder="$places/$side"
  : > "$places/$side.plans"
  for zone in UTC Europe/Berlin Asia/Tokyo; do
    echo "== $version $side, $zone"
    rm -rf "$folder/start" "$folder/plan.tsv" "$folder/start.txt" "$folder/faults.txt"
    if TZ="$zone" .github/solve-step.sh start "$version" "$side" "$folder"; then
      sha256sum < "$folder/plan.tsv" >> "$places/$side.plans"
    else
      bad=1
    fi
  done
  if [ "$(wc -l < "$places/$side.plans")" -eq 3 ] && [ "$(sort -u "$places/$side.plans" | wc -l)" -eq 1 ]; then
    echo "$version $side: the same start in three time zones"
  else
    echo "::error::$version $side: a start is missing, or they differ"
    bad=1
  fi
done
echo "== $version client, the beginning of the analysis"
rm -rf "$places/client/start" "$places/client/plan.tsv" "$places/client/start.txt"
.github/solve-step.sh begin "$version" client "$places/client" --heap 4g --minutes 15 || bad=1
exit "$bad"
