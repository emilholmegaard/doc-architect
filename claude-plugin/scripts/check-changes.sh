#!/bin/sh
# Stop hook: compares the architecture with the main branch when Claude finishes.
# Exit code 2 makes Claude continue with the report. Each report is only given once.
set -eu

[ "${CLAUDE_PLUGIN_OPTION_CHECK_ON_STOP:-false}" = true ] || exit 0

# Claude is already answering an earlier report
case $(cat) in
  *'"stop_hook_active":true'* | *'"stop_hook_active": true'*) exit 0 ;;
esac

project=$(cd "${CLAUDE_PROJECT_DIR:-.}" && pwd -P)
cd "$project"
git rev-parse --verify --quiet HEAD >/dev/null 2>&1 || exit 0

DOC_ARCHITECT_IMAGE=${CLAUDE_PLUGIN_OPTION_IMAGE:-ghcr.io/emilholmegaard/doc-architect:latest}
severity=${CLAUDE_PLUGIN_OPTION_SEVERITY:-significant}
export DOC_ARCHITECT_IMAGE

# Another version of DocArchitect can find more, so models are kept for each image
image_id=$(docker image inspect --format '{{.Id}}' "$DOC_ARCHITECT_IMAGE" 2>/dev/null) || image_id=new
data=${CLAUDE_PLUGIN_DATA:?}/$(printf '%s\n%s\n' "$project" "$image_id" | git hash-object --stdin)
mkdir -p "$data/models"

# Nothing to do if no file has changed since the last check
state=$({
  echo "$severity"
  git rev-parse HEAD
  git diff HEAD
  git ls-files --others --exclude-standard -z | xargs -0 git hash-object -- 2>/dev/null
} | git hash-object --stdin)
[ "$state" != "$(cat "$data/state" 2>/dev/null)" ] || exit 0

code=0
report=$(DOC_ARCHITECT_CACHE=$data/models sh "$(dirname "$0")/doc-architect.sh" \
  diff --base auto --cache /cache --fail-on "$severity" 2>"$data/log") || code=$?

case $code in
  0) echo "$state" >"$data/state" ;;
  1)
    echo "$state" >"$data/state"
    [ "$report" != "$(cat "$data/report" 2>/dev/null)" ] || exit 0
    printf '%s\n' "$report" >"$data/report"
    {
      echo "DocArchitect found architecture changes on this branch, compared with the main branch."
      echo "Tell the user about the breaking and significant ones in a few plain sentences, and say which"
      echo "were part of the task. If a change wasn't intended, say so and suggest how to undo it."
      echo "Don't change code because of this report without asking."
      echo
      printf '%s\n' "$report" | head -n 80
    } >&2
    exit 2
    ;;
  *)
    reason=$(grep -m 1 -E '^(✗|docker:|DocArchitect|ERROR|Cannot)' "$data/log") || reason="see $data/log"
    echo "DocArchitect couldn't check the architecture. $reason" >&2
    exit 1
    ;;
esac
