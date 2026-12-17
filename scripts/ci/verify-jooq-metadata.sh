#!/usr/bin/env bash
# The prepare step is destructive and is intended only for a clean disposable checkout.
set -euo pipefail

cd "$(dirname "${BASH_SOURCE[0]}")/../../src/backend/sharewise"

case "${1:-}" in
    prepare)
        if [[ -n "$(git status --porcelain=v1 --untracked-files=all -- .)" ]]; then
            echo 'Refusing to remove jOOQ metadata in a dirty backend checkout.' >&2
            exit 1
        fi
        git ls-files -z ':(glob)**/src/main/java/**/persistence/generated/**' | xargs -0 -r rm --
        ;;
    check)
        changes=$(git status --porcelain=v1 --untracked-files=all -- .)
        if [[ -n "$changes" ]]; then
            printf 'Committed jOOQ metadata is stale:\n%s\n' "$changes" >&2
            git diff -- .
            exit 1
        fi
        ;;
    *)
        echo "Usage: $0 prepare|check" >&2
        exit 2
        ;;
esac
