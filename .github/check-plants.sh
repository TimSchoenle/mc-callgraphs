#!/usr/bin/env bash
# check-plants.sh   plants faults into this repository that the checks of the build must find. A check that stays green with a
# planted fault is worth nothing. Needs the fork in build/tai-e. Leaves the folder as it was.
# The real list of private words is not public. So the words here are made up, and only the way the list works is tested.
set -uo pipefail
logs="$RUNNER_TEMP/plants"
mkdir -p "$logs"
words="$logs/words.txt"
made_up='quill''wort' # in two parts, as this file is checked, too
printf 'word %s\npattern de\\.quill\\.[a-z]+\nallow de.quill.open\n' "$made_up" > "$words"
with_list="-PprivateWords=$words"
metadata=gradle/verification-metadata.xml
export GIT_AUTHOR_NAME=planted GIT_AUTHOR_EMAIL=planted GIT_COMMITTER_NAME=planted GIT_COMMITTER_EMAIL=planted
bad=0
count=0

build() { ./gradlew --no-daemon --console=plain "$@"; }

green() { # <name> <words for Gradle>...
  local name=$1
  shift
  if build "$@" > "$logs/$name.log" 2>&1; then
    echo "$name: green"
  else
    echo "::error::$name must be green"
    tail -20 "$logs/$name.log"
    bad=1
  fi
}

red() { # <name> <text the failure must hold> <words for Gradle>...
  local name=$1 text=$2
  shift 2
  count=$((count + 1))
  if build "$@" > "$logs/$name.log" 2>&1; then
    echo "::error::$name must be red"
    bad=1
  elif grep -qE "$text" "$logs/$name.log"; then
    echo "$name: red"
  else
    echo "::error::$name is red for another reason"
    tail -20 "$logs/$name.log"
    bad=1
  fi
}

plant_commit() { # <tree> <message>
  git update-ref refs/plant/one "$(printf '%b' "$2" | git commit-tree "$1")"
}

green without-the-list checkCommittedFiles
grep -qx 'private words not checked' "$logs/without-the-list.log" || { echo "::error::it does not say that the words were not checked"; bad=1; }
green with-the-list "$with_list" checkCommittedFiles
! grep -q 'not checked' "$logs/with-the-list.log" || { echo "::error::the words were not checked"; bad=1; }

# The list itself: missing, lost, and inside the repository.
red no-list 'list of private words is needed here' checkBeforePublishing
red lost-list 'private words does not exist' "-PprivateWords=$logs/none.txt" checkCommittedFiles
printf 'word x\n' > inside.txt
red list-inside 'must not lie in the repository' "-PprivateWords=$(pwd -W 2> /dev/null || pwd)/inside.txt" checkCommittedFiles
rm inside.txt

# What may not stand in a file.
printf 'see %s\n' 'Q'':/work/tree' > docs/planted.md
red path 'planted.md:1: a path' checkCommittedFiles
printf 'the %s reader\n' "$made_up" > docs/planted.md
red word 'planted.md:1: a private word' "$with_list" checkCommittedFiles
! grep -qi "$made_up" "$logs/word.log" || { echo "::error::the word stands in the log"; bad=1; }
printf 'package de.qui''ll.closed\n' > docs/planted.md
red pattern 'planted.md:1: a private word' "$with_list" checkCommittedFiles
printf 'package de.quill.open\n' > docs/planted.md
green allowed "$with_list" checkCommittedFiles
rm docs/planted.md
printf '\0\1\2' > docs/planted.bin
red binary 'planted.bin: a binary' checkCommittedFiles
rm docs/planted.bin

# What may not stand in a message, or in a file of an old commit.
plant_commit "$(git hash-object -t tree -w --stdin < /dev/null)" 'feat: x\n\nCla''ude-Session: y\n'
red message 'commit [0-9a-f]+:3: a link to a session' checkCommittedFiles
blob=$(printf 'first\nthe %s reader\n' "$made_up" | git hash-object -w --stdin)
plant_commit "$(printf '100644 blob %s\told.md\n' "$blob" | git mktree)" 'feat: x\n'
red history 'old.md:2: a private word \(in the history' "$with_list" checkBeforePublishing
git update-ref -d refs/plant/one

# A source file that Git ignores. It must be a new one, as Git does not ignore a file it already follows.
planted=build-logic/src/main/kotlin/de/timscho/mccallgraphs/build/Planted.kt
cp .gitignore "$logs/gitignore.keep"
echo 'build/' >> .gitignore
printf 'package de.timscho.mccallgraphs.build\n' > "$planted"
red ignored 'Planted.kt: ignored by Git' checkCommittedFiles
cp "$logs/gitignore.keep" .gitignore
rm "$planted"

# One jar that holds classes of other projects.
cp solve/build.gradle.kts "$logs/solve.keep"
echo 'tasks.jar { duplicatesStrategy = DuplicatesStrategy.EXCLUDE; from({ configurations.compileClasspath.get().filter { it.isFile }.map { zipTree(it) } }) }' >> solve/build.gradle.kts
red one-jar 'classes of other projects' :solve:jar
cp "$logs/solve.keep" solve/build.gradle.kts

# A library with another checksum.
cp "$metadata" "$logs/metadata.keep"
awk '/<component group="org.jspecify" name="jspecify"/{p=1} p && /sha256 value=/{sub(/value="[0-9a-f][0-9a-f][0-9a-f][0-9a-f]/, "value=\"0000"); p=0} {print}' "$logs/metadata.keep" > "$metadata"
! cmp -s "$metadata" "$logs/metadata.keep" || { echo "::error::the checksum was not planted"; bad=1; }
red checksum 'ependency verification failed' --rerun-tasks :reader:compileJava
cp "$logs/metadata.keep" "$metadata"

[ -z "$(git status --porcelain)" ] || { echo "::error::a planted fault was left behind"; bad=1; }
echo "$count faults planted"
exit "$bad"
