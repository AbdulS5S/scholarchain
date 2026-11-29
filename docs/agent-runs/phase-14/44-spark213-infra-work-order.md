# 44 — Work order: Spark 2.13 on EMR (orchestrator to infra-engineer)

Date: 2026-11-28. Routed by the orchestrator after the human asked: "Go ahead with the Spark fix
you suggested. Check what you can on my Mac especially whether it can still read and save files
in S3. Keep it local and stop before running anything on AWS."

Background (orchestrator finding before routing): the Spark job jar is Scala 3 compiled against
Spark _2.13 and bundles scala-library 2.13.18; emr-7.9.0 ships Spark 3.5.5 on Scala 2.12.18, so
the SparkGraph step would fail with NoSuchMethodError. Sources: Amazon EMR release 7.9.0 and
the EMR 7.x application versions pages (docs.aws.amazon.com).

Ownership rows relied on (docs/agents.md): `infra-engineer` owns `infra/**`
(`infra/terraform/**`, `infra/scripts/**`); build changes route to `build-engineer`; IAM changes
are security changes that need human approval.

Final report: `45-spark213-infra-agent-report.md`. Review: `47`, `48`, `52`.

## Work order as sent

Work order from the orchestrator (human-approved scope). LOCAL ONLY: do not run terraform plan, terraform apply, any infra/scripts/{deploy,run-pipeline,cleanup,smoke-test,rollback}.sh, or any aws command that touches the account. Stop before anything runs on AWS. Do not commit.

### Problem (verified)
The Spark job jar is Scala 3 compiled against Spark 3.5 _2.13 (project/Dependencies.scala, CrossVersion.for3Use2_13); it bundles scala-library 2.13.18 and calls e.g. `Dataset.join(Dataset, scala/collection/immutable/Seq)` (checked with javap). EMR emr-7.9.0 (infra/terraform/stack/variables.tf:185) ships Spark 3.5.5 on Scala 2.12.18, so the SparkGraph step (infra/terraform/modules/workflow/main.tf ~line 295, `command-runner.jar spark-submit ...`) will fail with NoSuchMethodError. Hadoop step is fine; leave it alone.

### Approved fix
Run the Spark step with Apache's Scala 2.13 Spark distribution instead of EMR's Spark, on EMR's YARN. Constraints:
1. Cluster has no internet egress. Stage artifacts in the artifacts bucket under `emr/` (the EMR node role already has s3:GetObject on `${artifacts}/emr/*`, see modules/iam; do NOT change IAM — if you find you must, stop and report BLOCKED-ON human security approval).
2. Artifacts: `spark-3.5.x-bin-hadoop3-scala2.13.tgz` (pick a 3.5.x patch; prefer matching Versions.spark = 3.5.10 if Apache publishes it, else the closest and say so), plus `hadoop-aws` matching the Hadoop version bundled inside that Spark distribution and the exact `aws-java-sdk-bundle` version that hadoop-aws declares. Pin exact versions and SHA-512/SHA-256 checksums verified against Apache's / Maven Central's published checksums. A staging script (yours, under infra/scripts/) downloads them on the Mac into a git-ignored location (infra/plans/ is ignored) and verifies checksums; uploading to S3 must be a separate step that only runs as part of the approved deploy path (wire it into the existing deploy flow or document exactly where it goes; do not execute the upload).
3. Bootstrap action (modules/emr): copy the staged files from s3://<artifacts>/emr/spark-2.13/... with `aws s3 cp`, verify checksums, unpack to /opt/spark-2.13, put the hadoop-aws + sdk bundle jars in its jars/ dir. Fail the bootstrap on checksum mismatch. Version the S3 key (e.g. node-info-v2 or a new script) so the old one isn't silently overwritten.
4. SparkGraph step: `command-runner.jar` with `bash -c` or direct `/opt/spark-2.13/bin/spark-submit --master yarn --deploy-mode cluster`, with HADOOP_CONF_DIR=/etc/hadoop/conf so it uses EMR's YARN. Keep the existing pinned class and args.
5. S3 access: keep the `s3://` paths unchanged (run-pipeline.sh builds s3:// URIs, Hadoop step output is s3://). Map them to S3A via spark conf: `spark.hadoop.fs.s3.impl=org.apache.hadoop.fs.s3a.S3AFileSystem`, instance-profile credentials, and SSE-KMS with the data key (the EMR security configuration's EMRFS SSE-KMS does NOT apply to S3A, so set fs.s3a encryption algorithm/key explicitly from the existing KMS key variable — confirm the key ARN is already available to the workflow module; if adding a variable, that's fine within infra). Also consider fs.s3a endpoint region and that the S3 gateway endpoint is used. Note: check whether `ActionOnFailure`, cluster mode, and the run-manifest read (CollaborationJob reads Hadoop output and writes side files via Hadoop FileSystem API, modules/spark/.../Support.scala:102) all work through S3A.
6. Explain anything you cannot verify locally (YARN on EMR, IMDSv2 credentials, KMS) as UNVERIFIED in the report.

### Local verification (the human specifically wants proof it can read and save to S3)
Write a local verification script under infra/scripts/ (e.g. verify-spark213-local.sh) and run it:
- Uses the staged Spark 2.13 distribution + hadoop-aws + sdk bundle on the Mac (Java 17 is installed at /Library/Java/JavaVirtualMachines/temurin-17.jdk; Docker 29.9.3 is running).
- Starts a pinned-version MinIO container on localhost only (non-secret local placeholder credentials, e.g. local-placeholder-not-a-secret; never real AWS credentials; make sure no AWS env/profile leaks in — set AWS_* explicitly to placeholders inside the script). Tear it down on exit.
- Produces Hadoop-stage output locally (e.g. via the existing local pipeline `sbt hadoop/run` on committed samples in datasets/samples, or an existing local script — look for what exists, e.g. infra/scripts/check.sh or run-experiment.sh) and uploads it to a MinIO bucket.
- Builds the job jar (sbt packageJobs, or use infra/scripts/package.sh's build step) and runs `spark-submit --master local[2]` with the SAME spark confs as the EMR step (fs.s3.impl -> S3A), pointing fs.s3a.endpoint at MinIO with path-style access, using `s3://` input and output paths.
- Asserts: job exits 0, output tables and `_run-manifest.json` exist in MinIO, and the output matches (or is equivalent to) a run of the same job with local file paths — determinism check. Record the exact command output.
- Also confirm the stock EMR-style failure is real if cheap (optional): not required.
Run `bash -n` on every script you touch, `terraform fmt -check -recursive` and `terraform validate` for the affected envs/stack (validate without backend: `terraform init -backend=false` is fine if needed; no plan).

### Report back
- Exact list of files changed/added, with a short reason for each.
- The full `git diff` of tracked files plus contents of new files (the human wants to review).
- Exact output of the local verification run (pass/fail, key lines), and fmt/validate output.
- UNVERIFIED items and any BLOCKED-ON owners (e.g. build-engineer if a build change turns out necessary — do not edit build.sbt or modules/**).
