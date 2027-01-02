#!/usr/bin/env bash
# compare-orders-plants.sh   plants differences into what made-up solves said. compare-orders.sh must find each of them and show the
# line, and must pass over the lines that may differ.
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(mktemp -d)
trap 'rm -rf "$root"' EXIT
bad=0
count=0
sum=0123456789abcdef0123456789abcdef

make() { # three solves that said the same, but for what may differ
  rm -f "$root"/*
  local turn
  for turn in 1 2 3; do
    printf 'public: %s\n' \
      "sums: graph/calls.tsv	12	$sum$sum" \
      "sums: raw2/flows.txt.gz	$turn	$turn$sum" \
      "digest of a kind: flow/PLUGIN/LambdaAnalysis/PARAMETER_PASSING 7 $sum" \
      "digest, not compared: as-written/put/PLUGIN/CloneChecks $turn $sum" \
      "digest: $sum$sum" \
      'accepted: GREEN' > "$root/$turn.sums"
  done
}

green() { # <name>
  local said
  if said=$("$here/compare-orders.sh" "$root"); then
    echo "$1: passed"
  else
    echo "::error::$1 must pass: $said"
    bad=1
  fi
}

red() { # <name> <text it must show>
  count=$((count + 1))
  local said
  if said=$("$here/compare-orders.sh" "$root"); then
    echo "::error::$1 must be red"
    bad=1
  elif [[ "$said" != *"$2"* ]]; then
    echo "::error::$1 is red, but does not show $2: $said"
    bad=1
  else
    echo "$1: red"
  fi
}

make; green 'the same result'
make; sed -i '/not compared/d' "$root/2.sums"; green 'a line less that is not compared'
make; sed -i 's/PASSING 7/PASSING 8/' "$root/2.sums"; red 'another number of a kind' '1 public: digest of a kind: flow/PLUGIN/LambdaAnalysis/PARAMETER_PASSING 8 '
make; sed -i "/of a kind/s/$sum/f$sum/" "$root/3.sums"; red 'another sum of a kind' "PARAMETER_PASSING 7 f$sum"
make; sed -i '/of a kind/d' "$root/3.sums"; red 'a kind less' '2 public: digest of a kind: '
make; sed -i "/calls.tsv/s/$sum/f$sum/" "$root/1.sums"; red 'another checksum of a file' '1 public: sums: graph/calls.tsv'
make; sed -i 's/^public: digest: 0/public: digest: 1/' "$root/2.sums"; red 'another digest' "1 public: digest: 1"
make; sed -i '/^public: digest: /d' "$root"/*.sums; red 'no digest anywhere' 'a solve without a digest'
make; sed -i '/flows.txt.gz/d' "$root/2.sums"; red 'no row for the flows' 'not exactly one row for the flows'
make; sed -i 's/accepted: GREEN/accepted: differs: calls/' "$root/2.sums"; red 'one solve that differs from the accepted graph' 'accepted: differs: calls'
rm -f "$root"/*; red 'no solve at all' 'no solve to compare'

echo "$count planted faults, bad $bad"
exit "$bad"
