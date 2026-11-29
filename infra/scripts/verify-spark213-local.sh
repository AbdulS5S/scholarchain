#!/usr/bin/env bash
# verify-spark213-local.sh: local proof that the EMR SparkGraph setup (Apache Spark Scala 2.13
# distribution + hadoop-aws + AWS SDK bundle, s3:// mapped to S3A, SSE-KMS) runs the job jar
# and reads and writes s3:// paths. No AWS call, no AWS credentials: S3 is a MinIO container on
# 127.0.0.1 with non-secret placeholder credentials, and every AWS_* variable is forced to a
# placeholder (profiles, config and credential files, and instance metadata are disabled).
#
# Usage: infra/scripts/verify-spark213-local.sh local [--spark-jar <jar>] [--keep]
#
#   local        required; the only accepted environment (this script never targets dev/prod)
#   --spark-jar  use this job jar instead of building it (default: package.sh --allow-dirty
#                --skip-images into the work directory, which runs sbt packageJobs)
#   --keep       keep the unpacked distributions and downloaded outputs (several GB);
#                logs, manifests and summary.json are always kept
#
# Steps:
#   stage            stage-spark213.sh local (pinned files; downloads only if not staged)
#   render           terraform console on infra/terraform/modules/emr/spark213 (the module EMR
#                    uses; no providers, no state): the exact node-setup-v2 bootstrap and
#                    spark-submit properties, with a local bucket name and KMS key name
#   bootstrap        runs that bootstrap in amazonlinux:2023 (pinned digest) with a mock `aws`
#                    that serves the staged files as s3://<artifacts>/<s3_prefix>/ and a
#                    pass-through `sudo`; then a tampered copy must fail on the checksum
#   minio            MinIO (pinned digest) on 127.0.0.1 only, over TLS with a throwaway
#                    self-signed certificate (Spark trusts it through a truststore; the AWS SDK
#                    sends SSE-KMS only over HTTPS) and a throwaway KMS key
#   hadoop-stage     sbt hadoop/Test/runMain scholarchain.hadoop.EmrPipeline on datasets/samples
#                    (file: output), uploaded SSE-KMS to s3://<curated>/curated/hadoop/v1/run=<l>/
#   job-jar          package.sh (or --spark-jar), uploaded to s3://<artifacts>/jars/<sha>/
#   spark-s3         <bootstrap-installed SPARK_HOME>/bin/spark-submit --master local[2]
#                    --properties-file <bootstrap-written file> + local-only overrides, the EMR
#                    step's class and arguments, s3:// jar, input and output
#   spark-local      the same with file: input and output (reference run)
#   assert           both exit 0; _run-manifest.json, _stage-metrics.json, jsonl/ and every table
#                    exist in MinIO; manifests equal except .inputs; JSON Lines copies byte-equal;
#                    every Parquet table equal as a multiset of rows (Spark, read through S3A);
#                    S3A-written objects are SSE-KMS with the configured key
#
# Output: infra/plans/verify-spark213/<utc>-<sha12>/ (git-ignored): logs/*.log, summary.json.
# Requirements: docker, JDK 17 (JAVA_HOME or /Library/Java/JavaVirtualMachines/temurin-17.jdk),
#   sbt, terraform, jq, curl, openssl. The bootstrap container installs tar and gzip with dnf
#   (the container image has neither; EMR's AMI does).
# Exit: 0 every assertion passed; 1 a step or assertion failed; 2 usage.
set -euo pipefail
SC_SCRIPT_NAME="verify-spark213-local.sh"
# shellcheck source=infra/scripts/lib.sh
. "$(dirname "$0")/lib.sh"

case "${1:-}" in
  local) ;;
  -h | --help) sc_help ;;
  "") sc_usage "missing environment argument (only 'local' is accepted)" ;;
  *) sc_usage "unknown environment '$1': this script runs only against a local MinIO ('local')" ;;
esac
shift
SPARK_JAR_ARG="" KEEP=false
while [ $# -gt 0 ]; do
  case "$1" in
    --spark-jar) SPARK_JAR_ARG="${2:-}"; [ -n "$SPARK_JAR_ARG" ] || sc_usage "--spark-jar needs a path"; shift ;;
    --keep) KEEP=true ;;
    -h | --help) sc_help ;;
    *) sc_usage "unknown argument: $1" ;;
  esac
  shift
done

# Pinned images (multi-arch index digests). Chainguard publishes MinIO as :latest only, so the
# digest is the pin; the upstream minio/minio images are no longer published.
MINIO_IMAGE="cgr.dev/chainguard/minio@sha256:37919418497f2f8ac6ef5c18760fcd01d1c8f2d17d36723fae0cb2fae67d8093"
MC_IMAGE="cgr.dev/chainguard/minio-client@sha256:fb4aa7b83201397efcee6753428b18c680b8853ee5d9f2e6eb658bc2a1a113c4"
AL2023_IMAGE="amazonlinux:2023@sha256:edd3297df7d444ab9a7896b763d5305d4bab57d2fb3943e831c1713b97d32d9d"

# ---- AWS isolation: placeholders only; nothing can resolve real credentials or a profile.
# (AWS_CONFIG_FILE and AWS_SHARED_CREDENTIALS_FILE point at empty files in the work directory,
# set below; the SDK rejects /dev/null.)
for v in $(env | awk -F= '/^AWS_/ {print $1}'); do unset "$v"; done
export AWS_EC2_METADATA_DISABLED=true
export AWS_REGION=us-east-1 AWS_DEFAULT_REGION=us-east-1
export AWS_ACCESS_KEY_ID=scholarchain-local AWS_SECRET_ACCESS_KEY=local-placeholder-not-a-secret
LOCAL_USER="scholarchain-local"
LOCAL_PASSWORD="local-placeholder-not-a-secret"
LOCAL_KMS_KEY="scholarchain-local-key"
LOCAL_REGION="us-east-1"
ARTIFACTS_BUCKET="scholarchain-local-artifacts"
CURATED_BUCKET="scholarchain-local-curated"

if [ -z "${JAVA_HOME:-}" ] && [ -d /Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home ]; then
  export JAVA_HOME=/Library/Java/JavaVirtualMachines/temurin-17.jdk/Contents/Home
fi
[ -n "${JAVA_HOME:-}" ] || sc_fail "JAVA_HOME is not set and no Temurin 17 was found"
export PATH="$JAVA_HOME/bin:$PATH"
sc_require_tools docker sbt terraform jq curl openssl java keytool git awk
JAVA_MAJOR="$(java -version 2>&1 | awk -F'"' '/version/ {split($2, v, "."); print v[1]; exit}')"
[ "$JAVA_MAJOR" = 17 ] || sc_fail "Java 17 required (EMR 7 runs Java 17), found $JAVA_MAJOR"
docker info > /dev/null 2>&1 || sc_fail "docker is not running"

SHA="$(sc_git_sha)"
LABEL="verify-local-${SHA:0:12}"
WORK="$SC_OUT_ROOT/verify-spark213/$(date -u +%Y%m%dT%H%M%SZ)-${SHA:0:12}"
LOGS="$WORK/logs"
mkdir -p "$LOGS" "$WORK/aws-empty"
: > "$WORK/aws-empty/config.empty"
: > "$WORK/aws-empty/shared.empty"
export AWS_CONFIG_FILE="$WORK/aws-empty/config.empty" AWS_SHARED_CREDENTIALS_FILE="$WORK/aws-empty/shared.empty"
TLS="$WORK/tls"
RUN_ID="$$"
NET="scholarchain-verify-$RUN_ID"
MINIO="scholarchain-verify-minio-$RUN_ID"

echo "SCHOLARCHAIN_VERIFY_INTENT env=local work=$WORK label=$LABEL git_sha=$SHA (no AWS call; S3 = MinIO on 127.0.0.1)"
echo "SCHOLARCHAIN_VERIFY_INTENT will: stage pinned files, render modules/emr/spark213 with terraform console, run the bootstrap in $AL2023_IMAGE (mock aws) plus a tampered-checksum run, start $MINIO_IMAGE, run EmrPipeline on datasets/samples, build the job jar, run CollaborationJob with spark-submit local[2] on s3:// (MinIO) and on file:, compare"
echo "SCHOLARCHAIN_VERIFY_AWS_ENV names=$(env | awk -F= '/^AWS_/ {print $1}' | sort | tr '\n' ',') access_key_id=$AWS_ACCESS_KEY_ID (placeholder)"

teardown() {
  docker rm -f "$MINIO" > /dev/null 2>&1 || true
  docker network rm "$NET" > /dev/null 2>&1 || true
  rm -rf "$TLS" 2> /dev/null || true
  if [ "$KEEP" = false ]; then
    rm -rf "$WORK/opt" "$WORK/opt-tampered" "$WORK/fake-s3-tampered" "$WORK/s3-download" "$WORK/package" "$WORK/tf" 2> /dev/null || true
  fi
  echo "SCHOLARCHAIN_VERIFY_TEARDOWN minio=$MINIO network=$NET removed keep=$KEEP" >&2
}
on_exit() {
  local code=$?
  teardown
  (exit "$code")
  sc_on_exit
}
trap on_exit EXIT

# Runs a command with its output in logs/<name>.log (and the tail on failure).
logged() {
  local name="$1" rc=0
  shift
  "$@" > "$LOGS/$name.log" 2>&1 || rc=$?
  if [ "$rc" -ne 0 ]; then
    tail -n 40 "$LOGS/$name.log" >&2
    echo "SCHOLARCHAIN_VERIFY_STEP_FAILED name=$name exit=$rc log=$LOGS/$name.log" >&2
  fi
  return "$rc"
}

# ------------------------------------------------------------------------------------ stage
sc_step "stage"
logged stage "$(dirname "$0")/stage-spark213.sh" local
STAGE_DIR="$(sc_spark213_stage_dir)"
S3_PREFIX="$(sc_spark213_field .s3_prefix)"
INSTALL_DIR="$(sc_spark213_field .install_dir)"
grep '^SCHOLARCHAIN_SPARK213_\(CACHED\|VERIFIED\|STAGED\)' "$LOGS/stage.log"

# ----------------------------------------------------------------------------------- render
sc_step "render"
mkdir -p "$WORK/tf"
cat > "$WORK/tf/main.tf" << EOF
module "spark213" {
  source           = "$SC_REPO_ROOT/infra/terraform/modules/emr/spark213"
  artifacts_bucket = "$ARTIFACTS_BUCKET"
  region           = "$LOCAL_REGION"
  data_key_arn     = "$LOCAL_KMS_KEY"
}
EOF
render() {
  printf '%s\n' "base64encode($1)" |
    TF_DATA_DIR="$WORK/tf/.terraform" terraform -chdir="$WORK/tf" console -no-color |
    tr -d '"\r\n' | base64 -d
}
TF_DATA_DIR="$WORK/tf/.terraform" logged tf-init terraform -chdir="$WORK/tf" init -input=false -no-color -backend=false
[ "$(printf 'module.spark213.valid\n' | TF_DATA_DIR="$WORK/tf/.terraform" terraform -chdir="$WORK/tf" console -no-color)" = true ] ||
  sc_fail "modules/emr/spark213 reports artifacts.json invalid"
render module.spark213.bootstrap_content > "$WORK/bootstrap.sh"
bash -n "$WORK/bootstrap.sh"
PROPS_REL="$(printf 'module.spark213.properties_file\n' | TF_DATA_DIR="$WORK/tf/.terraform" terraform -chdir="$WORK/tf" console -no-color | tr -d '"')"
[ "$PROPS_REL" = "$INSTALL_DIR/conf/scholarchain-spark-defaults.conf" ] || sc_fail "unexpected properties path $PROPS_REL"
echo "SCHOLARCHAIN_VERIFY_RENDER bootstrap=$WORK/bootstrap.sh sha256=$(sc_sha256 "$WORK/bootstrap.sh") lines=$(wc -l < "$WORK/bootstrap.sh" | tr -d ' ')"

# -------------------------------------------------------------------------------- bootstrap
sc_step "bootstrap"
mkdir -p "$WORK/mock" "$WORK/opt" "$WORK/opt-tampered"
cat > "$WORK/mock/aws" << 'EOF'
#!/bin/bash
# Mock aws CLI for the local bootstrap test: only `s3 cp --region R [--only-show-errors] SRC DST`
# from s3://$EXPECT_PREFIX/ is accepted; files come from /fake-s3 (the staged directory).
set -euo pipefail
[ "${1:-} ${2:-}" = "s3 cp" ] || { echo "MOCK_AWS refused: $*" >&2; exit 64; }
shift 2
region="" src="" dst=""
while [ $# -gt 0 ]; do
  case "$1" in
    --region) region="$2"; shift ;;
    --only-show-errors) ;;
    s3://*) src="$1" ;;
    *) dst="$1" ;;
  esac
  shift
done
[ "$region" = "$EXPECT_REGION" ] || { echo "MOCK_AWS region '$region' != '$EXPECT_REGION'" >&2; exit 64; }
case "$src" in
  "$EXPECT_PREFIX"/*) ;;
  *) echo "MOCK_AWS source '$src' is outside $EXPECT_PREFIX/" >&2; exit 64 ;;
esac
cp "/fake-s3/${src#"$EXPECT_PREFIX"/}" "$dst"
echo "MOCK_AWS s3 cp $src -> $dst"
EOF
cat > "$WORK/mock/sudo" << 'EOF'
#!/bin/bash
exec "$@"
EOF
chmod 0755 "$WORK/mock/aws" "$WORK/mock/sudo"
run_bootstrap() { # <fake-s3 dir> <opt dir>
  docker run --rm -v "$1:/fake-s3:ro" -v "$2:/opt" -v "$WORK/mock:/mock:ro" \
    -v "$WORK/bootstrap.sh:/bootstrap.sh:ro" \
    -e EXPECT_REGION="$LOCAL_REGION" -e EXPECT_PREFIX="s3://$ARTIFACTS_BUCKET/$S3_PREFIX" \
    "$AL2023_IMAGE" bash -c 'dnf -q -y install tar gzip > /dev/null 2>&1 && PATH=/mock:$PATH bash /bootstrap.sh'
}
logged bootstrap run_bootstrap "$STAGE_DIR" "$WORK/opt"
grep -E '^(SCHOLARCHAIN_BOOTSTRAP|MOCK_AWS)' "$LOGS/bootstrap.log"
grep -q '^SCHOLARCHAIN_BOOTSTRAP done version=node-setup-v2$' "$LOGS/bootstrap.log" || sc_fail "bootstrap did not finish"
SPARK_HOME="$WORK/opt/${INSTALL_DIR#/opt/}"
PROPS="$SPARK_HOME/conf/scholarchain-spark-defaults.conf"
for f in bin/spark-submit jars/hadoop-aws-3.3.4.jar jars/aws-java-sdk-bundle-1.12.262.jar conf/scholarchain-spark-defaults.conf; do
  [ -e "$SPARK_HOME/$f" ] || sc_fail "bootstrap did not install $INSTALL_DIR/$f"
done
echo "SCHOLARCHAIN_VERIFY_BOOTSTRAP result=PASS spark_home=$SPARK_HOME properties_sha256=$(sc_sha256 "$PROPS")"

mkdir -p "$WORK/fake-s3-tampered"
PINS="$(sc_spark213_pins)"
while read -r f _; do
  cp -c "$STAGE_DIR/$f" "$WORK/fake-s3-tampered/$f" 2> /dev/null || cp "$STAGE_DIR/$f" "$WORK/fake-s3-tampered/$f"
done <<< "$PINS"
printf 'x' >> "$WORK/fake-s3-tampered/hadoop-aws-3.3.4.jar"
TAMPER_RC=0
run_bootstrap "$WORK/fake-s3-tampered" "$WORK/opt-tampered" > "$LOGS/bootstrap-tampered.log" 2>&1 || TAMPER_RC=$?
grep -E '^(SCHOLARCHAIN_BOOTSTRAP|.*FAILED)' "$LOGS/bootstrap-tampered.log" || true
[ "$TAMPER_RC" -ne 0 ] || sc_fail "bootstrap with a tampered hadoop-aws jar exited 0"
grep -q 'SCHOLARCHAIN_BOOTSTRAP_FAIL checksum mismatch' "$LOGS/bootstrap-tampered.log" || sc_fail "tampered bootstrap failed without the checksum marker"
[ ! -e "$WORK/opt-tampered/${INSTALL_DIR#/opt/}" ] || sc_fail "tampered bootstrap left $INSTALL_DIR behind"
echo "SCHOLARCHAIN_VERIFY_BOOTSTRAP_TAMPERED result=PASS exit=$TAMPER_RC (checksum mismatch detected, nothing installed)"

# ------------------------------------------------------------------------------------ minio
sc_step "minio"
# TLS like EMR (fs.s3a.connection.ssl.enabled stays true): the AWS SDK v1 sends SSE-KMS
# requests only over HTTPS. A throwaway self-signed certificate (1 day, 127.0.0.1 and the
# container name) and a matching Java truststore; both are deleted on every exit.
mkdir -p "$TLS"
logged tls-cert openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj "/CN=scholarchain-local-minio" \
  -addext "subjectAltName=IP:127.0.0.1,DNS:localhost,DNS:$MINIO" \
  -keyout "$TLS/private.key" -out "$TLS/public.crt"
chmod 0644 "$TLS/private.key" "$TLS/public.crt" # read by the container's non-root MinIO user
logged tls-truststore keytool -importcert -noprompt -alias scholarchain-local-minio -file "$TLS/public.crt" \
  -keystore "$TLS/truststore.p12" -storetype PKCS12 -storepass "$LOCAL_PASSWORD"
JAVA_TLS_OPTS="-Djavax.net.ssl.trustStore=$TLS/truststore.p12 -Djavax.net.ssl.trustStoreType=PKCS12 -Djavax.net.ssl.trustStorePassword=$LOCAL_PASSWORD"
docker network create "$NET" > /dev/null
docker run -d --name "$MINIO" --network "$NET" -p 127.0.0.1::9000 -v "$TLS:/certs:ro" \
  -e MINIO_ROOT_USER="$LOCAL_USER" -e MINIO_ROOT_PASSWORD="$LOCAL_PASSWORD" \
  -e MINIO_KMS_SECRET_KEY="$LOCAL_KMS_KEY:$(openssl rand -base64 32)" \
  "$MINIO_IMAGE" server --certs-dir /certs /data > /dev/null
PORT="$(docker port "$MINIO" 9000/tcp | awk -F: 'NR == 1 {print $NF}')"
ENDPOINT="https://127.0.0.1:$PORT"
for _ in $(seq 1 60); do
  curl -fsS --cacert "$TLS/public.crt" "$ENDPOINT/minio/health/live" > /dev/null 2>&1 && break
  sleep 1
done
curl -fsS --cacert "$TLS/public.crt" "$ENDPOINT/minio/health/live" > /dev/null || sc_fail "MinIO did not become healthy at $ENDPOINT"
echo "SCHOLARCHAIN_VERIFY_MINIO endpoint=$ENDPOINT image=$MINIO_IMAGE version=$(docker exec "$MINIO" minio --version 2>/dev/null | awk 'NR == 1 {print $3}')"
mc() { # mc against MinIO inside the private network; extra -v mounts come first. The test
  # harness client skips certificate verification (--insecure); Spark verifies it.
  local mounts=()
  while [ "${1:-}" = "-v" ]; do mounts+=("-v" "$2"); shift 2; done
  docker run --rm --network "$NET" "${mounts[@]+"${mounts[@]}"}" -e MC_CONFIG_DIR=/tmp/.mc \
    -e "MC_HOST_local=https://$LOCAL_USER:$LOCAL_PASSWORD@$MINIO:9000" "$MC_IMAGE" --insecure "$@"
}
logged mc-mb mc mb "local/$ARTIFACTS_BUCKET" "local/$CURATED_BUCKET"

# ----------------------------------------------------------------------------- hadoop-stage
sc_step "hadoop-stage"
HADOOP_RAW="$WORK/hadoop-out"
# shellcheck disable=SC2016 # expanded by the inner bash from its positional arguments
logged hadoop-stage bash -c 'cd "$1" && sbt -batch -no-colors "hadoop/Test/runMain scholarchain.hadoop.EmrPipeline --input file:$1/datasets/samples --out file:$2 --run-label $3"' \
  _ "$SC_REPO_ROOT" "$HADOOP_RAW" "$LABEL"
[ -f "$HADOOP_RAW/_emr-run.json" ] || sc_fail "EmrPipeline wrote no _emr-run.json"
# The input both Spark runs read: the Hadoop output without the local file system's .crc
# side files (EMR's S3 output has none).
HADOOP_IN="$WORK/hadoop-in"
mkdir -p "$HADOOP_IN"
(cd "$HADOOP_RAW" && find . -type f ! -name '.*.crc' -print) | while read -r f; do
  mkdir -p "$HADOOP_IN/$(dirname "$f")"
  cp "$HADOOP_RAW/$f" "$HADOOP_IN/$f"
done
S3_HADOOP_OUT="s3://$CURATED_BUCKET/curated/hadoop/v1/run=$LABEL/"
logged upload-hadoop mc -v "$HADOOP_IN:/in:ro" cp --recursive --enc-kms "local/$CURATED_BUCKET/=$LOCAL_KMS_KEY" /in/ "local/$CURATED_BUCKET/curated/hadoop/v1/run=$LABEL/"
echo "SCHOLARCHAIN_VERIFY_HADOOP_STAGE files=$(find "$HADOOP_IN" -type f | wc -l | tr -d ' ') uploaded_to=$S3_HADOOP_OUT hadoop_run_id=$(jq -r '.runId // .recorded.runId // "see _emr-run.json"' "$HADOOP_IN/_emr-run.json" 2> /dev/null || echo unknown)"

# ---------------------------------------------------------------------------------- job-jar
sc_step "job-jar"
if [ -n "$SPARK_JAR_ARG" ]; then
  [ -f "$SPARK_JAR_ARG" ] || sc_usage "--spark-jar not found: $SPARK_JAR_ARG"
  JOB_JAR="$SPARK_JAR_ARG"
else
  logged package "$(dirname "$0")/package.sh" --allow-dirty --skip-images --out-dir "$WORK/package"
  JOB_JAR="$WORK/package/scholarchain-spark-job.jar"
fi
S3_JAR="s3://$ARTIFACTS_BUCKET/jars/$SHA/scholarchain-spark-job.jar"
logged upload-jar mc -v "$JOB_JAR:/in/scholarchain-spark-job.jar:ro" cp --enc-kms "local/$ARTIFACTS_BUCKET/=$LOCAL_KMS_KEY" /in/scholarchain-spark-job.jar "local/$ARTIFACTS_BUCKET/jars/$SHA/scholarchain-spark-job.jar"
echo "SCHOLARCHAIN_VERIFY_JOB_JAR local=$JOB_JAR sha256=$(sc_sha256 "$JOB_JAR") s3=$S3_JAR"

# ------------------------------------------------------------------------------------ spark
# The class the state machine pins: the spark_main_class default in the stack (no env overrides it).
SPARK_CLASS="$(awk '/^variable "spark_main_class"/ {f = 1} f && /default/ {gsub(/[" ]/, "", $0); sub(/^default=/, "", $0); print; exit}' "$SC_TF_DIR/variables.tf")"
[ "$SPARK_CLASS" = "scholarchain.spark.CollaborationJob" ] || sc_fail "unexpected spark_main_class default '$SPARK_CLASS' in $SC_TF_DIR/variables.tf"
# Local-only overrides of the bootstrap-written properties (everything else is identical).
LOCAL_CONF=(
  --conf "spark.hadoop.fs.s3a.endpoint=$ENDPOINT"
  --conf "spark.hadoop.fs.s3a.path.style.access=true"
  --conf "spark.hadoop.fs.s3a.aws.credentials.provider=org.apache.hadoop.fs.s3a.SimpleAWSCredentialsProvider"
  --conf "spark.hadoop.fs.s3a.access.key=$LOCAL_USER"
  --conf "spark.hadoop.fs.s3a.secret.key=$LOCAL_PASSWORD"
  --conf "spark.ui.enabled=false"
  --conf "spark.driver.bindAddress=127.0.0.1"
  --conf "spark.driver.host=127.0.0.1"
)
mkdir -p "$WORK/hadoop-conf-empty"
spark_env() {
  env HADOOP_CONF_DIR="$WORK/hadoop-conf-empty" YARN_CONF_DIR="$WORK/hadoop-conf-empty" \
    SPARK_HOME="$SPARK_HOME" SPARK_CONF_DIR="$SPARK_HOME/conf" SPARK_LOCAL_IP=127.0.0.1 "$@"
}
submit() { # <jar> <hadoop in> <out>; the EMR step's arguments after the class
  spark_env "$SPARK_HOME/bin/spark-submit" --master 'local[2]' --properties-file "$PROPS" \
    --driver-java-options "$JAVA_TLS_OPTS" "${LOCAL_CONF[@]}" --class "$SPARK_CLASS" "$1" --hadoop "$2" --out "$3" --run-label "$LABEL"
}
echo "SCHOLARCHAIN_VERIFY_SPARK_CONF properties=$PROPS local_overrides=$(printf '%s ' "${LOCAL_CONF[@]}" | sed "s/$LOCAL_PASSWORD/<placeholder>/") driver_java_options=<truststore for the local MinIO certificate>"

sc_step "spark-s3"
S3_SPARK_OUT="s3://$CURATED_BUCKET/graph/spark/v1/run=$LABEL/"
logged spark-s3 submit "$S3_JAR" "$S3_HADOOP_OUT" "$S3_SPARK_OUT"
grep -E '^runId=|^runLabel=' "$LOGS/spark-s3.log"
echo "SCHOLARCHAIN_VERIFY_SPARK_S3 result=exit-0 jar=$S3_JAR hadoop=$S3_HADOOP_OUT out=$S3_SPARK_OUT"

sc_step "spark-local"
REF_OUT="file:$WORK/spark-local-out/"
logged spark-local submit "$JOB_JAR" "file:$HADOOP_IN/" "$REF_OUT"
grep -E '^runId=|^runLabel=' "$LOGS/spark-local.log"
echo "SCHOLARCHAIN_VERIFY_SPARK_LOCAL result=exit-0 out=$REF_OUT"

# ----------------------------------------------------------------------------------- assert
sc_step "assert"
REF_DIR="$WORK/spark-local-out"
logged mc-ls mc ls --recursive "local/$CURATED_BUCKET/graph/spark/v1/run=$LABEL/"
TABLES="$(find "$REF_DIR" -mindepth 1 -maxdepth 1 -type d ! -name '_*' ! -name 'jsonl' -exec basename {} \; | LC_ALL=C sort | tr '\n' ',' | sed 's/,$//')"
[ -n "$TABLES" ] || sc_fail "reference run wrote no tables"
MISSING=0
for key in _run-manifest.json _stage-metrics.json; do
  grep -q " $key\$" "$LOGS/mc-ls.log" || { echo "SCHOLARCHAIN_VERIFY_MISSING s3 $key" >&2; MISSING=$((MISSING + 1)); }
done
for t in ${TABLES//,/ }; do
  grep -q " $t/_SUCCESS\$" "$LOGS/mc-ls.log" || { echo "SCHOLARCHAIN_VERIFY_MISSING s3 $t/_SUCCESS" >&2; MISSING=$((MISSING + 1)); }
  grep -q " $t/_schema.json\$" "$LOGS/mc-ls.log" || { echo "SCHOLARCHAIN_VERIFY_MISSING s3 $t/_schema.json" >&2; MISSING=$((MISSING + 1)); }
done
for f in "$REF_DIR"/jsonl/*.jsonl; do
  grep -q " jsonl/$(basename "$f")\$" "$LOGS/mc-ls.log" || { echo "SCHOLARCHAIN_VERIFY_MISSING s3 jsonl/$(basename "$f")" >&2; MISSING=$((MISSING + 1)); }
done
S3_OBJECTS="$(grep -c . "$LOGS/mc-ls.log" || true)"
[ "$MISSING" -eq 0 ] || sc_fail "$MISSING expected objects missing in MinIO (see $LOGS/mc-ls.log)"
echo "SCHOLARCHAIN_VERIFY_S3_OBJECTS result=PASS objects=$S3_OBJECTS tables=$(echo "$TABLES" | tr ',' '\n' | grep -c .) manifest=_run-manifest.json"

mkdir -p "$WORK/s3-download"
logged mc-get mc -v "$WORK/s3-download:/out" cp --recursive "local/$CURATED_BUCKET/graph/spark/v1/run=$LABEL/" /out/
DL="$WORK/s3-download"
[ -f "$DL/_run-manifest.json" ] || DL="$(dirname "$(find "$WORK/s3-download" -name _run-manifest.json | head -n 1)")"
[ -f "$DL/_run-manifest.json" ] || sc_fail "downloaded output has no _run-manifest.json"
cp "$DL/_run-manifest.json" "$WORK/run-manifest.s3.json"
cp "$REF_DIR/_run-manifest.json" "$WORK/run-manifest.local.json"
RUNID_S3="$(jq -r '.provenanceColumns.runId' "$DL/_run-manifest.json")"
RUNID_LOCAL="$(jq -r '.provenanceColumns.runId' "$REF_DIR/_run-manifest.json")"
[ "$RUNID_S3" = "$RUNID_LOCAL" ] || sc_fail "runId differs: s3 $RUNID_S3, local $RUNID_LOCAL"
if ! diff <(jq -S 'del(.inputs)' "$DL/_run-manifest.json") <(jq -S 'del(.inputs)' "$REF_DIR/_run-manifest.json") > "$LOGS/manifest-diff.log"; then
  cat "$LOGS/manifest-diff.log" >&2
  sc_fail "_run-manifest.json differs beyond .inputs (see $LOGS/manifest-diff.log)"
fi
jq -c '.inputs' "$DL/_run-manifest.json" | sed 's/^/SCHOLARCHAIN_VERIFY_MANIFEST_INPUTS s3 /'
jq -c '.inputs' "$REF_DIR/_run-manifest.json" | sed 's/^/SCHOLARCHAIN_VERIFY_MANIFEST_INPUTS local /'
echo "SCHOLARCHAIN_VERIFY_MANIFEST result=PASS runId=$RUNID_S3 counts=$(jq '.counts | length' "$REF_DIR/_run-manifest.json") (equal except .inputs, which name the paths)"

JSONL_N=0
for f in "$REF_DIR"/jsonl/*.jsonl; do
  a="$(sc_sha256 "$f")" b="$(sc_sha256 "$DL/jsonl/$(basename "$f")")"
  [ "$a" = "$b" ] || sc_fail "jsonl/$(basename "$f") differs: local $a, s3 $b"
  JSONL_N=$((JSONL_N + 1))
done
echo "SCHOLARCHAIN_VERIFY_JSONL result=PASS files=$JSONL_N byte_equal=true"

cat > "$WORK/compare.scala" << 'EOF'
// Fed to spark-shell on stdin (the Scala 2.13 REPL ignores -i here). Markers start a new line
// because the REPL may print output on the prompt line.
// Every Parquet table of the s3:// run (read through S3A from MinIO) against the file: run, as
// multisets of rows (to_json of all columns, sorted names, so map columns compare too).
import org.apache.spark.sql.functions._
import org.apache.spark.sql.types.{DataType, StructType}
val s3Root = sys.env("SC_S3_OUT").stripSuffix("/")
val refRoot = sys.env("SC_REF_DIR").stripSuffix("/")
val tables = sys.env("SC_TABLES").split(",").filter(_.nonEmpty)
var bad = 0
tables.foreach { t =>
  val schemaText = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(s"$refRoot/$t/_schema.json")), "UTF-8")
  val schema = DataType.fromJson(schemaText).asInstanceOf[StructType]
  val a = spark.read.schema(schema).parquet(s"$s3Root/$t")
  val b = spark.read.schema(schema).parquet(s"file:$refRoot/$t")
  val cols = schema.fieldNames.sorted.map(col)
  val ja = a.select(to_json(struct(cols: _*)).as("j"))
  val jb = b.select(to_json(struct(cols: _*)).as("j"))
  val (ca, cb) = (ja.count(), jb.count())
  val d1 = ja.exceptAll(jb).count()
  val d2 = jb.exceptAll(ja).count()
  val ok = ca == cb && d1 == 0 && d2 == 0
  if (!ok) bad += 1
  println(s"\nSCHOLARCHAIN_VERIFY_TABLE table=$t rows_s3=$ca rows_local=$cb s3_minus_local=$d1 local_minus_s3=$d2 equal=$ok")
}
println(s"\nSCHOLARCHAIN_VERIFY_TABLES compared=${tables.length} mismatched=$bad")
System.exit(if (bad == 0) 0 else 1)
EOF
logged compare env SC_S3_OUT="$S3_SPARK_OUT" SC_REF_DIR="$REF_DIR" SC_TABLES="$TABLES" \
  HADOOP_CONF_DIR="$WORK/hadoop-conf-empty" SPARK_HOME="$SPARK_HOME" SPARK_CONF_DIR="$SPARK_HOME/conf" SPARK_LOCAL_IP=127.0.0.1 \
  "$SPARK_HOME/bin/spark-shell" --master 'local[2]' --properties-file "$PROPS" \
  --driver-java-options "$JAVA_TLS_OPTS" "${LOCAL_CONF[@]}" < "$WORK/compare.scala"
grep '^SCHOLARCHAIN_VERIFY_TABLE' "$LOGS/compare.log"
grep -q '^SCHOLARCHAIN_VERIFY_TABLES compared=[0-9]* mismatched=0$' "$LOGS/compare.log" || sc_fail "Parquet tables differ (see $LOGS/compare.log)"

# SSE-KMS on objects written by S3A (not by mc): the manifest and one Parquet part file.
PART_KEY="$(awk '/part-.*\.parquet$/ {print $NF; exit}' "$LOGS/mc-ls.log")"
SSE_OK=0
for k in _run-manifest.json "$PART_KEY"; do
  logged "mc-stat-$(basename "$k")" mc stat --json "local/$CURATED_BUCKET/graph/spark/v1/run=$LABEL/$k"
  ENC="$(jq -r '[.. | objects | to_entries[] | select(.key | ascii_downcase == "x-amz-server-side-encryption") | .value] | first // "none"' "$LOGS/mc-stat-$(basename "$k").log")"
  KEYID="$(jq -r '[.. | objects | to_entries[] | select(.key | ascii_downcase == "x-amz-server-side-encryption-aws-kms-key-id") | .value] | first // "none"' "$LOGS/mc-stat-$(basename "$k").log")"
  echo "SCHOLARCHAIN_VERIFY_SSE object=$k sse=$ENC kms_key=$KEYID"
  if [ "$ENC" = "aws:kms" ]; then
    case "$KEYID" in
      "$LOCAL_KMS_KEY" | *"/$LOCAL_KMS_KEY" | *":$LOCAL_KMS_KEY") SSE_OK=$((SSE_OK + 1)) ;;
    esac
  fi
done
[ "$SSE_OK" -eq 2 ] || sc_fail "S3A-written objects are not SSE-KMS with $LOCAL_KMS_KEY"

jq -n --arg sha "$SHA" --arg label "$LABEL" --arg runid "$RUNID_S3" --arg tables "$TABLES" \
  --arg s3out "$S3_SPARK_OUT" --arg ref "$REF_OUT" --arg props "$(sc_sha256 "$PROPS")" \
  --arg boot "$(sc_sha256 "$WORK/bootstrap.sh")" --arg jar "$(sc_sha256 "$JOB_JAR")" \
  --argjson objects "$S3_OBJECTS" --argjson jsonl "$JSONL_N" --arg minio "$MINIO_IMAGE" \
  '{schema: "verify-spark213-local.v1", git_sha: $sha, run_label: $label, result: "PASS",
    run_id: $runid, tables: ($tables | split(",")), s3_out: $s3out, local_out: $ref,
    s3_objects: $objects, jsonl_files_byte_equal: $jsonl, bootstrap_sha256: $boot,
    properties_sha256: $props, job_jar_sha256: $jar, minio_image: $minio,
    checks: ["bootstrap installs", "tampered checksum fails", "spark s3 exit 0", "spark file exit 0",
             "objects present", "manifest equal except inputs", "jsonl byte-equal",
             "parquet tables equal", "sse-kms on s3a writes"]}' > "$WORK/summary.json"
echo "SCHOLARCHAIN_VERIFY_RESULT result=PASS summary=$WORK/summary.json"
