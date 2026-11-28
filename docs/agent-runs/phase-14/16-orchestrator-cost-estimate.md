# Phase 14 record 16: dev cost estimate and EMR runtime facts (orchestrator)

Date: 2026-11-27. Inputs: infra report 15a (source-derived inventory and sizing; NOT plan output). Prices: us-east-1,
on-demand, 730 h/month, from public web pages found by web search on 2026-11-27. These are ESTIMATES, not a bill and
not plan output. Rows marked UNVERIFIED rest on third-party pages only or were not found.

## EMR runtime facts
| Fact | Source |
|---|---|
| emr-7.9.0 ships Spark 3.5.5-amzn-0 | https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-790-release.html, https://docs.aws.amazon.com/emr/latest/ReleaseGuide/Spark-release-history.html |
| EMR 7.x Spark 3.5.x is Scala 2.12; emr-spark-8.0.0 is Spark 4.0.2 and all Spark 4.x builds use Scala 2.13; JARs built for 2.12 must be recompiled | https://docs.aws.amazon.com/emr/latest/ReleaseGuide/emr-spark800-release.html |
| Spark job jar needs Spark for Scala 2.13 (Scala 3.3.9 against spark-sql_2.13, Spark 3.5.10 Provided) | build-engineer report 13 |

Conclusion: the Spark step cannot run on emr-7.9.0 as built. Human decision required (options in the summary).

## Unit prices
| Item | Price | Source | Status |
|---|---|---|---|
| Neptune Serverless (Standard) | $0.1608 per NCU-hour | usage.ai, c3x.dev, everydev.ai (older pages show $0.1098) | UNVERIFIED (no AWS page retrieved) |
| NAT gateway | $0.045/h + $0.045/GB | https://aws.amazon.com/vpc/pricing/, https://aws.amazon.com/network-firewall/pricing/ | AWS |
| Public IPv4 (NAT EIP) | $0.005/h | https://aws.amazon.com/blogs/aws/new-aws-public-ipv4-address-charge-public-ip-insights/ | AWS |
| ALB | $0.0225/h + $0.008 per LCU-hour | https://aws.amazon.com/elasticloadbalancing/pricing/ (hourly); LCU from third-party pages | hourly AWS; LCU UNVERIFIED |
| Fargate Linux x86 | $0.04048 per vCPU-h, $0.004445 per GB-h | vantage.sh, fortem.dev, factualminds.com | UNVERIFIED |
| EMR m5.xlarge | $0.192/h EC2 + $0.048/h EMR | onehouse.ai, cloudburn.io, devzero.io | UNVERIFIED |
| KMS customer key | $1 per key-month | https://aws.amazon.com/kms/pricing/ | AWS |
| Secrets Manager | $0.40 per secret-month | https://aws.amazon.com/secrets-manager/pricing/ | AWS |
| Route 53 hosted zone (Cloud Map private DNS) | $0.50 per month | https://aws.amazon.com/route53/pricing/ | AWS |
| CloudWatch alarm / dashboard | $0.10 per alarm-month / $3 per dashboard-month | not found | UNVERIFIED |

## Monthly estimate, dev defaults
| Always-on item | Calculation | USD/month |
|---|---|---|
| Neptune at the 1 NCU floor | 0.1608 x 730 | 117.38 |
| NAT gateway (hourly) | 0.045 x 730 | 32.85 |
| NAT public IPv4 | 0.005 x 730 | 3.65 |
| ALB (hourly, idle) | 0.0225 x 730 | 16.43 |
| KMS keys (2 stack + 1 bootstrap) | 3 x 1 | 3.00 |
| Secrets (2) | 2 x 0.40 | 0.80 |
| Private DNS zone | | 0.50 |
| Alarms (12) + dashboard (1) | 1.20 + 3.00 | 4.20 (UNVERIFIED) |
| **(a) Idle total, api at 0 tasks** | | **≈ 179** (+ small storage, logs, requests) |

| Add-on | Calculation | USD |
|---|---|---|
| (b) One api task all month (0.5 vCPU, 1 GiB) | 0.5 x 0.04048 x 730 + 1 x 0.004445 x 730 | ≈ 18.02 / month → total ≈ 197 |
| Neptune scaling to its 2.5 NCU ceiling all month | 2.5 x 0.1608 x 730 | 293.46 instead of 117.38 (worst case) |
| (c) One sample pipeline run, 3 x m5.xlarge for about 1 h | 3 x 0.24 | ≈ 0.72 (worst case at the 5-instance, 4 h ceiling: 4.80, plus EBS) |
| Loader task, 1 vCPU / 2 GiB, per hour | 0.04048 + 2 x 0.004445 | ≈ 0.05 per hour |

Budget comparison: the 50 USD/month dev budget is exceeded by the idle total alone (≈ 179/month, ≈ 5.90/day).
Neptune's floor is about 65% of idle cost. Running only during working sessions and removing the stack with the
human-approved `cleanup.sh` afterwards (dev is cleanup-mode capable) costs about 0.25 USD per hour of uptime.
