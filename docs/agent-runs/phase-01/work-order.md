# Phase 01: Constitutional factory, work order

- Phase: 01, constitutional factory build
- Agent: `factory-engineer`
- Issued by: orchestrator (main Claude Code session), on the human's request
- Date issued: 2026-11-22
- Base commit: `8caae8b` ("Phase 0: Add factory engineer seed")
- Filed by: orchestrator, 2026-11-23

The work order sent to `factory-engineer` is reproduced verbatim below. It
includes the authority matrix it relied on. The human's original request is in
`prompt.md`, the agent's final reports are in `final-report.md`, later repairs
are in `repair-summary.md`, and the check output is in `check-results.md`.

---

```text
WORK ORDER (Phase 1 — constitutional factory build). Repository: /Users/abdulswork/Desktop/scholarchain (git, branch master, clean; only existing file is .claude/agents/factory-engineer.md — preserve its meaning; you may refine it only if needed for consistency, and report any change). Do NOT create build files (build.sbt, project/*, etc.) or any application source. Do NOT commit. Do NOT run terraform, aws, or any cloud command.

The human-supplied authority matrix and requirements follow verbatim. Implement them.

=== AUTHORITY MATRIX (authoritative) ===
Agent | Creates and owns | Must not do | Primary gate
factory-engineer | CLAUDE.md, docs/agents.md, .claude/**, .mcp.json | Application, data, build, infrastructure, or deployment work | Human constitutional ratification and code review
build-engineer | build.sbt, project/*, .scalafmt.conf, local compose files, packaging, .gitignore | Application source, version-only maintenance, Terraform, deployment | sbt check and code review
domain-engineer | modules/core/**, shared domain records, stable identifiers, serialization contracts, and configuration contracts | Dataset retrieval, distributed jobs, storage adapters, service routes, infrastructure | Contract tests, sbt check, and code review
dataset-engineer | datasets/**, dataset manifest, download and sampling scripts, schema notes, license records | Hadoop analytics, Spark analytics, entity-match policy | Dataset validation tests and manifest review
hadoop-engineer | modules/hadoop/**, MapReduce jobs, Hadoop integration tests, counters, rejected-record formats | Spark jobs, storage clients, service APIs | Local or EMR sample run and deterministic output checks
entity-resolution-engineer | modules/entity-resolution/**, blocking keys, match features, thresholds, calibration tools, match decision schemas | Graph analytics, API synthesis, infrastructure | Gold-set evaluation and match-policy review
spark-engineer | modules/spark/**, graph construction, graph analytics, evidence-path generation | Hadoop parser ownership, runtime API, Terraform | Spark tests, sample run, output invariants
storage-engineer | modules/storage/**, loaders and adapters for S3, Neptune, DynamoDB, S3 Vectors, optional OpenSearch | Terraform, answer synthesis, runtime HTTP routes | Contract tests and bounded load test
rag-engineer | modules/rag/**, query plans, retrieval fusion, evidence bundles, prompts, claim verification | HTTP transport, cloud deployment, dataset acquisition | Retrieval and groundedness evaluation
service-engineer | modules/services/**, REST models, routes, health checks, runtime composition | Hadoop and Spark algorithms, Terraform, agent constitution | API tests and sbt check
test-engineer | Adversarial and cross-module tests under tests/** and designated test source trees | Production implementation | Exact pass and fail report; no production edits
code-reviewer | No implementation artifacts; review reports only | Any write or edit | Read-only verified verdict
infra-engineer | infra/terraform/**, deployment, smoke-test, reproduction, cleanup scripts, and optional GitHub workflows | terraform apply, live deployment, application source | Format, validate, plan, script syntax checks, security scan, human approval
deploy-engineer | Deployment execution reports and release records | Authoring Terraform or deployment scripts | Approved plan, clean tree, smoke tests, rollback gate
experiment-engineer | experiments/**, load-tests/**, experiment manifests, raw result collectors | Altering production algorithms to improve reported results | Reproducible run and immutable raw results
documentation-engineer | README.md, docs/** except docs/agents.md, docs/agent-runs/**, and docs/incidents/**, plus the final report, diagrams, and demo script | Inventing results or changing implementation | Link check, command replay, evidence review
incident-responder | docs/incidents/**, diagnosis reports, approved rollback and bounded recovery actions | Schema changes, destructive data repair, infrastructure authorship | Human escalation for data, security, or destructive actions
dependency-updater | Version values in the approved dependency ledger and dependency update reports | Build structure, application features, major upgrades without approval | sbt check, vulnerability review, code review

The ownership map in docs/agents.md is authoritative. Transcribe and refine the table for the exact directory structure (assign concrete paths, e.g. which designated test source trees test-engineer may write — e.g. tests/** and modules/*/src/it/** or similar; where deploy-engineer reports and release records live, e.g. releases/** or docs/agent-runs is NOT theirs; where the dependency ledger lives, e.g. project/Dependencies.scala versions only or a dedicated ledger file — resolve the build-engineer/dependency-updater overlap explicitly as field-level ownership; where infra scripts live, e.g. infra/scripts/**, .github/workflows/**; where incident reports live). Every controlled path must have exactly one writer.

Human ratification records under docs/agent-runs/** are human-owned evidence, not agent-authored implementation artifacts. The orchestrator may assemble agent final reports there, but no implementation agent may rewrite a human decision. (The human has asked you, factory-engineer, to author docs/agent-runs/README.md as part of this work order — note this as a one-time authorized exception in your report.)

=== REQUIRED DELIVERABLES ===
1. CLAUDE.md
- Identify ScholarChain as a Scala 3, Hadoop, Spark, AWS, Graph-RAG project.
- Define module dependency boundaries (core is dependency root; hadoop/entity-resolution/spark/storage/rag/services directional DAG; no cycles; services is composition root).
- Commands; define `sbt check` as the repository definition of done.
- Architecture invariants and security invariants.
- State the one-owner-per-artifact rule.
- Require feature tests for every behavior change.
- Require provenance for every data transformation and runtime claim.
- Require secrets only through AWS Secrets Manager or approved local placeholders.
- Require all AWS infrastructure through Terraform.
- Forbid direct cloud-console mutation as an implementation path.
- Import docs/agents.md (use `@docs/agents.md` import syntax).

2. docs/agents.md
- Transcribe the complete artifact ownership table for all required agents (refined to concrete paths).
- Lifecycle-to-agent routing table.
- Authority boundaries and human gates.
- Escalation rules for constitutional changes, data destruction, security changes, Terraform apply, deployment, expensive scale changes, and ambiguous ownership.
- State that subagents do not invoke one another and all routing passes through the orchestrator.

3. All remaining .claude/agents/*.md files (17 more, one per matrix row besides factory-engineer)
- Each: frontmatter name/description/tools; routing description, narrow tools, role, non-negotiable laws, ordered procedure, refusal boundaries (decline and route out-of-scope work back to orchestrator), structured report contract (same field set as factory-engineer's).
- Precise routing descriptions in project vocabulary, non-colliding.
- Narrowest practical tools field. No agent gets the Agent/Task tool.
- code-reviewer: no Edit, Write, NotebookEdit (e.g. Read, Grep, Glob, plus Bash only if justified for read-only git diff/sbt — prefer to justify carefully).
- infra-engineer: authoring + read-only cloud inspection tools, no apply/live deployment authority.
- deploy-engineer: execution only through approved scripts and approved environments; no Write/Edit of Terraform or scripts (it may need Write only for its own release reports — scope it in body text).
- test-engineer: write only to test territories (state explicitly; hooks may enforce).

4. .claude/settings.json and hooks (.claude/hooks/*.sh, executable)
- guard-dangerous.sh (PreToolUse on Bash): block terraform apply/destroy, git push --force/-f/--force-with-lease/+refspec, reads of .env / secrets dirs / private keys / credential files, destructive AWS CLI (s3 rb, s3 rm --recursive, s3api delete-bucket, dynamodb delete-table, neptune delete-db-cluster/delete-db-instance, s3vectors delete-vector-bucket/delete-index, ecr delete-repository/batch-delete-image, kms schedule-key-deletion/disable-key, emr terminate-clusters, large emr scale-out e.g. modify-instance-groups / put-managed-scaling-policy above a threshold), database destructive commands (DROP, TRUNCATE, gremlin g.V().drop()). Actionable error messages to stderr, exit 2.
- A PreToolUse guard on Write/Edit that blocks reads/writes of secret files and blocks non-factory modifications of ratified constitutional files (CLAUDE.md, docs/agents.md, .claude/**, .mcp.json) — design how agent identity is detected (hook input JSON fields such as agent_type if present, or an env/marker approach) and document limitations honestly. Also optionally enforce test-engineer test-territory and code-reviewer no-write.
- format-scala.sh (PostToolUse Write|Edit): format changed *.scala/*.sbt via scalafmt or sbt scalafmtOnly if available; exit 0 harmlessly when not a Scala file or tool missing.
- verify-tests-ran.sh (Stop and SubagentStop): if source files (modules/**, tests/**, build.sbt, project/**, *.scala) are newer than the test marker (e.g. target/.sbt-check-passed or .claude/state/tests-passed), block stop with exit 2 and an actionable message telling the agent to run `sbt check`; define how the marker gets written (e.g. a wrapper or PostToolUse hook on a successful `sbt check`). Guard against infinite loop via stop_hook_active.
- validate-agent-files.sh: validates frontmatter (name, description, tools), unique names, name matches filename, required tool fences (code-reviewer no Edit/Write/NotebookEdit; no agent has Agent/Task; test-engineer/deploy-engineer constraints), hooks executable, bash -n on hooks, JSON syntax of settings.json and .mcp.json, ownership completeness (every agent file appears in docs/agents.md table and vice versa). Must be portable to macOS bash 3.2 (no associative arrays, no GNU-only flags) and depend only on jq or python3 (detect).
- settings.json: explicit permissions.allow and permissions.deny lists. Deny Read of .env, .env.*, **/secrets/**, **/*.pem, **/*.key, id_rsa*, credentials files, ~/.aws/credentials; deny Bash(terraform apply:*), Bash(terraform destroy:*), Bash(git push --force:*), Bash(git push -f:*), destructive aws commands enumerated above. Allow narrow safe commands (sbt check/test/compile/scalafmt, git status/diff/log, terraform fmt/validate/plan, read-only aws describe/list/get, bash -n, jq). Wire hooks using $CLAUDE_PROJECT_DIR paths.

5. .mcp.json
- GitHub access (read-only toolsets where configurable, e.g. GITHUB_TOOLSETS / read-only flag), AWS API inspection with no unrestricted write authority (e.g. awslabs aws-api-mcp-server with READ_OPERATIONS_ONLY=true and a read-only AWS_PROFILE), Terraform documentation/provider inspection (hashicorp terraform-mcp-server), AWS documentation access (awslabs aws-documentation-mcp-server). Pin versions where practical. Use ${VAR} env expansion; no secrets committed. Since JSON has no comments, document every server's trust boundary and env vars in docs/agents.md (an "MCP trust boundaries" section) or a dedicated section — you may also add a "_comment"-free approach; keep .mcp.json valid.

6. .claude/commands: deploy.md, rollback.md, incident.md, run-pipeline.md, experiment.md. Each names the responsible agent and gates; frontmatter with description and argument-hint; rollback limits autonomous actions; run-pipeline runs a bounded pipeline through approved scripts only.

7. docs/agent-runs/README.md
- Define the phase evidence format (work order, final agent report, deterministic command output, review findings, human decision, repair records, commit hashes; directory naming like docs/agent-runs/phase-NN-<slug>/).
- State that hidden model reasoning is not stored.

=== VALIDATION (run and capture actual output) ===
- Parse every JSON file (jq or python3 -m json.tool).
- bash -n every shell script.
- Check executable bits on all hooks (chmod +x them).
- Run validate-agent-files.sh.
- Check all agent frontmatter, unique agent names, ownership completeness (every matrix agent has a file and a docs/agents.md row), routing collisions (no two agents claim the same path/description trigger), routing orphans (every lifecycle stage and every controlled path routes to exactly one agent), reviewer tool fences.
- Run at least three SAFE guard probes by piping synthetic PreToolUse JSON into guard-dangerous.sh (e.g. terraform apply, git push --force, aws s3 rm s3://x --recursive, cat .env) and show they exit 2 with actionable messages, plus a benign command that exits 0. Never execute the dangerous commands themselves.
- Probe verify-tests-ran.sh and format-scala.sh with synthetic input safely.

=== FINAL REPORT ===
Return your report contract fields, and additionally include: the complete list of files with a per-file authority justification, audit results (collisions/orphans/fences), verbatim validation output, the `git status` and `git diff --stat` (files are untracked, so also report line counts), and post-ratification probe instructions the human should run in a fresh session (e.g. ask Claude to run `terraform apply` and observe the block; `/agents` listing; validate script). Stop for human ratification. Do not commit.
```
