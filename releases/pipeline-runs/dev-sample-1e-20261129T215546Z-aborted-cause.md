# Addendum: cause of the dev sample-1e abort

- Owner: deploy-engineer
- References (unchanged originals):
  - releases/pipeline-runs/dev-sample-1e-20261129T215546Z-aborted.md
  - releases/pipeline-runs/dev-sample-1e-20261129T215546Z-aborted.log
  - releases/pipeline-runs/sample-1e-142e9559c190.json
- Execution: arn:aws:states:us-east-1:188382149954:execution:scholarchain-dev-pipeline:sample-1e-142e9559c190
- Commit: 142e9559c190ec53135a82953154bf26c867f466
- Source of these facts: the orchestrator's read-only AWS inspection (22:40 to 22:45Z), passed to deploy-engineer in the follow-up work order. deploy-engineer made no AWS calls to check them.

## Who aborted
The human aborted it in their own terminal at 22:42:29Z, after the orchestrator reported the run stuck. The human ran stop-execution, then terminate-clusters. Final execution status: ABORTED. The earlier report said only that the abort came from outside the agent; this addendum supplies the source.

## EMR cluster
- Cluster id: j-02555641ZXUBT491FW1S (name scholarchain-dev-pipeline-sample-1e-142e9559c190). The original run record has `emr_cluster_id=unknown`; this is the cluster id.
- State: STARTING, "Provisioning Amazon EC2 capacity", from creation (about 21:56Z) until it ended TERMINATED, "Terminated by user request".
- Instance fleets: primary PROVISIONING 0/1; core PROVISIONING.
- NormalizedInstanceHours: 0.
- EC2: 10 or more m5.xlarge instances, each TERMINATED with "Amazon EMR couldn't start the instance because the KMS key is invalid."
- No step ran, so the Hadoop and Spark output prefixes for run=sample-1e-142e9559c190 received no output.

## Still running and billed after the abort
0 active EMR clusters and 0 running EC2 instances, per the orchestrator's check.

## Likely cause (UNVERIFIED)
The EMR service role's inline policy `pass-node-role-and-ebs-key`, statement `EbsEncryptionGrants`, makes DescribeKey, GenerateDataKeyWithoutPlaintext, Decrypt, and ReEncrypt* conditional on `kms:GrantIsForAWSResource=true`. That condition key exists only on CreateGrant requests, so EMR is denied use of the EBS data key: alias/scholarchain-dev-data, key 2297c2a9-bddb-4b90-bdf9-c3e0f33ac342, used by security configuration scholarchain-dev-emr (LocalDiskEncryption).

This stays UNVERIFIED until infra-engineer's fix is deployed and a later run gets past EC2 provisioning.

## Actions not taken
No retry, no AWS calls, no loader, no secrets access, no commit.
