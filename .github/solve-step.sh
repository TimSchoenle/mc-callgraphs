#!/usr/bin/env bash
# solve-step.sh <step> <word>...   runs one step of the solver in a workflow.
# The log of a workflow is public, and a program that fails may print names of the game. So only the lines
# that begin with "public: " are shown. Everything else stays in a file on the machine and is lost with it.
# The build is not around the solver: that leaves the memory to the solver.
# The steps pack and release are a program of its own, as the solver's jars are part of the key of every graph.
set -uo pipefail
log="$RUNNER_TEMP/step-$1.log"
: > "$log"
program=solve/build/solver
[[ "$1" = pack || "$1" = release ]] && program=finish/build/finish
java "@$program/java.args" "$@" > "$log" 2>&1 &
solver=$!
# The lines appear while the step runs, as a solve takes hours.
tail --pid="$solver" --lines=+1 --follow "$log" 2> /dev/null | grep --line-buffered '^public: '
wait "$solver"
code=$?
# Code 4 is no fault: the version has no accepted graph to compare with. The workflow says so.
if [ "$code" -ne 0 ] && [ "$code" -ne 4 ]; then
  echo "::error::step $1 ended with code $code, $(grep --count --invert-match '^public: ' "$log") lines of its log are not shown"
fi
exit "$code"
