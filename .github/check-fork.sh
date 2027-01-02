#!/usr/bin/env bash
# check-fork.sh <new folder>   builds the fork of Tai-e from nothing in another folder and compares its jar with the checksum
# in gradle/verification-metadata.xml. In a folder in memory the files are listed in another order, which must not change the jar.
set -uo pipefail
here=$(pwd)
folder="${1:-}"
[ -n "$folder" ] && [ ! -e "$folder" ] || { echo "a folder that does not exist yet"; exit 2; }
wanted=$(grep -A1 'name="Tai-e-[0-9a-f]*\.jar"' gradle/verification-metadata.xml | grep -o 'value="[0-9a-f]*"' | cut -d'"' -f2)
[[ "$wanted" =~ ^[0-9a-f]{64}$ ]] || { echo "::error::no checksum for the jar"; exit 1; }
name=$(grep -o 'name="Tai-e-[0-9a-f]*\.jar"' gradle/verification-metadata.xml | cut -d'"' -f2)
git clone --quiet "$here" "$folder" || exit 1
cd "$folder" || exit 1
./gradlew taie --no-daemon --no-build-cache --console=plain || exit 1
# By its full name: the jars with the sources and the documentation lie beside it.
jars=(build/tai-e/com/github/TimSchoenle/Tai-e/*/"$name")
[ "${#jars[@]}" -eq 1 ] && [ -f "${jars[0]}" ] || { echo "::error::not exactly one jar"; exit 1; }
made=$(sha256sum < "${jars[0]}" | cut -d' ' -f1)
echo "wanted $wanted"
echo "made   $made"
[ "$made" = "$wanted" ] || { echo "::error::the jar is another one"; exit 1; }
