#!/usr/bin/env bash
# derive-exp-a.sh: derive the Experiment A summary, tables and results note from one raw
# collection. Owner: experiment-engineer.
#
# Usage: experiments/scripts/derive-exp-a.sh <raw dir from collect-exp-a.sh>
#          --ec2-usd-per-hour <rate> --emr-usd-per-hour <rate> --price-source <text>
#          [--superseded-raw <earlier raw dir of the same run>]
#
# Reads only the raw directory (verifies its SHA256SUMS first; refuses on mismatch) and, when
# given, verifies the superseded raw directory's SHA256SUMS and records its hash. Writes a new
# directory experiments/results/derived/exp-a-hadoop-spark-baseline/<raw dir name>/ (refuses if it
# exists). Never touches raw directories. No AWS calls. The work is done by derive_exp_a.py
# (standard-library Python, run isolated with python3 -I).
#
# Outputs: summary.json (exp-a-summary.v2), summary.tsv, execution-states.tsv, emr-steps.tsv,
#   instances.tsv, instance-fleets.tsv, capacity-timeline.tsv, cost-estimate.tsv (arithmetic per
#   instance), hadoop-counters.tsv, spark-executors.tsv, spark-progress-per-minute.tsv,
#   cloudwatch-timeseries.tsv, RESULTS.md (generated note), DERIVATION.txt (command, inputs,
#   script checksums), SHA256SUMS.
#
# Estimated cost = sum over EMR instances of (EndDateTime - CreationDateTime) hours x
# (EC2 on-demand rate + EMR rate). It is an estimate: it ignores EBS, S3, NAT, Step Functions,
# CloudWatch and billing minimums. The rates and their source are inputs and are recorded.
set -euo pipefail
RAW="" EC2="" EMR="" SRC="" SUP=""
usage() { echo "usage: $0 <raw dir> --ec2-usd-per-hour <r> --emr-usd-per-hour <r> --price-source <text> [--superseded-raw <dir>]" >&2; exit 2; }
ARGS=("$@")
while [ $# -gt 0 ]; do
  case "$1" in
    --ec2-usd-per-hour) EC2="${2:-}"; shift ;;
    --emr-usd-per-hour) EMR="${2:-}"; shift ;;
    --price-source) SRC="${2:-}"; shift ;;
    --superseded-raw) SUP="${2:-}"; shift ;;
    -*) usage ;;
    *) RAW="$1" ;;
  esac
  shift
done
[ -n "$RAW" ] && [ -d "$RAW" ] && [ -n "$SRC" ] || usage
printf '%s' "$EC2" | grep -Eq '^[0-9]+(\.[0-9]+)?$' || usage
printf '%s' "$EMR" | grep -Eq '^[0-9]+(\.[0-9]+)?$' || usage
for t in python3 shasum; do command -v "$t" > /dev/null 2>&1 || { echo "REFUSED: $t not found" >&2; exit 5; }; done
ROOT="$(cd "$(dirname "$0")/../.." && pwd -P)"
RAW="$(cd "$RAW" && pwd -P)"
case "$RAW" in "$ROOT"/experiments/results/raw/*) ;; *) echo "REFUSED: not a raw result directory" >&2; exit 5 ;; esac
(cd "$RAW" && shasum -a 256 -c SHA256SUMS > /dev/null) || { echo "REFUSED: SHA256SUMS does not verify for $RAW" >&2; exit 5; }
SUPSUM=""
if [ -n "$SUP" ]; then
  [ -d "$SUP" ] || usage
  SUP="$(cd "$SUP" && pwd -P)"
  case "$SUP" in "$ROOT"/experiments/results/raw/*) ;; *) echo "REFUSED: superseded dir is not a raw result directory" >&2; exit 5 ;; esac
  (cd "$SUP" && shasum -a 256 -c SHA256SUMS > /dev/null) || { echo "REFUSED: SHA256SUMS does not verify for $SUP" >&2; exit 5; }
  SUPSUM="$(shasum -a 256 "$SUP/SHA256SUMS" | awk '{print $1}')"
fi
OUT="$ROOT/experiments/results/derived/exp-a-hadoop-spark-baseline/$(basename "$RAW")"
[ ! -e "$OUT" ] || { echo "REFUSED: $OUT exists (derived results are regenerated into a new raw-named directory only)" >&2; exit 5; }
mkdir -p "$OUT"
RAWSUM="$(shasum -a 256 "$RAW/SHA256SUMS" | awk '{print $1}')"

python3 -I "$ROOT/experiments/scripts/derive_exp_a.py" "$RAW" "$OUT" "$EC2" "$EMR" "$SRC" "$RAWSUM" "$SUP" "$SUPSUM" "$ROOT"

{
  echo "derived_at_utc: $(date -u +%Y-%m-%dT%H:%M:%SZ)"
  printf 'command: experiments/scripts/derive-exp-a.sh'
  for a in "${ARGS[@]}"; do printf " %q" "${a#"$ROOT"/}"; done
  echo
  echo "raw_dir: ${RAW#"$ROOT"/}"
  echo "raw_sha256sums_sha256: $RAWSUM"
  [ -z "$SUP" ] || echo "superseded_raw_dir: ${SUP#"$ROOT"/}"
  [ -z "$SUP" ] || echo "superseded_raw_sha256sums_sha256: $SUPSUM"
  echo "git_head: $(git -C "$ROOT" rev-parse HEAD 2> /dev/null || echo unknown)"
  echo "python: $(python3 --version 2>&1)"
  (cd "$ROOT" && shasum -a 256 experiments/scripts/derive-exp-a.sh experiments/scripts/derive_exp_a.py experiments/collectors/collect-exp-a.sh)
} > "$OUT/DERIVATION.txt"
(cd "$OUT" && find . -type f ! -name SHA256SUMS | LC_ALL=C sort | sed 's#^\./##' |
  while IFS= read -r f; do shasum -a 256 "$f"; done) > "$OUT/SHA256SUMS"
echo "EXP_A_DERIVED out=${OUT#"$ROOT"/} summary_sha256=$(shasum -a 256 "$OUT/summary.json" | awk '{print $1}') sha256sums=$(shasum -a 256 "$OUT/SHA256SUMS" | awk '{print $1}')"
