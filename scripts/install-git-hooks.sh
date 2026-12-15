#!/bin/bash
# install-git-hooks.sh — Idempotently configure repo git hooks without shadowing global hooks (Refs Teclavya/teclavya-web#1647)
set -euo pipefail

git rev-parse --is-inside-work-tree >/dev/null 2>&1 || exit 0

REPO_ROOT="$(git rev-parse --show-toplevel)"
cd "$REPO_ROOT"

chmod +x .githooks/* 2>/dev/null || true

current="$(git config --get core.hooksPath || true)"
if [ -z "$current" ]; then
  git config core.hooksPath .githooks
  echo "[install-git-hooks] Configured local core.hooksPath -> .githooks"
else
  echo "[install-git-hooks] Preserving existing core.hooksPath: $current"
fi
