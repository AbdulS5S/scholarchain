# Phase 14 repair 01: infra-engineer (review 18 MINOR, API graph window) — summary of verbatim report

STATUS: COMPLETE. Work order: the orchestrator's repair prompt (window finding in `18-review-findings.md`).

Changes:
- `infra/terraform/stack/variables.tf`: `graph_window_start_year` (default 1900) and `graph_window_end_year`
  (default 2100), integer 1000–9999, validation start <= end.
- `infra/terraform/stack/main.tf`: api-only env `SCHOLARCHAIN_GRAPH_WINDOW_START_YEAR` / `_END_YEAR`
  (names confirmed from core `ConfigLoader.envKey`; core default 2000/2024; Spark `--start/--end` default 1900/2100
  at `CollaborationJob.scala:990-991`; pipeline passes neither).
- `infra/scripts/README.md`: documents the two variables.

Gates: `terraform fmt -check -recursive infra` exit 0; stack and bootstrap `init -backend=false` + `validate`
"Success! The configuration is valid." (TF_DATA_DIR under /tmp; one init ran once against the existing ignored
`stack/.terraform`, lock file unchanged). No scanner installed. No sbt, plan, apply, or AWS call.
Risk: the default answer window is the full 1900–2100 span (product choice for the human).
