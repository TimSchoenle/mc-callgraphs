#!/usr/bin/env bash
# check-orders.sh <times>   solves the small example several times, with 1 to 4 processors in turn, and compares the results.
# The solver does its work in another order each time. Every checksum and the digest of the flows must be the same all the same,
# and the same as the accepted ones in solve/versions/0.1/accepted.tsv.
# The solver must be built before. The results stay in RUNNER_TEMP.
set -uo pipefail
[[ "${1:-}" =~ ^[1-9][0-9]?$ ]] || { echo "how many times?"; exit 2; }
places="$RUNNER_TEMP/orders"
mkdir -p "$places"
bad=0
for turn in $(seq "$1"); do
  processors=$(((turn - 1) % 4 + 1))
  folder="$places/$turn"
  echo "== solve $turn with $processors processors"
  # The word for the processors holds for the solver and everything it starts.
  taskset --cpu-list "0-$((processors - 1))" .github/solve-step.sh solve 0.1 client "$folder" --heap 3g || exit 1
  .github/solve-step.sh check 0.1 client "$folder" || bad=1
  .github/solve-step.sh accepted 0.1 client "$folder" > "$places/$turn.sums" || bad=1
  grep '^public: accepted: \|^public: digest: ' "$places/$turn.sums"
  # The flows are written in the order of the work, so their own checksum differs. Their digest is compared instead.
  [ "$(grep --count 'raw2/flows.txt.gz' "$places/$turn.sums")" -eq 1 ] || { echo "::error::not exactly one row for the flows"; bad=1; }
  grep --invert-match 'raw2/flows.txt.gz' "$places/$turn.sums" > "$places/$turn.said"
  # The numbers in this file are given in the order of the work. So its text shows whether the order was another one.
  zcat "$folder/raw2/flows.txt.gz" | sha256sum >> "$places/orders"
done
echo "orders of the work: $(sort -u "$places/orders" | wc -l) in $1 solves"
results=$(sha256sum "$places"/*.said | cut -d' ' -f1 | sort -u | wc -l)
echo "results: $results"
[ "$results" -eq 1 ] || { echo "::error::the result depends on the order of the work"; bad=1; }
[ "$(sort -u "$places/orders" | wc -l)" -gt 1 ] || [ "$1" -eq 1 ] || { echo "::error::the order was the same each time, so nothing was compared"; bad=1; }

# The analysis started by hand in another time zone must refuse. It stops before it reads anything.
said=$(java -Duser.timezone=Asia/Tokyo -cp 'solve/build/solver/*' de.timscho.mccallgraphs.solve.CallGraphRun run x 2>&1)
if [[ "$said" = *"must be started with -Duser.timezone=UTC"* ]]; then
  echo "another time zone: refused"
else
  echo "::error::another time zone was not refused"
  bad=1
fi
exit "$bad"
