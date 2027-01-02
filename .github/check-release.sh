#!/usr/bin/env bash
# check-release.sh <folder>   says whether the files of a release may leave this machine, and names them for the upload.
# Whatever a workflow hands on can be fetched by others. So the folder must hold exactly the files named here: each one a plain
# file, none missing, and none that is not named. A new kind of file needs a change of this list, which a person reads.
# It shares no code with the program that fills the folder. A name that is not on the list is never shown, as it could be one of
# the game.
set -uo pipefail
shopt -s dotglob nullglob
export LC_ALL=C

names=(
  # the graph as numbers; the leak check has read each of these
  calls.bin.xz classes.txt.xz contexts.txt.xz decided.txt.xz derived.txt.xz fields.txt.xz folded.txt.xz heap.bin.xz
  merged-arrays.txt.xz methods.txt.xz objects.txt.xz open.txt.xz rest.txt.xz sets.bin.xz settings.txt.xz starts.txt.xz
  variables.bin.xz contents.tsv digests.txt inputs.tsv
  # how it was made; every word of these stands in this repository
  recipe.tsv recipe-files.zip files.tsv
  # the licences
  COPYING COPYING.LESSER LICENSE-DATA THIRD-PARTY-NOTICES.md
  # our own jars, which have a version in their name
  'Tai-e-[0-9a-f]{40}\.jar' 'solve-[0-9]+(\.[0-9]+)*(-SNAPSHOT)?\.jar'
  SHA256SUMS
)

refuse() {
  echo "::error::the folder of the release: $1"
  exit 1
}

[ -d "${1:-}" ] && [ ! -L "$1" ] || refuse 'there is none'
cd "$1" || refuse 'it cannot be opened'

files=(*)
found=()
for name in "${names[@]}"; do
  pattern=$name
  [[ "$name" = *'\.jar' ]] || pattern=${name//./\\.}
  hits=()
  for file in "${files[@]}"; do
    [[ "$file" =~ ^$pattern$ ]] && hits+=("$file")
  done
  [ "${#hits[@]}" -eq 1 ] || refuse "it has ${#hits[@]} files for the name $name of the list"
  file=${hits[0]}
  [ -f "$file" ] && [ ! -L "$file" ] && [ -s "$file" ] || refuse "$file is no plain file or is empty"
  found+=("$file")
done
[ "${#files[@]}" -eq "${#found[@]}" ] || refuse "it has $((${#files[@]} - ${#found[@]})) files that are not on the list"

# The list of checksums names every other file once, and each fits.
[ "$(cut --characters=67- SHA256SUMS | sort)" = "$(printf '%s\n' "${found[@]}" | grep --invert-match --line-regexp SHA256SUMS | sort)" ] \
  || refuse 'SHA256SUMS names other files'
sha256sum --check --strict --status SHA256SUMS || refuse 'a file does not fit its checksum'

if [ -n "${GITHUB_OUTPUT:-}" ]; then
  {
    echo 'files<<END_OF_FILES'
    for file in "${found[@]}"; do echo "$PWD/$file"; done
    echo END_OF_FILES
    echo "sums=$(sha256sum < SHA256SUMS | cut --characters=-64)"
  } >> "$GITHUB_OUTPUT"
fi
echo "the ${#found[@]} files of the release may leave this machine, $(cat -- "${found[@]}" | wc --bytes) bytes:"
cat SHA256SUMS
