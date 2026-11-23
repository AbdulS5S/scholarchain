#!/usr/bin/env bash
# Bounded, idempotent dataset fetch. Default mode is a DRY RUN: no network access.
# Network fetch requires --full; bytes are capped by --max-bytes (default 1048576).
# Output only under datasets/raw/<dataset>/. No credentials are used or embedded.
# Crossref: --url is always required. Polite-pool email comes only from env SCHOLARCHAIN_CROSSREF_MAILTO
# (appended as mailto= for api.crossref.org URLs); never hardcoded. Rate limits UNVERIFIED.
# Usage: download.sh --dataset dblp|openalex|orcid|crossref [--url URL] [--full] [--max-bytes N] [--sha256 HEX]
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
DATASET=""; URL=""; FULL=0; MAX_BYTES=1048576; SHA=""
need_value() {
  if [ $# -lt 2 ] || [ -z "$2" ] || [ "${2#--}" != "$2" ]; then
    echo "$1 requires a value" >&2; exit 2
  fi
}
while [ $# -gt 0 ]; do
  case "$1" in
    --dataset) need_value "$@"; DATASET="$2"; shift 2 ;;
    --url) need_value "$@"; URL="$2"; shift 2 ;;
    --full) FULL=1; shift ;;
    --max-bytes) need_value "$@"; MAX_BYTES="$2"; shift 2 ;;
    --sha256) need_value "$@"; SHA="$2"; shift 2 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done

case "$DATASET" in
  dblp) DEFAULT_URL="https://dblp.org/xml/dblp.xml.gz" ;;
  openalex|orcid) DEFAULT_URL="" ;;  # partition/file URL must be given explicitly
  crossref)
    DEFAULT_URL=""
    [ -n "$URL" ] || { echo "--url is required for crossref" >&2; exit 2; }
    MAILTO="${SCHOLARCHAIN_CROSSREF_MAILTO:-}"
    case "$URL" in
      https://api.crossref.org/*)
        if [ -n "$MAILTO" ]; then
          case "$URL" in *\?*) URL="$URL&mailto=$MAILTO" ;; *) URL="$URL?mailto=$MAILTO" ;; esac
        else
          echo "NOTE: SCHOLARCHAIN_CROSSREF_MAILTO unset; polite-pool identification UNVERIFIED-to-configure" >&2
        fi ;;
    esac ;;
  *) echo "--dataset must be dblp, openalex, orcid, or crossref" >&2; exit 2 ;;
esac
URL="${URL:-$DEFAULT_URL}"
case "$MAX_BYTES" in ''|*[!0-9]*|0*) echo "--max-bytes must be a positive integer (no leading zeros), got: '$MAX_BYTES'" >&2; exit 2 ;; esac

OUT_DIR="$ROOT/datasets/raw/$DATASET"
BASE="$(basename "${URL:-unset}")"; BASE="${BASE%%\?*}"
OUT="$OUT_DIR/${BASE:-unset}"
# A capped fetch that hit the byte limit is never stored under the canonical name.
PARTIAL="$OUT.partial-$MAX_BYTES"

# Printed URLs never show the polite-pool email.
SHOW_URL="$(printf '%s' "$URL" | sed -E 's/mailto=[^&]*/mailto=<redacted>/g')"
if [ "$FULL" -ne 1 ]; then
  echo "DRY RUN (no network). Would fetch: ${SHOW_URL:-<no URL: pass --url>}"
  echo "  to: $OUT (or $PARTIAL if truncated at the cap)  cap: $MAX_BYTES bytes. Re-run with --full to fetch."
  exit 0
fi
[ -n "$URL" ] || { echo "--url is required for $DATASET" >&2; exit 2; }

sha_of() {
  if command -v shasum >/dev/null 2>&1; then shasum -a 256 "$1" | awk '{print $1}'
  elif command -v sha256sum >/dev/null 2>&1; then sha256sum "$1" | awk '{print $1}'
  else echo "FAILED: neither shasum nor sha256sum is available" >&2; exit 1
  fi
}

for f in "$OUT" "$PARTIAL"; do
  if [ -f "$f" ] && [ -n "$SHA" ] && [ "$(sha_of "$f")" = "$SHA" ]; then
    echo "SKIP: $f present with matching sha256"; exit 0
  fi
done

mkdir -p "$OUT_DIR"
TMP="$OUT.part"
# head -c reads one byte past the cap so truncation is detected from the size, not from
# curl's exit status (curl can exit 0 after head cut the body if it fit in the pipe buffer).
# curl's exit status is checked separately from head's (PIPESTATUS, pipefail suspended).
set +e
curl --fail --silent --show-error --location --proto '=https' "$URL" | head -c "$((MAX_BYTES + 1))" > "$TMP"
PS=("${PIPESTATUS[@]}")
set -e
CURL_RC="${PS[0]}"; HEAD_RC="${PS[1]}"
SIZE="$(wc -c < "$TMP" | tr -d ' ')"
TRUNCATED=0
if [ "$HEAD_RC" -ne 0 ]; then
  rm -f "$TMP"; echo "FAILED: head exited $HEAD_RC" >&2; exit 1
fi
if [ "$SIZE" -gt "$MAX_BYTES" ]; then
  TRUNCATED=1
  head -c "$MAX_BYTES" "$TMP" > "$TMP.cut"
  mv "$TMP.cut" "$TMP"
  SIZE="$(wc -c < "$TMP" | tr -d ' ')"
fi
case "$CURL_RC" in
  0) ;;
  23|141)
    # 23 = curl write error, 141 = SIGPIPE: only acceptable when the body exceeded the cap.
    if [ "$TRUNCATED" -ne 1 ]; then
      rm -f "$TMP"; echo "FAILED: fetch exited with status $CURL_RC with $SIZE bytes (not above cap $MAX_BYTES)" >&2; exit 1
    fi ;;
  *) rm -f "$TMP"; echo "FAILED: fetch exited with status $CURL_RC" >&2; exit 1 ;;
esac
[ "$SIZE" -gt 0 ] || { rm -f "$TMP"; echo "FAILED: nothing fetched" >&2; exit 1; }
GOT="$(sha_of "$TMP")"
if [ -n "$SHA" ] && [ "$GOT" != "$SHA" ]; then
  rm -f "$TMP"; echo "FAILED: sha256 mismatch (got $GOT)" >&2; exit 1
fi
DEST="$OUT"
if [ "$TRUNCATED" -eq 1 ]; then
  DEST="$PARTIAL"
  echo "NOTE: truncated at --max-bytes=$MAX_BYTES; stored as partial file, not the canonical name"
fi
mv "$TMP" "$DEST"
echo "OK: $DEST bytes=$SIZE sha256=$GOT truncated=$TRUNCATED (record in datasets/dataset-manifest.yaml)"
