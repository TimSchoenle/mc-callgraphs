#!/usr/bin/env bash
# check-release-plants.sh   plants faults into a made-up folder of a release. check-release.sh must refuse each of them for the
# right reason, and take the folder without a fault.
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
unset GITHUB_OUTPUT
root=$(mktemp -d)
trap 'rm -rf "$root"' EXIT
bad=0
count=0

make() { # a folder as it has to be
  rm -rf "$root/release"
  mkdir "$root/release"
  cd "$root/release" || exit 1
  local name
  for name in calls.bin classes.txt contexts.txt decided.txt derived.txt fields.txt folded.txt heap.bin merged-arrays.txt methods.txt \
    objects.txt open.txt rest.txt sets.bin settings.txt starts.txt variables.bin; do
    echo "$name" > "$name.xz"
  done
  for name in contents.tsv digests.txt inputs.tsv recipe.tsv recipe-files.zip files.tsv COPYING COPYING.LESSER LICENSE-DATA \
    THIRD-PARTY-NOTICES.md "Tai-e-$(printf '0%.0s' {1..40}).jar" solve-0.1.0-SNAPSHOT.jar; do
    echo "$name" > "$name"
  done
  sums
}

sums() { # the checksums of what lies there now
  rm -f SHA256SUMS
  find . -type f -printf '%P\0' | LC_ALL=C sort --zero-terminated | xargs --null sha256sum --text > "$root/sums"
  mv "$root/sums" SHA256SUMS
}

red() { # <name> <text the refusal must hold>
  count=$((count + 1))
  local said
  if said=$("$here/check-release.sh" "$root/release"); then
    echo "::error::$1 must be refused"
    bad=1
  elif [[ "$said" != *"$2"* ]]; then
    echo "::error::$1 is refused for another reason: $said"
    bad=1
  elif [[ "$said" = *Secret* ]]; then
    echo "::error::$1: the name of the file is shown"
    bad=1
  else
    echo "$1: refused"
  fi
}

make
GITHUB_OUTPUT="$root/output" "$here/check-release.sh" "$root/release" > /dev/null || { echo "::error::the whole folder must be taken"; bad=1; }
[ "$(grep --count "/release/" "$root/output")" -eq 30 ] || { echo "::error::the upload would not get 30 names"; bad=1; }

make; echo x > Secret.txt; sums; red 'one more file' '1 files that are not on the list'
make; echo x > .Secret; sums; red 'a hidden file' '1 files that are not on the list'
make; mkdir Secret; red 'a folder' '1 files that are not on the list'
make; echo x > flows.txt.xz; sums; red 'the flows' '1 files that are not on the list'
make; echo x > rest.txt; sums; red 'the rest as text' '1 files that are not on the list'
make; echo x > callsxbin.xz; sums; red 'a name that only looks alike' '1 files that are not on the list'
make; echo x > solve-0.2.0.jar; sums; red 'a second jar of ours' 'it has 2 files for the name'
make; rm heap.bin.xz; sums; red 'a missing file' 'it has 0 files for the name heap.bin.xz'
make; : > heap.bin.xz; sums; red 'an empty file' 'heap.bin.xz is no plain file or is empty'
make; rm heap.bin.xz; mkdir heap.bin.xz; red 'a folder with the name of a file' 'heap.bin.xz is no plain file or is empty'
make; echo x >> calls.bin.xz; red 'a changed file' 'does not fit its checksum'
make; grep -v recipe.tsv SHA256SUMS > "$root/sums"; mv "$root/sums" SHA256SUMS; red 'a file without a checksum' 'SHA256SUMS names other files'
make; echo "$(printf '0%.0s' {1..64})  ../Secret" >> SHA256SUMS; red 'a checksum of another file' 'SHA256SUMS names other files'
# Git Bash on Windows makes a copy instead of a link, which is a plain file.
make; cp calls.bin.xz "$root/elsewhere"; rm calls.bin.xz; ln -s "$root/elsewhere" calls.bin.xz
if [ -L calls.bin.xz ]; then
  red 'a link' 'calls.bin.xz is no plain file or is empty'
else
  echo 'a link: left out, this system made none'
fi
cd "$root" && rm -rf release
red 'no folder' 'there is none'

echo "$count planted faults, bad $bad"
exit "$bad"
