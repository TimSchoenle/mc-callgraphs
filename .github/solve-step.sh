#!/usr/bin/env bash
# solve-step.sh <step> <word>...   runs one step of the solver in a workflow.
# The log of a workflow is public, and a program that fails may print names of the game. So only the lines
# that begin with "public: " are shown. Everything else stays in a file on the machine and is lost with it.
# The build is not around the solver: that leaves the memory to the solver.
set -uo pipefail
log="$RUNNER_TEMP/step-$1.log"
: > "$log"
java @solve/build/solver/java.args "$@" > "$log" 2>&1 &
solver=$!
# The lines appear while the step runs, as a solve takes hours.
tail --pid="$solver" --lines=+1 --follow "$log" 2> /dev/null | grep --line-buffered '^public: '
wait "$solver"
code=$?
if [ "$code" -ne 0 ]; then
  echo "::error::step $1 ended with code $code, $(grep --count --invert-match '^public: ' "$log") lines of its log are not shown"
fi
exit "$code"
