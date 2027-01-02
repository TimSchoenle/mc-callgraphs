#!/usr/bin/env bash
# may-publish.sh <folder>   says whether the release in the folder may be published. No person is asked after it, so this is the
# whole list of conditions. Each must be shown to hold: what was not checked, or could not be asked, counts as red.
# may-publish-plants.sh breaks each of them once.
#
#  1. The workflow was started by hand, from main, for one client, without a trial, with a number for the release.
#  2. .github/may-be-published.txt names the version.
#  3. Every step of the job that solved ended well. None was left out.
#  4. Every check of the graph is green in its recipe, and each one named here is there. The step that compares the graph with the
#     accepted one said that they are the same. Without an accepted graph it ends well too, but does not say so.
#  5. The recipe and the list of files are of this commit, this game version, this side and this name.
#  6. The folder holds exactly the files of a release (check-release.sh), and they are those the first job handed on.
#  7. The build and the long checks of this commit are green.
#  8. No release and no tag has this name.
#
# The job that publishes asks once more what only it can see: whether there is a draft of this name.
set -uo pipefail
export LC_ALL=C
here=$(cd "$(dirname "$0")" && pwd)
folder=${1:-}
name="$SIDE-$VERSION-$NUMBER"

steps=(inputs solve check pack accepted release leaves handed)
checks=(
  'classes read'
  'nothing switched itself off'
  'no new doubt'
  'every library is read'
  'no native method may call back unseen'
  'no missing class is one of the release'
  'fields of memory offsets'
  'result as the run left it'
  'same calls as the accepted graph'
)
workflows=(build.yml long-checks.yml)

refuse() {
  echo "::error::not published, condition $1: $2"
  exit 1
}

same() { # <number> <what> <found> <wanted>
  [ "$3" = "$4" ] || refuse "$1" "$2"
}

# 1
same 1 'the workflow was not started by hand' "$GITHUB_EVENT_NAME" workflow_dispatch
same 1 'this is not main' "$GITHUB_REF" refs/heads/main
same 1 'only a client can be released' "$SIDE" client
same 1 'the graph of a trial is never released' "$TRIAL" ''
[[ "$VERSION" =~ ^[0-9]+(\.[0-9]+)+$ ]] || refuse 1 'not one version'
[[ "$NUMBER" =~ ^[1-9][0-9]{0,5}$ ]] || refuse 1 'not a number of a release'

# 2
grep --quiet --line-regexp --fixed-strings -- "$VERSION" "${ALLOWED:-$here/may-be-published.txt}" || refuse 2 'this version may not be published yet'

# 3
for step in "${steps[@]}"; do
  same 3 "the step $step did not end well" "$(jq --raw-output --arg step "$step" '.[$step] // "missing"' <<< "$STEPS")" success
done

# 6, before anything in the folder is read
"$here/check-release.sh" "$folder" || refuse 6 'the folder is not one of a release'
[[ "$SUMS" =~ ^[0-9a-f]{64}$ ]] || refuse 6 'the first job named no checksum'
same 6 'these are not the files of the first job' "$(sha256sum < "$folder/SHA256SUMS" | cut --characters=-64)" "$SUMS"

# 4
found=$(awk -F '\t' '$1 == "RESULT" && $2 ~ /^check / { print substr($2, 7) "\t" $3 }' "$folder/recipe.tsv" | sort)
same 4 'a check is missing, was added, did not run or is not green' "$found" "$(printf '%s\tGREEN\n' "${checks[@]}" | sort)"

same 4 'the graph was not compared with an accepted one, or is another one' "$SAME" true

# 5
fact() { awk -F '\t' -v part="$1" -v name="$2" '$1 == part && $2 == name { print $3 }' "$folder/recipe.tsv"; }
same 5 'the recipe is of another commit' "$(fact SOURCE mc-callgraphs)" "$GITHUB_SHA"
same 5 'the recipe is of another version' "$(fact RECIPE game)" "$VERSION"
same 5 'the recipe is of another side' "$(fact RECIPE side)" "$SIDE"
same 5 'the list of files is of another release' "$(awk -F '\t' '$1 == "graph" { print $2 }' "$folder/files.tsv")" "$name"

# 7
for workflow in "${workflows[@]}"; do
  runs=$(gh api "repos/$GITHUB_REPOSITORY/actions/workflows/$workflow/runs?head_sha=$GITHUB_SHA&branch=main&per_page=100") || refuse 7 "GitHub did not say how $workflow ended"
  ended=$(jq --raw-output --arg commit "$GITHUB_SHA" '[.workflow_runs[] | select(.head_sha == $commit and (.event == "push" or .event == "workflow_dispatch"))]
    | max_by(.run_number) | if . == null then "never started" elif .status != "completed" then "not finished" else .conclusion end' <<< "$runs") || refuse 7 "the answer about $workflow cannot be read"
  same 7 "$workflow of this commit: $ended" "$ended" success
done

# 8
tags=$(gh api "repos/$GITHUB_REPOSITORY/git/matching-refs/tags/$name" | jq --arg ref "refs/tags/$name" '[.[] | select(.ref == $ref)] | length') || refuse 8 'GitHub did not name the tags'
same 8 'there is a tag of this name' "$tags" 0
releases=$(gh api --paginate "repos/$GITHUB_REPOSITORY/releases?per_page=100" | jq --slurp --arg name "$name" '[.[][] | select(.tag_name == $name)] | length') || refuse 8 'GitHub did not name the releases'
same 8 'there is a release of this name' "$releases" 0

echo "all 8 conditions hold for $name"
