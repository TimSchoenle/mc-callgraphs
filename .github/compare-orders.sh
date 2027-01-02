#!/usr/bin/env bash
# compare-orders.sh <folder>   whether several solves of one version said the same. The folder holds what the step `accepted` said
# about each, in 1.sums, 2.sums and so on. If they differ, the lines are shown that not all of them have.
# For the small example only: what its steps say may be shown.
set -uo pipefail
cd "${1:?which folder?}" || exit 2
bad=0
solves=0
for sums in [0-9]*.sums; do
  [ -f "$sums" ] || { echo "::error::no solve to compare"; exit 1; }
  solves=$((solves + 1))
  # The flows are written in the order of the work, so their own checksum differs. Their digest is compared instead.
  [ "$(grep --count 'raw2/flows.txt.gz' "$sums")" -eq 1 ] || { echo "::error::not exactly one row for the flows"; bad=1; }
  # Without the rows that the digest leaves out as they depend on the order of the work.
  grep --invert-match --regexp='raw2/flows.txt.gz' --regexp='^public: digest, not compared: ' "$sums" > "${sums%.sums}.said"
  grep --quiet '^public: digest: [0-9a-f]\{64\}$' "${sums%.sums}.said" || { echo "::error::a solve without a digest"; bad=1; }
done
results=$(sha256sum [0-9]*.said | cut -d' ' -f1 | sort -u | wc -l)
echo "results: $results"
if [ "$results" -ne 1 ]; then
  echo "::error::the result depends on the order of the work"
  echo "lines that not every solve has, each after the number of solves that have it:"
  sort [0-9]*.said | uniq -c | awk -v solves="$solves" '$1 != solves' | head -60
  bad=1
fi
exit "$bad"
