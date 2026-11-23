# Phase 01: Original prompt

- Author: the human
- Given to: orchestrator (main Claude Code session), 2026-11-22
- Base commit: `8caae8b` ("Phase 0: Add factory engineer seed")
- Filed by: orchestrator, 2026-11-23

This is the human's original Phase 1 request, copied verbatim. The work order
the orchestrator wrote from it for `factory-engineer` is in `work-order.md`.

---

````text
Use the factory-engineer agent to create the complete ScholarChain agent system from the authority matrix in the course project specification.

Create:

1. CLAUDE.md
- Identify ScholarChain as a Scala 3, Hadoop, Spark, AWS, Graph-RAG project.
- Define module dependency boundaries.
- Define sbt check as the repository definition of done.
- State the one-owner-per-artifact rule.
- Require feature tests for every behavior change.
- Require provenance for every data transformation and runtime claim.
- Require secrets only through Secrets Manager or approved local placeholders.
- Require all AWS infrastructure through Terraform.
- Forbid direct cloud-console mutation as an implementation path.
- Import docs/agents.md.

2. docs/agents.md
- Transcribe the complete artifact ownership table for all required agents.
- Add a lifecycle-to-agent routing table.
- Add escalation rules for constitutional changes, data destruction, security changes, Terraform apply, deployment, expensive scale changes, and ambiguous ownership.
- State that subagents do not invoke one another and that all routing passes through the orchestrator.

3. All remaining .claude/agents/*.md files
- Use precise routing descriptions in the vocabulary of this project.
- Use the narrowest practical tools field.
- Give code-reviewer no Edit or Write tool.
- Give infra-engineer authoring and read-only cloud inspection tools but no apply or live deployment authority.
- Give deploy-engineer execution authority only through approved scripts and approved environments.
- Give test-engineer write access only to test territories.
- Require each agent to decline and route out-of-scope work.
- Include a structured report contract.

4. .claude/settings.json and hooks
- PostToolUse formatter for Scala writes.
- PreToolUse dangerous-command guard.
- Stop hook requiring current tests after source changes.
- Agent-file validation hook or script.
- Explicit allow and deny lists.
- Deny reads of secrets and .env files.
- Deny terraform apply and destroy.
- Deny force push.
- Deny destructive S3, DynamoDB, Neptune, S3 Vectors, ECR, KMS, and EMR commands.

5. .mcp.json
- GitHub access.
- AWS API inspection with no unrestricted write authority.
- Terraform documentation or provider inspection.
- AWS documentation access where available.
- Document every server's trust boundary and environment variables.

6. .claude/commands
- deploy, rollback, incident, run-pipeline, and experiment commands.
- Every command must name the responsible agent and gates.

7. docs/agent-runs/README.md
- Define the phase evidence format.
- State that hidden model reasoning is not stored.

Do not create build files or application source.

Validate every JSON file with a parser, every shell script with bash -n, all hook executable bits, all agent frontmatter, unique agent names, ownership completeness, routing collisions, routing orphans, and reviewer tool fences.

Present the complete diff, per-file authority justification, audit results, validation output, and post-ratification probe instructions. Stop for human ratification.Agent authority and ownership matrix
The following agent set is required. A team may split a role only when it can demonstrate non-overlapping artifact ownership and routing descriptions. A team may merge roles only with instructor approval and only when review independence is preserved.

Agent    Creates and owns    Must not do    Primary gate
factory-engineer    CLAUDE.md, docs/agents.md, .claude/**, .mcp.json    Application, data, build, infrastructure, or deployment work    Human constitutional ratification and code review
build-engineer    build.sbt, project/*, .scalafmt.conf, local compose files, packaging, .gitignore    Application source, version-only maintenance, Terraform, deployment    sbt check and code review
domain-engineer    modules/core/**, shared domain records, stable identifiers, serialization contracts, and configuration contracts    Dataset retrieval, distributed jobs, storage adapters, service routes, infrastructure    Contract tests, sbt check, and code review
dataset-engineer    datasets/**, dataset manifest, download and sampling scripts, schema notes, license records    Hadoop analytics, Spark analytics, entity-match policy    Dataset validation tests and manifest review
hadoop-engineer    modules/hadoop/**, MapReduce jobs, Hadoop integration tests, counters, rejected-record formats    Spark jobs, storage clients, service APIs    Local or EMR sample run and deterministic output checks
entity-resolution-engineer    modules/entity-resolution/**, blocking keys, match features, thresholds, calibration tools, match decision schemas    Graph analytics, API synthesis, infrastructure    Gold-set evaluation and match-policy review
spark-engineer    modules/spark/**, graph construction, graph analytics, evidence-path generation    Hadoop parser ownership, runtime API, Terraform    Spark tests, sample run, output invariants
storage-engineer    modules/storage/**, loaders and adapters for S3, Neptune, DynamoDB, S3 Vectors, optional OpenSearch    Terraform, answer synthesis, runtime HTTP routes    Contract tests and bounded load test
rag-engineer    modules/rag/**, query plans, retrieval fusion, evidence bundles, prompts, claim verification    HTTP transport, cloud deployment, dataset acquisition    Retrieval and groundedness evaluation
service-engineer    modules/services/**, REST models, routes, health checks, runtime composition    Hadoop and Spark algorithms, Terraform, agent constitution    API tests and sbt check
test-engineer    Adversarial and cross-module tests under tests/** and designated test source trees    Production implementation    Exact pass and fail report; no production edits
code-reviewer    No implementation artifacts; review reports only    Any write or edit    Read-only verified verdict
infra-engineer    infra/terraform/**, deployment, smoke-test, reproduction, cleanup scripts, and optional GitHub workflows    terraform apply, live deployment, application source    Format, validate, plan, script syntax checks, security scan, human approval
deploy-engineer    Deployment execution reports and release records    Authoring Terraform or deployment scripts    Approved plan, clean tree, smoke tests, rollback gate
experiment-engineer    experiments/**, load-tests/**, experiment manifests, raw result collectors    Altering production algorithms to improve reported results    Reproducible run and immutable raw results
documentation-engineer    README.md, docs/** except docs/agents.md, docs/agent-runs/**, and docs/incidents/**, plus the final report, diagrams, and demo script    Inventing results or changing implementation    Link check, command replay, evidence review
incident-responder    docs/incidents/**, diagnosis reports, approved rollback and bounded recovery actions    Schema changes, destructive data repair, infrastructure authorship    Human escalation for data, security, or destructive actions
dependency-updater    Version values in the approved dependency ledger and dependency update reports    Build structure, application features, major upgrades without approval    sbt check, vulnerability review, code review
The ownership map in docs/agents.md is authoritative. The table above must be transcribed and refined for the team's exact directory structure before any application generation starts.

Human ratification records under docs/agent-runs/** are human-owned evidence, not agent-authored implementation artifacts. The orchestrator may assemble agent final reports there, but no implementation agent may rewrite a human decision.

Required factory artifacts
The repository must contain the following control artifacts.

Artifact    Required content
CLAUDE.md    Project identity, module boundaries, commands, architecture invariants, security invariants, definition of done, and import of docs/agents.md
docs/agents.md    One-writer ownership map, lifecycle routing table, authority boundaries, escalation policy, and human gates
.claude/agents/*.md    Routing description, narrow tools, role, non-negotiable laws, ordered procedure, refusal boundaries, and report contract for each subagent
.claude/settings.json    Explicit allow and deny rules plus PreToolUse, PostToolUse, and Stop hooks
.claude/hooks/guard-dangerous.sh    Blocks destructive AWS, Terraform, Git, database, S3, Neptune, DynamoDB, and vector-index commands
.claude/hooks/format-scala.sh    Runs formatting after Scala writes and exits harmlessly when no Scala file changed
.claude/hooks/verify-tests-ran.sh    Prevents a source-changing agent from stopping until the repository test marker is newer than relevant source changes
.claude/hooks/validate-agent-files.sh    Validates frontmatter, required tool fences, unique names, executable hooks, and JSON syntax
.claude/commands/deploy.md    Routes deployment to deploy-engineer and states gates
.claude/commands/rollback.md    Routes rollback and limits autonomous actions
.claude/commands/incident.md    Routes diagnosis to incident-responder
.claude/commands/run-pipeline.md    Runs a bounded ScholarChain data pipeline through approved scripts
.claude/commands/experiment.md    Routes controlled experiments to experiment-engineer
.mcp.json    Read-only or least-privilege GitHub, AWS API, Terraform, and documentation tools
docs/agent-runs/    Phase prompts, final agent reports, human gate decisions, repair records, and commit hashes
The repository must not store model hidden reasoning. The phase record stores the work order, the agent's final report, deterministic command output, review findings, and human decision.

Required hook and permission behavior
At minimum, the deterministic floor must enforce the following:

Block terraform apply and terraform destroy from ordinary agent tool calls.
Block force pushes.
Block reads of .env, secret directories, private keys, and generated credential files.
Block destructive AWS CLI operations such as deleting buckets, tables, Neptune clusters, vector buckets, vector indexes, ECR repositories, or KMS keys.
Block recursive S3 deletion.
Block unreviewed EMR termination and large scale-out commands.
Block direct modification of already ratified agent constitutional files by non-factory agents.
Format Scala after edits.
Refuse agent completion after source changes when the test marker is stale.
Produce an actionable error message rather than a cryptic rejection.
A hook is not a suggestion. It is executable policy. The student demonstration must include at least three safe probes showing that the guard blocks prohibited commands without actually performing them.

Required MCP policy
MCP servers and external tools must be least privilege by default. Read-only access is preferred for discovery and inspection. Any write capability must be narrowly scoped, documented, and protected by an explicit phase gate.

Recommended MCP roles include:

GitHub repository browsing and issue or pull-request inspection.
AWS API read-only inspection.
Terraform provider and resource documentation.
AWS documentation lookup.
Agents should not receive direct unrestricted cloud-write tools. The intended write path is reviewed Terraform plus approved source-controlled deployment scripts. Cloud consoles must not become the undocumented side door where the real architecture lives.
````
