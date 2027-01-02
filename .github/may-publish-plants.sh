#!/usr/bin/env bash
# may-publish-plants.sh   breaks each condition of a release once. may-publish.sh must refuse for the right reason, and take the
# release without a fault. Then the same for the comparison in the job that publishes, taken out of solve.yml as it stands there.
# GitHub's answers are made up here: a program named gh gives them.
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(mktemp -d)
trap 'rm -rf "$root"' EXIT
bad=0
count=0
unset GITHUB_OUTPUT

mkdir "$root/bin"
cat > "$root/bin/gh" <<'END_OF_GH'
#!/usr/bin/env bash
case "$*" in
  *workflows/build.yml/runs*) file=build ;;
  *workflows/long-checks.yml/runs*) file=long ;;
  *matching-refs/tags/*) file=tags ;;
  *releases\?*) file=releases ;;
  *) exit 9 ;;
esac
[ -f "$ANSWERS/$file" ] || exit 1
cat "$ANSWERS/$file"
END_OF_GH
chmod +x "$root/bin/gh"
export PATH="$root/bin:$PATH" ANSWERS="$root/answers" ALLOWED="$root/allowed.txt"
commit=$(printf 'a%.0s' {1..40})

sums() {
  (cd "$root/release" && rm -f SHA256SUMS && sha256sum --text -- * > "$root/sums" && mv "$root/sums" SHA256SUMS)
  SUMS=$(sha256sum < "$root/release/SHA256SUMS" | cut --characters=-64)
}

run() { # <event> <status> <conclusion> <number>
  printf '{"head_sha":"%s","event":"%s","status":"%s","conclusion":"%s","run_number":%s}' "$commit" "$1" "$2" "$3" "$4"
}

make() { # everything as it has to be
  rm -rf "$root/release" "$ANSWERS"
  mkdir "$root/release" "$ANSWERS"
  local file
  for file in calls.bin.xz classes.txt.xz contexts.txt.xz decided.txt.xz derived.txt.xz fields.txt.xz folded.txt.xz heap.bin.xz \
    merged-arrays.txt.xz methods.txt.xz objects.txt.xz open.txt.xz rest.txt.xz sets.bin.xz settings.txt.xz starts.txt.xz variables.bin.xz \
    contents.tsv digests.txt inputs.tsv recipe-files.zip COPYING COPYING.LESSER LICENSE-DATA THIRD-PARTY-NOTICES.md \
    "Tai-e-$commit.jar" solve-0.1.0.jar; do
    echo "$file" > "$root/release/$file"
  done
  printf 'files\t1\ngraph\tclient-0.1-7\n' > "$root/release/files.tsv"
  {
    printf 'RECIPE\tgame\t0.1\t-\nRECIPE\tside\tclient\t-\nSOURCE\tmc-callgraphs\t%s\t-\n' "$commit"
    for file in 'classes read' 'nothing switched itself off' 'no new doubt' 'every library is read' 'no native method may call back unseen' \
      'no missing class is one of the release' 'fields of memory offsets' 'result as the run left it' 'same calls as the accepted graph'; do
      printf 'RESULT\tcheck %s\tGREEN\t-\n' "$file"
    done
  } > "$root/release/recipe.tsv"
  sums
  echo 0.1 > "$ALLOWED"
  echo "{\"workflow_runs\":[$(run push completed success 5)]}" | tee "$ANSWERS/build" > "$ANSWERS/long"
  echo '[{"ref":"refs/tags/client-0.1-70"}]' > "$ANSWERS/tags"
  echo '[{"tag_name":"client-0.1-6"}]' > "$ANSWERS/releases"
  export SUMS SAME=true SIDE=client VERSION=0.1 TRIAL='' NUMBER=7 GITHUB_REPOSITORY=some/where GITHUB_SHA=$commit
  export GITHUB_EVENT_NAME=workflow_dispatch GITHUB_REF=refs/heads/main
  export STEPS='{"inputs":"success","solve":"success","check":"success","pack":"success","accepted":"success","release":"success","leaves":"success","handed":"success"}'
}

recipe() { # <sed command>   changes the recipe as the first job would have handed it on
  sed -i "$1" "$root/release/recipe.tsv"
  sums
}

judge() { # <name> <code> <text the refusal must hold> <what was said>
  count=$((count + 1))
  if [ "$2" -eq 0 ]; then
    echo "::error::$1 must stop the release"
    bad=1
  elif [[ "$4" != *"$3"* ]]; then
    echo "::error::$1 stops the release for another reason: $4"
    bad=1
  else
    echo "$1: stops the release"
  fi
}

red() { # <name> <text>
  local said
  said=$("$here/may-publish.sh" "$root/release" 2>&1)
  judge "$1" $? "$2" "$said"
}

make
"$here/may-publish.sh" "$root/release" | tail -1 | grep --quiet 'all 8 conditions hold for client-0.1-7' || { echo "::error::the release without a fault must be taken"; bad=1; }

make; GITHUB_EVENT_NAME=push; red 'a start by a push' 'condition 1: the workflow was not started by hand'
make; GITHUB_REF=refs/heads/check/main; red 'another branch' 'condition 1: this is not main'
make; SIDE=server; red 'a server' 'condition 1: only a client'
make; TRIAL=some-trial; red 'a trial' 'condition 1: the graph of a trial'
make; VERSION=0.1,0.2; red 'two versions' 'condition 1: not one version'
make; NUMBER=; red 'no number' 'condition 1: not a number'

make; echo '0.10' > "$ALLOWED"; red 'a version that is not allowed' 'condition 2'
make; rm "$ALLOWED"; red 'a lost list of versions' 'condition 2'

make; STEPS=${STEPS/'"check":"success"'/'"check":"failure"'}; red 'a red step' 'condition 3: the step check'
make; STEPS=${STEPS/'"pack":"success"'/'"pack":"skipped"'}; red 'a step that was left out' 'condition 3: the step pack'
make; STEPS='{}'; red 'nothing known of the steps' 'condition 3: the step inputs'

make; recipe 's/^\(RESULT\tcheck no new doubt\t\)GREEN/\1RED/'; red 'a red check' 'condition 4'
make; recipe 's/^\(RESULT\tcheck same calls as the accepted graph\t\)GREEN/\1NOT_RUN/'; red 'a check that did not run' 'condition 4'
make; recipe '/check every library is read/d'; red 'a check that is missing' 'condition 4'
make; SAME=; red 'a version without an accepted graph' 'condition 4: the graph was not compared'
make; STEPS=${STEPS/'"accepted":"success"'/'"accepted":"failure"'}; SAME=; red 'another graph than the accepted one' 'condition 3: the step accepted'

make; GITHUB_SHA=$(printf 'b%.0s' {1..40}); red 'a recipe of another commit' 'condition 5: the recipe is of another commit'
make; recipe 's/^\(RECIPE\tgame\t\)0.1/\10.2/'; red 'a recipe of another version' 'condition 5: the recipe is of another version'
make; recipe 's/^\(RECIPE\tside\t\)client/\1server/'; red 'a recipe of another side' 'condition 5: the recipe is of another side'
make; NUMBER=8; red 'a list of files of another number' 'condition 5: the list of files'

make; echo x > "$root/release/more.txt"; red 'one more file' 'condition 6: the folder'
make; echo x >> "$root/release/calls.bin.xz"; kept=$SUMS; sums; SUMS=$kept; red 'a file changed after the first job' 'condition 6: these are not the files'
make; SUMS=; red 'no checksum from the first job' 'condition 6: the first job named no checksum'

make; echo "{\"workflow_runs\":[$(run push completed failure 5)]}" > "$ANSWERS/build"; red 'a red build' 'condition 7: build.yml of this commit: failure'
make; echo "{\"workflow_runs\":[$(run push in_progress null 5)]}" > "$ANSWERS/long"; red 'long checks that still run' 'condition 7: long-checks.yml of this commit: not finished'
make; echo "{\"workflow_runs\":[$(run push completed cancelled 5)]}" > "$ANSWERS/long"; red 'long checks that were cancelled' 'long-checks.yml of this commit: cancelled'
make; echo '{"workflow_runs":[]}' > "$ANSWERS/long"; red 'long checks that never started' 'long-checks.yml of this commit: never started'
make; echo "{\"workflow_runs\":[$(run push completed success 5),$(run workflow_dispatch completed failure 6)]}" > "$ANSWERS/long"; red 'long checks that are red in the last run' 'long-checks.yml of this commit: failure'
make; echo "{\"workflow_runs\":[$(run pull_request completed success 5)]}" > "$ANSWERS/build"; red 'only the build of a pull request' 'build.yml of this commit: never started'
make; rm "$ANSWERS/build"; red 'no answer about the build' 'condition 7: GitHub did not say'

make; echo '[{"ref":"refs/tags/client-0.1-7"}]' > "$ANSWERS/tags"; red 'a tag of this name' 'condition 8: there is a tag'
make; echo '[{"tag_name":"client-0.1-6"}][{"tag_name":"client-0.1-7"}]' > "$ANSWERS/releases"; red 'a release of this name on the second page' 'condition 8: there is a release'
make; rm "$ANSWERS/tags"; red 'no answer about the tags' 'condition 8: GitHub did not name the tags'

# The comparison in the job that publishes, which has no files of this repository.
sed -n "/compare.sh\" <<'END_OF_COMPARE'/,/^ *END_OF_COMPARE$/p" "$here/workflows/solve.yml" | sed '1d;$d;s/^          //' > "$root/compare.sh"
compared() { # <name> <text>
  local said
  said=$(bash "$root/compare.sh" "$root/release" 2>&1)
  judge "$1" $? "$2" "$said"
}
make
[ "$(bash "$root/compare.sh" "$root/release")" = 'all files are those of the first job' ] || { echo "::error::the comparison must take the files of the first job"; bad=1; }
make; echo x >> "$root/release/calls.bin.xz"; compared 'compared: a changed file' 'a file does not fit its checksum'
make; echo x > "$root/release/.more"; compared 'compared: a hidden file' 'there are other files'
make; rm "$root/release/recipe.tsv"; compared 'compared: a missing file' 'there are other files'
make; echo x >> "$root/release/calls.bin.xz"; kept=$SUMS; sums; SUMS=$kept; compared 'compared: a changed file with a fitting list' 'not that of the first job'
make; SUMS=; compared 'compared: no checksum from the first job' 'the first job gave no checksum'

echo "$count planted faults, bad $bad"
exit "$bad"
