#!/usr/bin/env bash
# stage-spark213.sh: download and verify the pinned Apache Spark Scala 2.13 distribution,
# hadoop-aws and the AWS SDK bundle for the EMR SparkGraph step, into a local git-ignored
# directory. Makes no AWS call and uploads nothing: deploy.sh uploads the staged files to
# s3://<artifacts>/<s3_prefix>/ as part of the approved deploy.
#
# Usage: infra/scripts/stage-spark213.sh <local|dev|prod> [--offline]
#
#   <env>      required. The files are identical for every environment; the argument is
#              recorded in the output and makes the caller name the target explicitly
#              (deploy.sh passes its own environment).
#   --offline  never download; only verify files already staged (fails if one is missing).
#
# Source of truth: infra/terraform/modules/emr/spark213/artifacts.json (versions, URLs, sizes,
# pinned SHA-512 values, and the publisher's own checksum: SHA-512 for the Apache Spark
# release, SHA-1 for the Maven Central jars, which publish no SHA-256/512).
# A file already staged is accepted only when its SHA-512 equals the pin. A new download must
# match the pinned size and SHA-512, and its publisher checksum (fetched again from the
# published .sha512/.sha1 file) must equal both the pinned upstream value and the file's own
# digest. Any mismatch deletes the download and fails. Downloads use HTTPS only.
#
# Output: infra/plans/spark213/<spark_version>/<files> and SHA512SUMS (SCHOLARCHAIN_OUT_DIR
#   overrides infra/plans). Marker lines: SCHOLARCHAIN_SPARK213_*.
# Exit: 0 staged and verified; 1 download or verification failure; 2 usage.
set -euo pipefail
SC_SCRIPT_NAME="stage-spark213.sh"
# shellcheck source=infra/scripts/lib.sh
. "$(dirname "$0")/lib.sh"

ENV_NAME="${1:-}"
case "$ENV_NAME" in
  local | dev | prod) ;;
  -h | --help) sc_help ;;
  "") sc_usage "missing environment argument (local, dev or prod)" ;;
  *) sc_usage "unknown environment '$ENV_NAME' (local, dev or prod)" ;;
esac
shift
OFFLINE=false
while [ $# -gt 0 ]; do
  case "$1" in
    --offline) OFFLINE=true ;;
    -h | --help) sc_help ;;
    *) sc_usage "unknown argument: $1" ;;
  esac
  shift
done

sc_require_tools jq awk shasum
[ "$OFFLINE" = true ] || sc_require_tools curl

DIR="$(sc_spark213_stage_dir)"
VERSION="$(sc_spark213_field .spark_version)"
PREFIX="$(sc_spark213_field .s3_prefix)"
COUNT="$(jq -er '.artifacts | length' "$SC_SPARK213_LOCK")"
echo "SCHOLARCHAIN_SPARK213_INTENT env=$ENV_NAME spark=$VERSION files=$COUNT dir=$DIR offline=$OFFLINE lock=${SC_SPARK213_LOCK#"$SC_REPO_ROOT"/} s3_prefix=$PREFIX (no AWS call; upload happens only in deploy.sh)"
jq -r '.artifacts[] | "SCHOLARCHAIN_SPARK213_PLAN file=\(.file) bytes=\(.bytes) url=\(.url) sha512=\(.sha512)"' "$SC_SPARK213_LOCK"
mkdir -p "$DIR"

# Digest of a file for the publisher's algorithm.
digest() {
  case "$1" in
    sha512) sc_sha512 "$2" ;;
    sha1) shasum -a 1 "$2" | awk '{print $1}' ;;
    *) sc_fail "unsupported upstream checksum algorithm '$1'" ;;
  esac
}

file_size() {
  wc -c < "$1" | tr -d ' '
}

sc_step "stage"
i=0
while [ "$i" -lt "$COUNT" ]; do
  FILE="$(jq -er ".artifacts[$i].file" "$SC_SPARK213_LOCK")"
  URL="$(jq -er ".artifacts[$i].url" "$SC_SPARK213_LOCK")"
  BYTES="$(jq -er ".artifacts[$i].bytes" "$SC_SPARK213_LOCK")"
  PIN="$(jq -er ".artifacts[$i].sha512" "$SC_SPARK213_LOCK")"
  UP_ALG="$(jq -er ".artifacts[$i].upstream_checksum.algorithm" "$SC_SPARK213_LOCK")"
  UP_URL="$(jq -er ".artifacts[$i].upstream_checksum.url" "$SC_SPARK213_LOCK")"
  UP_PIN="$(jq -er ".artifacts[$i].upstream_checksum.value" "$SC_SPARK213_LOCK")"
  i=$((i + 1))
  printf '%s' "$FILE" | grep -Eq '^[A-Za-z0-9._-]+$' || sc_fail "unsafe file name in lock: $FILE"
  case "$URL$UP_URL" in
    https://*https://*) ;;
    *) sc_fail "non-HTTPS URL in lock for $FILE" ;;
  esac
  TARGET="$DIR/$FILE"

  if [ -f "$TARGET" ]; then
    GOT="$(sc_sha512 "$TARGET")"
    if [ "$GOT" = "$PIN" ]; then
      echo "SCHOLARCHAIN_SPARK213_CACHED file=$FILE sha512=OK"
      continue
    fi
    sc_fail "staged $TARGET has sha512 $GOT, pinned $PIN (remove it by hand to download again)"
  fi
  [ "$OFFLINE" = false ] || sc_fail "$TARGET is not staged and --offline was given"

  PART="$TARGET.part"
  sc_register_temp "$PART"
  rm -f "$PART"
  echo "SCHOLARCHAIN_SPARK213_DOWNLOAD file=$FILE url=$URL"
  sc_with_timeout 3600 curl -fsSL --proto '=https' --tlsv1.2 --retry 2 -o "$PART" "$URL"
  GOT_BYTES="$(file_size "$PART")"
  [ "$GOT_BYTES" = "$BYTES" ] || sc_fail "$FILE: downloaded $GOT_BYTES bytes, pinned $BYTES"
  GOT="$(sc_sha512 "$PART")"
  [ "$GOT" = "$PIN" ] || sc_fail "$FILE: sha512 $GOT != pinned $PIN"
  PUBLISHED="$(sc_with_timeout 120 curl -fsSL --proto '=https' --tlsv1.2 --retry 2 "$UP_URL" | awk 'NR == 1 {print tolower($1)}')"
  [ "$PUBLISHED" = "$UP_PIN" ] || sc_fail "$FILE: publisher $UP_ALG at $UP_URL is '$PUBLISHED', pinned $UP_PIN"
  OWN="$(digest "$UP_ALG" "$PART")"
  [ "$OWN" = "$UP_PIN" ] || sc_fail "$FILE: own $UP_ALG $OWN != publisher $UP_PIN"
  mv "$PART" "$TARGET"
  echo "SCHOLARCHAIN_SPARK213_VERIFIED file=$FILE bytes=$GOT_BYTES sha512=OK publisher_$UP_ALG=OK"
done

sc_step "sha512sums"
PINS="$(sc_spark213_pins)"
printf '%s\n' "$PINS" | awk '{print $2 "  " $1}' > "$DIR/SHA512SUMS"
while read -r f s; do
  [ "$(sc_sha512 "$DIR/$f")" = "$s" ] || sc_fail "final check: $f does not match its pin"
done <<< "$PINS"
echo "SCHOLARCHAIN_SPARK213_STAGED env=$ENV_NAME dir=$DIR files=$COUNT sha512sums=$DIR/SHA512SUMS"
