# Phase 12 work order 10: infra-engineer (re-run checks with Terraform installed)

Date: 2026-11-26. Routed by: orchestrator. Agent: `infra-engineer`. Human request: "Terraform is installed now. Run
the Phase 12 checks you can and save the results ... Tell me what's still needed for the AWS plan. Stop before
terraform apply."

Orchestrator pre-check: `terraform` = `/Users/abdulswork/.local/bin/terraform`, `Terraform v1.17.2 on darwin_arm64`.
`jq` = `/usr/bin/jq`. Still missing: tofu, tflint, tfsec, checkov, trivy, shellcheck, aws CLI, docker.

## Boundaries
Same as `00-infra-work-order.md`: write only `infra/**` (and `.github/workflows/**`). Never `terraform apply`,
`destroy`, `import`, `state` mutation, or any approved execution script. No tool installation. No AWS mutation.

## Do
1. `terraform fmt -check -recursive -diff infra/terraform`. If it fails, run `terraform fmt -recursive infra/terraform`,
   then re-run `-check` and record both.
2. For `infra/terraform/stack` and `infra/terraform/bootstrap`: `terraform init -backend=false -input=false`, then
   `terraform validate -no-color`. This downloads providers from the public registry; that is approved.
   Fix every validate error in the Terraform (wrong arguments, schema mismatches, references, S3 Vectors resources).
   Iterate until both validate cleanly, recording the first failing output and the final output.
3. Record the resolved AWS provider version from `.terraform.lock.hcl` (`terraform providers` / `terraform version`).
   Pin `versions.tf` to an exact or `~>` constraint matching it if justified, and confirm the `aws_s3vectors_*`
   resources exist in that version (validate passing is the evidence).
   Leave `.terraform.lock.hcl` in place (human commits it); make sure `.terraform/` dirs are not left anywhere other
   than ignored paths.
4. `bash -n` on every script again.
5. `terraform plan`: do NOT attempt unless a backend config and credentials already exist. They do not
   (`envs/dev/backend.hcl` absent, no aws CLI). Report exactly what is still needed for a real dev plan, step by step.
6. Optional if fast and low risk: reviewer MINOR items m-a and m-e from `07-rereview-findings.md` (resource_changes
   absent-as-empty after valid show; EXIT-trap temp cleanup). Skip anything else.

## Report
For each command: exact command, cwd, exit code, and full output (the orchestrator files it). List every file changed
and why. Final statement of what remains for: plan, shellcheck, security scan.
