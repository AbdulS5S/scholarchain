#!/usr/bin/env bash
# Deterministic subset of a pinned dblp monthly XML release. Owner: dataset-engineer.
# Subset rule: the first N complete top-level elements of <dblp> in document order, byte-exact
# (header, records, separators unchanged), closed with "</dblp>". No random sampling; seed n/a.
#
# Default: STREAMS the pinned release and stops after N records (only a few MB compressed are
# read), so the published MD5 of the full release CANNOT be checked in this mode; the output
# SHA-256 is checked against --expect-sha256 instead. With --source-gz PATH (a full release
# already downloaded by the human; >1 GB) the published MD5 is verified before extraction.
# Writes only under datasets/raw/dblp/. No credentials. Idempotent: an existing output with the
# expected SHA-256 is kept.
# Usage: make-dblp-subset.sh [--records N] [--source-gz PATH] [--expect-sha256 HEX]
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
RELEASE="2026-11-01"
URL="https://drops.dagstuhl.de/storage/artifacts/dblp/xml/2026/dblp-2026-11-01.xml.gz"
SOURCE_MD5="18ad5db59592406ec74289975c4b44cb"   # published: $URL.md5 (fetched 2026-11-30)
SOURCE_BYTES="1116142729"                       # HTTP Content-Length (fetched 2026-11-30)
DTD_URL="https://drops.dagstuhl.de/storage/artifacts/dblp/xml/2023/dblp-2023-06-28.dtd"
DTD_MD5="96e4283e71886dec2173718957293648"      # published: $DTD_URL.md5, verified 2026-11-30
MAX_BYTES=67108864
N=100000
SRC_GZ=""; EXPECT=""
while [ $# -gt 0 ]; do
  case "$1" in
    --records) N="${2:?--records needs a value}"; shift 2 ;;
    --source-gz) SRC_GZ="${2:?--source-gz needs a value}"; shift 2 ;;
    --expect-sha256) EXPECT="${2:?--expect-sha256 needs a value}"; shift 2 ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
done
case "$N" in ''|*[!0-9]*|0*) echo "--records must be a positive integer" >&2; exit 2 ;; esac
[ "$N" -le 100000 ] || { echo "--records must be at most 100000" >&2; exit 2; }

OUT_DIR="$ROOT/datasets/raw/dblp/release-$RELEASE"
OUT="$OUT_DIR/dblp-$RELEASE-first$N.xml"
SCRIPTS="$ROOT/datasets/scripts"
sha() { shasum -a 256 "$1" | awk '{print $1}'; }
md5of() { if command -v md5 >/dev/null 2>&1; then md5 -q "$1"; else md5sum "$1" | awk '{print $1}'; fi; }

if [ -f "$OUT" ] && [ -n "$EXPECT" ] && [ "$(sha "$OUT")" = "$EXPECT" ]; then
  echo "SKIP: $OUT present with matching sha256"; exit 0
fi
mkdir -p "$OUT_DIR"

# DTD beside the subset so a DTD-aware tool can resolve the DOCTYPE; the Hadoop parser does not need it.
DTD="$OUT_DIR/dblp-2023-06-28.dtd"
if [ ! -f "$DTD" ] || [ "$(md5of "$DTD")" != "$DTD_MD5" ]; then
  curl --fail --silent --show-error --proto '=https' -o "$DTD.part" "$DTD_URL"
  [ "$(md5of "$DTD.part")" = "$DTD_MD5" ] || { rm -f "$DTD.part"; echo "FAILED: dtd md5 mismatch" >&2; exit 1; }
  mv "$DTD.part" "$DTD"
fi

TMP="$OUT.part"
set +e
if [ -n "$SRC_GZ" ]; then
  [ "$(md5of "$SRC_GZ")" = "$SOURCE_MD5" ] || { echo "FAILED: $SRC_GZ md5 does not match published $SOURCE_MD5" >&2; exit 1; }
  echo "source md5 verified: $SOURCE_MD5"
  gzip -dc "$SRC_GZ" | python3 -I "$SCRIPTS/dblp_subset.py" --records "$N" --max-bytes "$MAX_BYTES" --out "$TMP"
  PS=("${PIPESTATUS[@]}"); PY_RC="${PS[1]}"
else
  echo "NOTE: streaming mode; full-release md5 $SOURCE_MD5 is NOT verified (would need the full $SOURCE_BYTES-byte file)"
  curl --fail --silent --show-error --proto '=https' "$URL" 2>/dev/null \
    | gzip -dc 2>/dev/null \
    | python3 -I "$SCRIPTS/dblp_subset.py" --records "$N" --max-bytes "$MAX_BYTES" --out "$TMP"
  PS=("${PIPESTATUS[@]}"); PY_RC="${PS[2]}"
  # curl (23) and gzip (SIGPIPE) fail by design once the extractor stops reading after N records.
fi
set -e
[ "$PY_RC" -eq 0 ] || { rm -f "$TMP"; echo "FAILED: extractor exited $PY_RC (pipe status ${PS[*]})" >&2; exit 1; }

python3 -I "$SCRIPTS/validate_dblp_subset.py" "$TMP"
GOT="$(sha "$TMP")"
if [ -n "$EXPECT" ] && [ "$GOT" != "$EXPECT" ]; then
  rm -f "$TMP"; echo "FAILED: sha256 mismatch (got $GOT, expected $EXPECT)" >&2; exit 1
fi
mv "$TMP" "$OUT"
echo "OK: $OUT bytes=$(wc -c < "$OUT" | tr -d ' ') sha256=$GOT"
