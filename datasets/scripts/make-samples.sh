#!/usr/bin/env bash
# Sample staging: verifies committed synthetic samples against the manifest sha256
# and copies them to datasets/work/samples/ (idempotent; skips matching copies).
# Deterministic: no randomness (seed n/a). No network access.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
MANIFEST="$ROOT/datasets/dataset-manifest.yaml"
WORK="$ROOT/datasets/work/samples"
sha_of() {
  if command -v shasum >/dev/null 2>&1; then shasum -a 256 "$1" | awk '{print $1}'
  elif command -v sha256sum >/dev/null 2>&1; then sha256sum "$1" | awk '{print $1}'
  else echo "FAILED: neither shasum nor sha256sum is available" >&2; exit 1
  fi
}

mkdir -p "$WORK"
status=0
paths="$(awk '/^ *- path: /{p=$3} /^ *sha256: /{print p" "$2}' "$MANIFEST")"
while read -r path sha; do
  [ -n "$path" ] || continue
  src="$ROOT/$path"
  if [ "$(sha_of "$src")" != "$sha" ]; then
    echo "MISMATCH: $path" >&2; status=1; continue
  fi
  dst="$WORK/$(basename "$path")"
  if [ -f "$dst" ] && [ "$(sha_of "$dst")" = "$sha" ]; then
    echo "SKIP: $dst"
  else
    cp "$src" "$dst"; echo "STAGED: $dst"
  fi
done <<< "$paths"
exit "$status"
