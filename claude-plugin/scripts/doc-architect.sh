#!/bin/sh
# Runs DocArchitect in Docker on the current project.
# The project is mounted read-only and the container has no network, so nothing leaves the computer.
#
# Usage: doc-architect.sh <command> [arguments]
# DOC_ARCHITECT_IMAGE  Docker image
# DOC_ARCHITECT_CACHE  Directory to mount as /cache
set -eu

image=${DOC_ARCHITECT_IMAGE:-ghcr.io/emilholmegaard/doc-architect:latest}
project=$(cd "${CLAUDE_PROJECT_DIR:-.}" && pwd -P)

if ! command -v docker >/dev/null 2>&1; then
  echo "DocArchitect needs Docker, which isn't installed" >&2
  exit 127
fi

# Same paths as outside the container, because a Git worktree refers to its repository with a full path
root=$(git -C "$project" rev-parse --show-toplevel 2>/dev/null) || root=$project
root=$(cd "$root" && pwd -P)
git_dir=$(git -C "$project" rev-parse --git-common-dir 2>/dev/null) || git_dir=
if [ -n "$git_dir" ]; then
  git_dir=$(cd "$project" && cd "$git_dir" && pwd -P)
fi

set -- "$image" "$@"
case $git_dir in
  "" | "$root"/*) ;;
  *) set -- --mount "type=bind,src=$git_dir,dst=$git_dir,readonly" "$@" ;;
esac
if [ -n "${DOC_ARCHITECT_CACHE:-}" ]; then
  # Files in the cache must belong to the user
  set -- --user "$(id -u):$(id -g)" --mount "type=bind,src=$DOC_ARCHITECT_CACHE,dst=/cache" "$@"
fi

exec docker run --rm -i --network none \
  --mount "type=bind,src=$root,dst=$root,readonly" --workdir "$project" "$@"
