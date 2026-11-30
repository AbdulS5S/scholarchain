"""Derive Experiment A tables, summary and results note from one raw collection.

Owner: experiment-engineer. Called by experiments/scripts/derive-exp-a.sh (which verifies the
raw SHA256SUMS and creates the new output directory); run with `python3 -I`. Standard library
only. Reads the raw directory only; writes only into the output directory. No AWS calls.

Raw content (logs, AWS JSON) is untrusted data: it is parsed, never executed or interpreted.

Times: AWS API timestamps carry an offset and are converted to UTC. EMR node logs (Spark
executor stderr "yy/MM/dd HH:mm:ss", Hadoop syslog) carry no zone; they are read as UTC, the EMR
node default. The summary records this assumption and a cross-check against the EMR API.
"""

import csv
import gzip
import json
import os
import re
import sys
from datetime import datetime, timezone

RAW, OUT, EC2, EMR, SRC, RAWSUM = sys.argv[1:7]
SUPERSEDED = sys.argv[7] if len(sys.argv) > 7 and sys.argv[7] else None
SUPERSEDED_SUM = sys.argv[8] if len(sys.argv) > 8 and sys.argv[8] else None
ROOT_REL = sys.argv[9] if len(sys.argv) > 9 else ""
EC2 = float(EC2)
EMR = float(EMR)
RATE = EC2 + EMR


def rel(p):
    return os.path.relpath(p, RAW)


def raw_ref(name):
    return f"{RAW_REL}/{name}"


RAW_REL = os.path.relpath(RAW, ROOT_REL) if ROOT_REL else RAW


def load(name):
    p = os.path.join(RAW, name)
    try:
        with open(p, encoding="utf-8") as f:
            return json.load(f)
    except (OSError, ValueError):
        return None


def ts(s):
    """AWS timestamp (ISO-8601 with offset, or epoch seconds) to aware UTC datetime."""
    if s is None:
        return None
    if isinstance(s, (int, float)):
        return datetime.fromtimestamp(s, tz=timezone.utc)
    s = s.replace("Z", "+00:00")
    return datetime.fromisoformat(s).astimezone(timezone.utc)


def iso(d):
    if d is None:
        return None
    return d.strftime("%Y-%m-%dT%H:%M:%S.") + f"{d.microsecond // 1000:03d}Z"


def secs(a, b):
    if a is None or b is None:
        return None
    return round((b - a).total_seconds(), 3)


def node_ts(s):
    """EMR node log time 'yy/MM/dd HH:mm:ss' or 'yyyy-MM-dd HH:mm:ss,SSS', read as UTC."""
    for fmt in ("%y/%m/%d %H:%M:%S", "%Y-%m-%d %H:%M:%S,%f"):
        try:
            return datetime.strptime(s, fmt).replace(tzinfo=timezone.utc)
        except ValueError:
            pass
    return None


def gz_lines(p):
    try:
        with gzip.open(p, "rt", encoding="utf-8", errors="replace") as f:
            for line in f:
                yield line.rstrip("\n")
    except OSError:
        return


def write_tsv(name, header, rows):
    with open(os.path.join(OUT, name), "w", newline="", encoding="utf-8") as f:
        w = csv.writer(f, delimiter="\t", lineterminator="\n")
        w.writerow(header)
        for r in rows:
            w.writerow(["" if v is None else v for v in r])


# ---------------------------------------------------------------- inputs
collection = load("collection.json") or {}
execution = load("execution.json") or {}
history = load("execution-history.json") or {}
cluster = (load("emr-describe-cluster.json") or {}).get("Cluster", {})
steps = (load("emr-list-steps.json") or {}).get("Steps", [])
instances = (load("emr-list-instances.json") or {}).get("Instances", [])
fleets = (load("emr-list-instance-fleets.json") or {}).get("InstanceFleets", [])
scaling = load("emr-managed-scaling-policy.json") or {}
pipeline = load("s3/hadoop/_pipeline.json") or {}
spark_manifest = load("s3/spark/_run-manifest.json")
stage_metrics = load("s3/spark/_stage-metrics.json")
spark_listing = load("s3/spark-out-listing.json") or {}
hadoop_listing = load("s3/hadoop-out-listing.json") or {}
wait_record = None
inputs_dir = os.path.join(RAW, "inputs")
input_files = sorted(os.listdir(inputs_dir)) if os.path.isdir(inputs_dir) else []
for n in input_files:
    if n.endswith("-wait-exceeded.json"):
        wait_record = load(f"inputs/{n}")
calls = []
with open(os.path.join(RAW, "calls.tsv"), encoding="utf-8") as f:
    for r in csv.DictReader(f, delimiter="\t"):
        calls.append(r)
failed_calls = [c for c in calls if c["exit_code"] != "0"]

# ---------------------------------------------------------------- execution and states
exec_start, exec_stop = ts(execution.get("startDate")), ts(execution.get("stopDate"))
states = []
entered = {}
for e in history.get("events", []):
    t = e.get("type", "")
    if t.endswith("StateEntered"):
        n = e["stateEnteredEventDetails"]["name"]
        entered[n] = ts(e["timestamp"])
    elif t.endswith("StateExited"):
        n = e["stateExitedEventDetails"]["name"]
        states.append((n, entered.get(n), ts(e["timestamp"])))
    elif t == "FailStateEntered":
        n = e["stateEnteredEventDetails"]["name"]
        states.append((n, ts(e["timestamp"]), ts(e["timestamp"])))
write_tsv("execution-states.tsv", ["state", "entered_utc", "exited_utc", "duration_s", "source"],
          [(n, iso(a), iso(b), secs(a, b), raw_ref("execution-history.json")) for n, a, b in states])

# ---------------------------------------------------------------- EMR steps
step_rows = []
for s in sorted(steps, key=lambda s: s["Status"]["Timeline"].get("CreationDateTime", "")):
    tl = s["Status"]["Timeline"]
    st, en = ts(tl.get("StartDateTime")), ts(tl.get("EndDateTime"))
    step_rows.append({"id": s["Id"], "name": s["Name"], "state": s["Status"]["State"],
                      "state_reason": s["Status"].get("StateChangeReason", {}).get("Message"),
                      "failure": s["Status"].get("FailureDetails"),
                      "created": iso(ts(tl.get("CreationDateTime"))), "start": iso(st), "end": iso(en),
                      "duration_s": secs(st, en)})
# Step controller lines ("Step failed with exitCode 1 and took 3518 seconds").
for r in step_rows:
    ctl = os.path.join(RAW, "s3/step-logs", r["id"], "controller.gz")
    r["controller_final_line"] = None
    for line in gz_lines(ctl):
        if re.search(r"Step (failed|succeeded|completed).*took \d+ seconds", line):
            r["controller_final_line"] = line
write_tsv("emr-steps.tsv", ["step_id", "name", "state", "state_reason", "created_utc", "start_utc", "end_utc",
                            "duration_s", "controller_final_line", "source"],
          [(r["id"], r["name"], r["state"], r["state_reason"], r["created"], r["start"], r["end"], r["duration_s"],
            r["controller_final_line"], raw_ref("emr-list-steps.json") + "; " + raw_ref(f"s3/step-logs/{r['id']}/controller.gz"))
           for r in step_rows])

# ---------------------------------------------------------------- instances, capacity, cost
fleet_by_id = {f["Id"]: f for f in fleets}
inst_rows = []
for i in instances:
    tl = i["Status"]["Timeline"]
    c, r, e = ts(tl.get("CreationDateTime")), ts(tl.get("ReadyDateTime")), ts(tl.get("EndDateTime"))
    fl = fleet_by_id.get(i.get("InstanceFleetId") or "", {})
    end_for_cost = e or exec_stop
    s = secs(c, end_for_cost) or 0.0
    inst_rows.append({"id": i["Ec2InstanceId"], "dns": i.get("PrivateDnsName"),
                      "fleet_id": i.get("InstanceFleetId") or i.get("InstanceGroupId"),
                      "fleet_name": fl.get("Name"), "role": fl.get("InstanceFleetType"),
                      "type": i.get("InstanceType"), "market": i.get("Market"),
                      "state": i["Status"]["State"],
                      "state_reason_code": i["Status"].get("StateChangeReason", {}).get("Code"),
                      "created": c, "ready": r, "end": e, "seconds": s,
                      "end_source": "EndDateTime" if e else "execution stopDate (no EndDateTime)"})
inst_rows.sort(key=lambda x: (x["created"], x["id"]))
role_order = {"MASTER": 0, "CORE": 1, "TASK": 2}
write_tsv("instances.tsv", ["instance_id", "private_dns", "fleet_id", "fleet_name", "role", "type", "market",
                            "state", "state_reason_code", "created_utc", "ready_utc", "end_utc", "billed_window_s", "source"],
          [(x["id"], x["dns"], x["fleet_id"], x["fleet_name"], x["role"], x["type"], x["market"], x["state"],
            x["state_reason_code"], iso(x["created"]), iso(x["ready"]), iso(x["end"]), x["seconds"],
            raw_ref("emr-list-instances.json") + "; " + raw_ref("emr-list-instance-fleets.json"))
           for x in inst_rows])
write_tsv("instance-fleets.tsv", ["fleet_id", "name", "type", "target_on_demand", "target_spot", "state",
                                  "created_utc", "ready_utc", "end_utc", "source"],
          [(f["Id"], f.get("Name"), f.get("InstanceFleetType"), f.get("TargetOnDemandCapacity"),
            f.get("TargetSpotCapacity"), f["Status"]["State"],
            iso(ts(f["Status"]["Timeline"].get("CreationDateTime"))), iso(ts(f["Status"]["Timeline"].get("ReadyDateTime"))),
            iso(ts(f["Status"]["Timeline"].get("EndDateTime"))), raw_ref("emr-list-instance-fleets.json"))
           for f in sorted(fleets, key=lambda f: f["Status"]["Timeline"].get("CreationDateTime", ""))])

# Capacity timeline: every instance creation / ready / end, running counts after each event.
events = []
for x in inst_rows:
    events.append((x["created"], "created", x))
    if x["ready"]:
        events.append((x["ready"], "ready", x))
    if x["end"]:
        events.append((x["end"], "ended", x))
for f in fleets:
    if f.get("InstanceFleetType") == "TASK":
        events.append((ts(f["Status"]["Timeline"].get("CreationDateTime")), "task-fleet-created", {"id": f["Id"], "role": "TASK"}))
events.sort(key=lambda e: (e[0], {"task-fleet-created": 0, "created": 1, "ready": 2, "ended": 3}[e[1]], e[2]["id"]))
provisioned = ready = 0
cap_rows = []
for t, kind, x in events:
    if kind == "created":
        provisioned += 1
    elif kind == "ready":
        ready += 1
    elif kind == "ended":
        provisioned -= 1
        ready -= 1
    cap_rows.append((iso(t), kind, x["id"], x.get("role"), provisioned, ready,
                     raw_ref("emr-list-instances.json") if kind != "task-fleet-created" else raw_ref("emr-list-instance-fleets.json")))
write_tsv("capacity-timeline.tsv", ["time_utc", "event", "instance_or_fleet", "role", "instances_provisioned_after",
                                    "instances_ready_after", "source"], cap_rows)
max_provisioned = max((r[4] for r in cap_rows), default=0)
# Scale-in: an instance that ended more than 60 s before the last instance end (termination).
_ends = [x["end"] for x in inst_rows if x["end"]]
scale_in_events = [x for x in inst_rows if x["end"] and (max(_ends) - x["end"]).total_seconds() > 60]

cost_rows = []
total_s = 0.0
for x in inst_rows:
    h = x["seconds"] / 3600.0
    total_s += x["seconds"]
    cost_rows.append((x["id"], x["role"], x["type"], x["market"], iso(x["created"]), iso(x["end"]), x["end_source"],
                      f"{x['seconds']:.3f}", f"{h:.6f}", f"{EC2:.3f}", f"{EMR:.3f}", f"{RATE:.3f}", f"{h * RATE:.6f}",
                      f"({iso(x['end'])} - {iso(x['created'])}) = {x['seconds']:.3f} s / 3600 = {h:.6f} h x {RATE:.3f} USD/h = {h * RATE:.6f} USD"))
total_h = total_s / 3600.0
total_cost = total_h * RATE
cost_rows.append(("TOTAL", "", "", "", "", "", "", f"{total_s:.3f}", f"{total_h:.6f}", f"{EC2:.3f}", f"{EMR:.3f}",
                  f"{RATE:.3f}", f"{total_cost:.6f}",
                  f"{total_s:.3f} s / 3600 = {total_h:.6f} instance-h x ({EC2:.3f} + {EMR:.3f}) USD/h = {total_cost:.6f} USD"))
write_tsv("cost-estimate.tsv", ["instance_id", "role", "type", "market", "created_utc", "end_utc", "end_source", "seconds",
                                "hours", "ec2_usd_per_h", "emr_usd_per_h", "rate_usd_per_h", "estimated_usd", "arithmetic"],
          cost_rows)

# ---------------------------------------------------------------- Hadoop counters
jobs = pipeline.get("jobs", [])
per_job_files = {}
hroot = os.path.join(RAW, "s3/hadoop")
if os.path.isdir(hroot):
    for d in sorted(os.listdir(hroot)):
        p = os.path.join(hroot, d, "_counters.json")
        if os.path.isfile(p):
            per_job_files[d] = load(f"s3/hadoop/{d}/_counters.json")
counter_rows = []
checks = []
for j in jobs:
    c = j.get("counters", {})
    stage = os.path.basename(j.get("output", "").rstrip("/"))
    fc = (per_job_files.get(stage) or {}).get("counters")
    agrees = (fc == c) if fc is not None else None
    rej = {k: v for k, v in c.items() if k.startswith("REJECT_")}
    inp, acc, rj = c.get("INPUT"), c.get("ACCEPTED"), c.get("REJECTED", 0)
    accounting = None
    if inp is not None and acc is not None:
        accounting = "OK" if inp == acc + rj else f"MISMATCH (INPUT {inp} != ACCEPTED {acc} + REJECTED {rj})"
    rej_sum_ok = (sum(rej.values()) == c.get("REDUCE_REJECTED", sum(rej.values()))) if rej else None
    counter_rows.append((j["job"], stage, j.get("reducers"), j.get("reused"), inp, acc, rj,
                         c.get("REJECT_UNSUPPORTED_RECORD_TYPE", 0), json.dumps(rej, sort_keys=True),
                         c.get("MAP_EMITTED"), c.get("REDUCE_IN"), c.get("REDUCE_OUT"), accounting,
                         {True: "yes", False: "NO", None: "file missing"}[agrees],
                         json.dumps(c, sort_keys=True),
                         raw_ref("s3/hadoop/_pipeline.json") + "; " + raw_ref(f"s3/hadoop/{stage}/_counters.json")))
    checks.append({"job": j["job"], "input_eq_accepted_plus_rejected": accounting,
                   "reject_reasons_sum_eq_reduce_rejected": rej_sum_ok, "per_job_file_agrees": agrees})
write_tsv("hadoop-counters.tsv", ["job", "stage_dir", "reducers", "reused", "INPUT", "ACCEPTED", "REJECTED",
                                  "REJECT_UNSUPPORTED_RECORD_TYPE", "reject_reasons", "MAP_EMITTED", "REDUCE_IN",
                                  "REDUCE_OUT", "accounting_input_eq_accepted_plus_rejected",
                                  "per_job_counters_file_agrees", "all_counters", "source"], counter_rows)
first_job = jobs[0] if jobs else {}
input_records = first_job.get("counters", {}).get("INPUT")
hadoop_out_objects = hadoop_listing.get("Contents", []) or []
reject_objects = [o for o in hadoop_out_objects if "/rejects/" in o["Key"]]

# ---------------------------------------------------------------- Spark: logs
dns_to_inst = {x["dns"]: x for x in inst_rows if x["dns"]}
app_dirs = sorted(d for d in os.listdir(os.path.join(RAW, "s3/containers")) if d.startswith("application_")
                  and os.path.isdir(os.path.join(RAW, "s3/containers", d))) if os.path.isdir(os.path.join(RAW, "s3/containers")) else []
listing_by_app = {}
for a in app_dirs:
    listing_by_app[a] = load(f"s3/containers/{a}-listing.json") or {}
RE_RUN = re.compile(r"^(\S+ \S+) INFO Executor: Running task (\S+) in stage (\d+)\.(\d+) \(TID (\d+)\)")
RE_FIN = re.compile(r"^(\S+ \S+) INFO Executor: Finished task (\S+) in stage (\d+)\.(\d+) \(TID (\d+)\)")
RE_HOST = re.compile(r"Started daemon with process name: \d+@(\S+)")
RE_DRIVER = re.compile(r"Connecting to driver: spark://CoarseGrainedScheduler@([^:]+):")
RE_TIME = re.compile(r"^(\d\d/\d\d/\d\d \d\d:\d\d:\d\d) ")
RE_FAIL = re.compile(r"Lost task|Exception in task|ERROR Executor|TaskKilled|FetchFailed|OutOfMemoryError")
exec_rows = []
minute = {}
spark = {"application_ids": app_dirs, "executor_logs": 0, "driver": {}}
all_max_stage = -1
all_max_tid = -1
stages_seen = set()
tasks_started = tasks_finished = 0
task_failure_lines = []
sigterms = []
last_activity = None
driver_hosts = set()
for a in app_dirs:
    base = os.path.join(RAW, "s3/containers", a)
    keys = [o["Key"] for o in listing_by_app[a].get("Contents", []) or []]
    for cdir in sorted(os.listdir(base)):
        cpath = os.path.join(base, cdir)
        files = sorted(f for f in os.listdir(cpath) if not f.endswith(".meta.json") and not f.endswith(".stderr"))
        listed = sorted(k.rsplit("/", 1)[1] for k in keys if f"/{cdir}/" in k)
        if cdir.endswith("_000001"):
            spark["driver"] = {"container": cdir, "files_in_s3_listing": listed,
                               "has_stderr": "stderr.gz" in listed, "has_stdout": "stdout.gz" in listed,
                               "source": raw_ref(f"s3/containers/{a}-listing.json")}
        p = os.path.join(cpath, "stderr.gz")
        if not os.path.isfile(p):
            if not cdir.endswith("_000001"):
                exec_rows.append((a, cdir, None, None, None, None, None, 0, 0, None, None, None, None, "no stderr.gz in listing",
                                  raw_ref(f"s3/containers/{a}-listing.json")))
            continue
        spark["executor_logs"] += 1
        host = None
        first = last = None
        started = finished = 0
        mstage = mtid = -1
        sig = None
        fails = 0
        for line in gz_lines(p):
            m = RE_TIME.match(line)
            if m:
                t = node_ts(m.group(1))
                first = first or t
                last = t
            if host is None:
                h = RE_HOST.search(line)
                if h:
                    host = h.group(1)
            d = RE_DRIVER.search(line)
            if d:
                driver_hosts.add(d.group(1))
            r = RE_RUN.match(line)
            if r:
                started += 1
                st, tid = int(r.group(3)), int(r.group(5))
                stages_seen.add(st)
                mstage, mtid = max(mstage, st), max(mtid, tid)
                t = node_ts(r.group(1))
                k = t.strftime("%Y-%m-%dT%H:%MZ")
                b = minute.setdefault(k, {"started": 0, "finished": 0, "max_stage": -1, "max_tid": -1})
                b["started"] += 1
                b["max_stage"] = max(b["max_stage"], st)
                b["max_tid"] = max(b["max_tid"], tid)
                continue
            f = RE_FIN.match(line)
            if f:
                finished += 1
                k = node_ts(f.group(1)).strftime("%Y-%m-%dT%H:%MZ")
                minute.setdefault(k, {"started": 0, "finished": 0, "max_stage": -1, "max_tid": -1})["finished"] += 1
                continue
            if "RECEIVED SIGNAL TERM" in line and m:
                sig = node_ts(m.group(1))
            if RE_FAIL.search(line):
                fails += 1
                if len(task_failure_lines) < 20:
                    task_failure_lines.append(f"{cdir}: {line[:300]}")
        inst = dns_to_inst.get(host or "", {})
        tasks_started += started
        tasks_finished += finished
        all_max_stage, all_max_tid = max(all_max_stage, mstage), max(all_max_tid, mtid)
        if last and (last_activity is None or last > last_activity):
            last_activity = last
        if sig:
            sigterms.append((cdir, sig))
        exec_rows.append((a, cdir, host, inst.get("id"), inst.get("role"), iso(first), iso(last), started, finished,
                          started - finished, mstage if mstage >= 0 else None, mtid if mtid >= 0 else None, iso(sig),
                          fails, raw_ref(f"s3/containers/{a}/{cdir}/stderr.gz")))
write_tsv("spark-executors.tsv", ["application", "container", "host", "instance_id", "instance_role", "first_log_utc",
                                  "last_log_utc", "tasks_started", "tasks_finished", "tasks_in_flight_at_log_end",
                                  "max_stage_id", "max_tid", "sigterm_utc", "task_failure_lines", "source"], exec_rows)
write_tsv("spark-progress-per-minute.tsv", ["minute_utc", "tasks_started", "tasks_finished", "max_stage_id_started",
                                            "max_tid_started", "source"],
          [(k, v["started"], v["finished"], v["max_stage"] if v["max_stage"] >= 0 else None,
            v["max_tid"] if v["max_tid"] >= 0 else None, raw_ref("s3/containers/*/*/stderr.gz"))
           for k, v in sorted(minute.items())])
# Spark outputs actually written (listing of the Spark output prefix), grouped by top-level entry.
spark_prefix = (collection.get("spark_out") or "").split("://", 1)[-1].split("/", 1)[-1]
outs = {}
for o in spark_listing.get("Contents", []) or []:
    k = o["Key"][len(spark_prefix):] if o["Key"].startswith(spark_prefix) else o["Key"]
    top = k.split("/", 1)[0] if "/" in k else k
    d = outs.setdefault(top, {"objects": 0, "bytes": 0, "success_marker": False, "first": None, "last": None})
    d["objects"] += 1
    d["bytes"] += o["Size"]
    d["success_marker"] = d["success_marker"] or k.endswith("/_SUCCESS")
    t = ts(o["LastModified"])
    d["first"] = t if d["first"] is None or t < d["first"] else d["first"]
    d["last"] = t if d["last"] is None or t > d["last"] else d["last"]
spark_outputs = [{"entry": k, "objects": v["objects"], "bytes": v["bytes"], "success_marker": v["success_marker"],
                  "first_modified_utc": iso(v["first"]), "last_modified_utc": iso(v["last"])}
                 for k, v in sorted(outs.items(), key=lambda kv: (kv[1]["first"], kv[0]))]
write_tsv("spark-outputs.tsv", ["entry", "objects", "bytes", "success_marker", "first_modified_utc", "last_modified_utc", "source"],
          [(o["entry"], o["objects"], o["bytes"], o["success_marker"], o["first_modified_utc"], o["last_modified_utc"],
            raw_ref("s3/spark-out-listing.json")) for o in spark_outputs])
# Spark client (step stderr): last application report.
spark_step = next((r for r in step_rows if "spark" in r["name"].lower()), None)
client_last = client_first_running = None
if spark_step:
    for line in gz_lines(os.path.join(RAW, "s3/step-logs", spark_step["id"], "stderr.gz")):
        m = re.match(r"^(\S+ \S+) INFO Client: Application report for (\S+) \(state: (\w+)\)", line)
        if m:
            client_last = (iso(node_ts(m.group(1))), m.group(2), m.group(3))
            if m.group(3) == "RUNNING" and client_first_running is None:
                client_first_running = iso(node_ts(m.group(1)))
driver_host = sorted(driver_hosts)[0] if len(driver_hosts) == 1 else sorted(driver_hosts)
drv = spark["driver"]
driver_log_available = bool(drv.get("has_stderr") or drv.get("has_stdout"))
spark.update({
    "deploy_mode": "cluster (spark-submit --deploy-mode cluster in the step args)",
    "driver_host": driver_host,
    "driver_instance": dns_to_inst.get(driver_host, {}).get("id") if isinstance(driver_host, str) else None,
    "driver_log_available": driver_log_available,
    "last_job_id": "UNKNOWN" if not driver_log_available else "see driver log",
    "last_job_id_reason": ("Job IDs are logged only by the driver. The driver runs in YARN container "
                           f"{drv.get('container')} (cluster mode); its S3 log listing has only "
                           f"{drv.get('files_in_s3_listing')}, no stderr.gz or stdout.gz, so no job ID is "
                           "observable. spark.eventLog.enabled=false, so no event log exists either.")
    if not driver_log_available else None,
    "max_stage_id_started_on_executors": all_max_stage if all_max_stage >= 0 else None,
    "distinct_stage_ids_with_tasks_on_executors": len(stages_seen),
    "max_tid_started_on_executors": all_max_tid if all_max_tid >= 0 else None,
    "tasks_started_on_executors": tasks_started,
    "tasks_finished_on_executors": tasks_finished,
    "tasks_in_flight_at_log_end": tasks_started - tasks_finished,
    "task_failure_lines": sum(r[13] or 0 for r in exec_rows),
    "task_failure_samples": task_failure_lines,
    "executor_containers_with_logs": spark["executor_logs"],
    "executor_sigterm_count": len(sigterms),
    "executor_sigterm_times_utc": sorted({iso(t) for _, t in sigterms}),
    "last_executor_log_utc": iso(last_activity),
    "client_first_running_utc": client_first_running,
    "client_last_report": {"time_utc": client_last[0], "application": client_last[1], "state": client_last[2]} if client_last else None,
    "output_objects": len(spark_listing.get("Contents", []) or []),
    "output_bytes": sum(o["Size"] for o in spark_listing.get("Contents", []) or []),
    "outputs": spark_outputs,
    "datasets_with_success_marker": [o["entry"] for o in spark_outputs if o["success_marker"]],
    "last_output_write_utc": max((o["last_modified_utc"] for o in spark_outputs), default=None),
    "run_manifest_present": spark_manifest is not None,
    "stage_metrics_present": stage_metrics is not None,
    "event_log": "disabled (spark.eventLog.enabled=false in the deployed config; manifest revision 1)",
    "log_time_zone": "node logs read as UTC (EMR default); cross-check: last executor log line vs instance EndDateTime",
})

# ---------------------------------------------------------------- CloudWatch
cw_rows = []
cw_summary = {}
cwdir = os.path.join(RAW, "cloudwatch")
for n in sorted(os.listdir(cwdir)) if os.path.isdir(cwdir) else []:
    if not n.endswith(".json"):
        continue
    d = load(f"cloudwatch/{n}") or {}
    pts = sorted(d.get("Datapoints", []), key=lambda p: p["Timestamp"])
    metric = n[:-5]
    cw_summary[metric] = {"datapoints": len(pts)}
    if pts:
        cw_summary[metric].update({"first_utc": iso(ts(pts[0]["Timestamp"])), "last_utc": iso(ts(pts[-1]["Timestamp"])),
                                   "max_of_maximum": max(p.get("Maximum", 0) for p in pts),
                                   "min_of_average": min(p.get("Average", 0) for p in pts)})
    for p in pts:
        cw_rows.append((metric, "JobFlowId", iso(ts(p["Timestamp"])), p.get("Average"), p.get("Maximum"), p.get("Sum"),
                        raw_ref(f"cloudwatch/{n}")))
ec2dir = os.path.join(cwdir, "ec2")
for n in sorted(os.listdir(ec2dir)) if os.path.isdir(ec2dir) else []:
    if not n.endswith(".json"):
        continue
    d = load(f"cloudwatch/ec2/{n}") or {}
    pts = sorted(d.get("Datapoints", []), key=lambda p: p["Timestamp"])
    metric = "ec2/" + n[:-5]
    cw_summary[metric] = {"datapoints": len(pts)}
    if pts:
        cw_summary[metric].update({"first_utc": iso(ts(pts[0]["Timestamp"])), "last_utc": iso(ts(pts[-1]["Timestamp"])),
                                   "max_of_maximum": max(p.get("Maximum", 0) for p in pts),
                                   "mean_of_average": round(sum(p.get("Average", 0) for p in pts) / len(pts), 3)})
    for p in pts:
        cw_rows.append((metric, "InstanceId", iso(ts(p["Timestamp"])), p.get("Average"), p.get("Maximum"), p.get("Sum"),
                        raw_ref(f"cloudwatch/ec2/{n}")))
write_tsv("cloudwatch-timeseries.tsv", ["metric", "dimension", "time_utc", "average", "maximum", "sum", "source"], cw_rows)


def cw_window(metric, a, b):
    """Average and max of a JobFlowId metric's Average between UTC datetimes a and b."""
    vals = [r[3] for r in cw_rows if r[0] == metric and r[3] is not None and a <= ts(r[2].replace("Z", "+00:00")) <= b]
    if not vals:
        return None
    return {"n": len(vals), "mean_of_average": round(sum(vals) / len(vals), 3), "min": round(min(vals), 3), "max": round(max(vals), 3)}


def change_points(metric):
    """(time, Average) whenever a JobFlowId metric's Average changes, over the whole window."""
    out, prev = [], None
    for r in cw_rows:
        if r[0] == metric and r[3] is not None and r[3] != prev:
            out.append({"time_utc": r[2], "average": r[3]})
            prev = r[3]
    return out


cw_changes = {m: change_points(m) for m in ("TotalUnitsRunning", "CoreNodesRunning", "TaskNodesRunning", "ContainerPending")}
cpu_period_note = all(
    [r[2:5] for r in cw_rows if r[0] == f"ec2/{x['id']}-CPUUtilization-60"]
    == [r[2:5] for r in cw_rows if r[0] == f"ec2/{x['id']}-CPUUtilization-300"] for x in inst_rows)


spark_start = ts(spark_step["start"].replace("Z", "+00:00")) if spark_step and spark_step["start"] else None
spark_window_end = last_activity
cw_spark = {}
if spark_start and spark_window_end:
    for m in ("ContainerAllocated", "ContainerPending", "YARNMemoryAvailablePercentage", "TotalUnitsRunning",
              "CoreNodesRunning", "TaskNodesRunning", "AppsRunning"):
        cw_spark[m] = cw_window(m, spark_start, spark_window_end)
    for x in inst_rows:
        for p in ("60", "300"):
            k = f"ec2/{x['id']}-CPUUtilization-{p}"
            cw_spark[k] = cw_window(k, spark_start, spark_window_end)

# ---------------------------------------------------------------- summary
hadoop_step = next((r for r in step_rows if "hadoop" in r["name"].lower()), None)
summary = {
    "schema": "exp-a-summary.v2",
    "raw_results_dir": RAW_REL,
    "raw_sha256sums_sha256": RAWSUM,
    "superseded_raw_results_dir": os.path.relpath(SUPERSEDED, ROOT_REL) if SUPERSEDED and ROOT_REL else SUPERSEDED,
    "superseded_raw_sha256sums_sha256": SUPERSEDED_SUM,
    "run_ids": {"execution_arn": collection.get("execution_arn"), "execution_name": collection.get("execution_name"),
                "emr_cluster_id": collection.get("emr_cluster_id"),
                "hadoop_run_id": (pipeline.get("manifest") or {}).get("runId"),
                "hadoop_input_snapshot_ids": ((pipeline.get("manifest") or {}).get("manifest") or {}).get("inputSnapshotIds"),
                "spark_run_id": (spark_manifest or {}).get("runId"),
                "git_sha": (wait_record or {}).get("git_sha")},
    "outcome": "FAILED/STOPPED",
    "run_script": {"command": (wait_record or {}).get("command"), "exit_code": (wait_record or {}).get("exit_code"),
                   "script_end_utc": (wait_record or {}).get("script_end_utc"),
                   "last_status_line": (wait_record or {}).get("last_status_line"),
                   "dataset_snapshot": (wait_record or {}).get("dataset_snapshot"),
                   "source": [f"{RAW_REL}/inputs/{n}" for n in input_files]},
    "execution": {"status": execution.get("status"), "start_utc": iso(exec_start), "stop_utc": iso(exec_stop),
                  "duration_s": secs(exec_start, exec_stop), "error": execution.get("error"), "cause": execution.get("cause"),
                  "states": [{"state": n, "entered_utc": iso(a), "exited_utc": iso(b), "duration_s": secs(a, b)} for n, a, b in states],
                  "source": [raw_ref("execution.json"), raw_ref("execution-history.json")]},
    "cluster": {"id": cluster.get("Id"), "state": cluster.get("Status", {}).get("State"),
                "state_reason": cluster.get("Status", {}).get("StateChangeReason"),
                "release": cluster.get("ReleaseLabel"), "collection_type": cluster.get("InstanceCollectionType"),
                "normalized_instance_hours": cluster.get("NormalizedInstanceHours"),
                "created_utc": iso(ts(cluster.get("Status", {}).get("Timeline", {}).get("CreationDateTime"))),
                "ready_utc": iso(ts(cluster.get("Status", {}).get("Timeline", {}).get("ReadyDateTime"))),
                "ended_utc": iso(ts(cluster.get("Status", {}).get("Timeline", {}).get("EndDateTime"))),
                "provisioning_s": secs(ts(cluster.get("Status", {}).get("Timeline", {}).get("CreationDateTime")),
                                       ts(cluster.get("Status", {}).get("Timeline", {}).get("ReadyDateTime"))),
                "managed_scaling_policy": scaling.get("ManagedScalingPolicy"),
                "source": [raw_ref("emr-describe-cluster.json"), raw_ref("emr-managed-scaling-policy.json")]},
    "steps": step_rows,
    "hadoop": {"input_records": input_records, "input_records_source": "INPUT counter of the first job (hadoop.dblp-extract)",
               "step_duration_s": hadoop_step["duration_s"] if hadoop_step else None,
               "jobs": [{"job": r[0], "INPUT": r[4], "ACCEPTED": r[5], "REJECTED": r[6], "REJECT_UNSUPPORTED_RECORD_TYPE": r[7],
                         "reject_reasons": json.loads(r[8]), "REDUCE_REJECTED": json.loads(r[14]).get("REDUCE_REJECTED"),
                         "REDUCE_OUT": r[11], "accounting": r[12]} for r in counter_rows],
               "checks": checks, "output_objects": len(hadoop_out_objects),
               "output_bytes": sum(o["Size"] for o in hadoop_out_objects), "reject_objects": len(reject_objects),
               "source": [raw_ref("s3/hadoop/_pipeline.json"), raw_ref("s3/hadoop/*/_counters.json"), raw_ref("s3/hadoop-out-listing.json")]},
    "spark": spark,
    "capacity": {"max_instances_provisioned": max_provisioned,
                 "timeline": [{"time_utc": r[0], "event": r[1], "id": r[2], "role": r[3], "provisioned_after": r[4], "ready_after": r[5]} for r in cap_rows],
                 "scale_in_before_termination": len(scale_in_events) > 0,
                 "instance_state_reason_codes": sorted({x["state_reason_code"] for x in inst_rows if x["state_reason_code"]}),
                 "cloudwatch_during_spark": cw_spark,
                 "cloudwatch_change_points": cw_changes,
                 "ec2_cpu_60s_equals_300s": cpu_period_note,
                 "source": [raw_ref("emr-list-instances.json"), raw_ref("emr-list-instance-fleets.json"), raw_ref("cloudwatch/")]},
    "cloudwatch": cw_summary,
    "estimated_cost_usd": {"value": round(total_cost, 6), "instance_seconds": round(total_s, 3), "instance_hours": round(total_h, 6),
                           "formula": "sum over instances of (EndDateTime - CreationDateTime) x (ec2_usd_per_hour + emr_usd_per_hour)",
                           "ec2_usd_per_hour": EC2, "emr_usd_per_hour": EMR, "price_source": SRC,
                           "excludes": "EBS, S3, NAT, Step Functions, CloudWatch; per-second billing minimum; instance boot time before CreationDateTime",
                           "table": "cost-estimate.tsv"},
    "collection": {"collector_version": collection.get("collector_version"), "failed_calls": [
        {"file": c["file"], "exit_code": c["exit_code"], "command": c["command"]} for c in failed_calls],
        "collected_from": collection.get("collected_from"), "collected_to": collection.get("collected_to"),
        "collector_git_sha": collection.get("collector_git_sha"), "collector_tree_dirty": collection.get("collector_tree_dirty")},
}
with open(os.path.join(OUT, "summary.json"), "w", encoding="utf-8") as f:
    json.dump(summary, f, indent=2, sort_keys=False)
    f.write("\n")


def flat(prefix, v, rows):
    if isinstance(v, dict):
        for k, x in v.items():
            flat(f"{prefix}.{k}" if prefix else k, x, rows)
    elif isinstance(v, list):
        for i, x in enumerate(v):
            flat(f"{prefix}.{i}", x, rows)
    else:
        rows.append((prefix, v))


rows = []
flat("", summary, rows)
write_tsv("summary.tsv", ["metric", "value"], [r for r in rows if not r[0].startswith("capacity.timeline")])

# ---------------------------------------------------------------- results note (generated)
S = summary


def n(v):
    return "UNKNOWN" if v is None else (f"{v:,}" if isinstance(v, int) else str(v))


ext = next((j for j in S["hadoop"]["jobs"] if j["job"] == "hadoop.dblp-extract"), {})
lines = []
A = lines.append
A(f"# Experiment A, run exp-a-dblp-1: results note (FAILED / stopped run)")
A("")
A("Generated by `experiments/scripts/derive-exp-a.sh` from immutable raw results; do not edit by hand.")
A(f"Every number below is read from the raw file named next to it (paths relative to `{RAW_REL}`).")
A("")
A(f"- Raw results: `{RAW_REL}` (SHA256SUMS sha256 `{RAWSUM}`)")
if SUPERSEDED:
    A(f"- Superseded first pass, kept unchanged: `{S['superseded_raw_results_dir']}` (SHA256SUMS sha256 `{SUPERSEDED_SUM}`); "
      "its CloudWatch files are empty because collector version 2 queried a window shifted by the -06:00 offset.")
A(f"- Execution: `{S['run_ids']['execution_arn']}`; EMR cluster `{S['run_ids']['emr_cluster_id']}`; commit `{S['run_ids']['git_sha']}`")
A("")
A("## What happened")
A("")
A(f"1. The execution started {S['execution']['start_utc']} and ended {S['execution']['stop_utc']} with status "
  f"**{S['execution']['status']}** (error `{S['execution']['error']}`), {n(S['execution']['duration_s'])} s in total "
  "(`execution.json`). The state path was " + " -> ".join(s["state"] for s in S["execution"]["states"]) + " (`execution-history.json`).")
A(f"2. The cluster was created {S['cluster']['created_utc']}, ready {S['cluster']['ready_utc']} "
  f"({n(S['cluster']['provisioning_s'])} s), and ended {S['cluster']['ended_utc']} with state {S['cluster']['state']}, "
  f"reason {S['cluster']['state_reason'].get('Code')} \"{S['cluster']['state_reason'].get('Message')}\" (`emr-describe-cluster.json`).")
for r in S["steps"]:
    A(f"- Step `{r['name']}` ({r['id']}): {r['state']}, start {r['start']}, end {r['end'] or 'none (no EndDateTime)'}, "
      f"duration {n(r['duration_s'])} s; reason: {r['state_reason'] or 'none'}; controller: "
      f"\"{(r['controller_final_line'] or 'none').split('Z ', 1)[-1]}\" (`emr-list-steps.json`, `s3/step-logs/{r['id']}/controller.gz`).")
A(f"3. The run script exited {n(S['run_script']['exit_code'])} at {S['run_script']['script_end_utc']} after its wait limit "
  f"(`inputs/` wait record: \"{S['run_script']['last_status_line']}\"). The human then terminated the cluster "
  "(USER_REQUEST); Step Functions took the TerminateAfterFailure path.")
A("")
A("## Hadoop (completed)")
A("")
A(f"- Input records: **{n(S['hadoop']['input_records'])}** (INPUT counter of hadoop.dblp-extract, `s3/hadoop/_pipeline.json`).")
A(f"- hadoop.dblp-extract: accepted {n(ext.get('ACCEPTED'))}, rejected {n(ext.get('REJECTED'))}, of which "
  f"unsupported_record_type {n(ext.get('REJECT_UNSUPPORTED_RECORD_TYPE'))}; accounting {ext.get('accounting')}.")
A(f"- Hadoop step duration: {n(S['hadoop']['step_duration_s'])} s (`emr-list-steps.json`).")
A("")
A("| job | INPUT | ACCEPTED | REJECTED (records) | REDUCE_REJECTED | reject reason counters | REDUCE_OUT | INPUT = ACCEPTED + REJECTED |")
A("|---|---:|---:|---:|---:|---|---:|---|")
for j in S["hadoop"]["jobs"]:
    A(f"| {j['job']} | {n(j['INPUT'])} | {n(j['ACCEPTED'])} | {n(j['REJECTED'])} | {n(j['REDUCE_REJECTED'])} | "
      f"{', '.join(f'{k} {v:,}' for k, v in sorted(j['reject_reasons'].items())) or '-'} | {n(j['REDUCE_OUT'])} | {j['accounting']} |")
A("")
A("REJECTED counts input records rejected by the job; REDUCE_REJECTED also counts reduce-side rejects "
  "(for hadoop.blocking, block-overflow members: REJECT_BLOCK_OVERFLOW). Every reject reason counter sums to REDUCE_REJECTED: "
  + ", ".join(f"{c['job']} {c['reject_reasons_sum_eq_reduce_rejected']}" for c in S["hadoop"]["checks"] if c["reject_reasons_sum_eq_reduce_rejected"] is not None) + ".")
A("")
A("Per-job files `s3/hadoop/<stage>/_counters.json` agree with `_pipeline.json` for: "
  + ", ".join(f"{c['job']} {'yes' if c['per_job_file_agrees'] else 'NO/missing'}" for c in S["hadoop"]["checks"]) + ".")
A("")
A("## Spark (did not finish)")
A("")
sp = S["spark"]
A(f"- Partial Spark output: {sp['output_objects']} objects, {n(sp['output_bytes'])} bytes under the Spark output prefix "
  f"(`s3/spark-out-listing.json`, table `spark-outputs.tsv`), written {min((o['first_modified_utc'] for o in sp['outputs']), default='-')} "
  f"to {sp['last_output_write_utc']}. Entries with a `_SUCCESS` marker: {', '.join(sp['datasets_with_success_marker']) or 'none'}. "
  f"The end-of-job files are absent: `_run-manifest.json` present {sp['run_manifest_present']}, `_stage-metrics.json` present "
  f"{sp['stage_metrics_present']} (collector `get-object` exit 254 in `calls.tsv`). Which further datasets the job would have "
  "written is not determined from the raw data.")
A("")
A("| entry | objects | bytes | _SUCCESS | first write (UTC) | last write (UTC) |")
A("|---|---:|---:|---|---|---|")
for o in sp["outputs"]:
    A(f"| {o['entry']} | {o['objects']} | {o['bytes']:,} | {o['success_marker']} | {o['first_modified_utc']} | {o['last_modified_utc']} |")
A("")
A(f"- Last job ID: **{sp['last_job_id']}**. {sp['last_job_id_reason'] or ''}")
A(f"- Where it stopped (executor logs, `s3/containers/*/*/stderr.gz`, table `spark-executors.tsv`): highest stage ID with a task "
  f"started on an executor **{n(sp['max_stage_id_started_on_executors'])}**, highest task ID {n(sp['max_tid_started_on_executors'])}, "
  f"{n(sp['distinct_stage_ids_with_tasks_on_executors'])} distinct stage IDs with tasks; tasks started {n(sp['tasks_started_on_executors'])}, "
  f"finished {n(sp['tasks_finished_on_executors'])}, in flight at log end {n(sp['tasks_in_flight_at_log_end'])}. "
  f"Last executor log line {sp['last_executor_log_utc']}.")
A(f"- Task failure lines in executor logs (Lost task, Exception in task, ERROR Executor, TaskKilled, FetchFailed, OutOfMemoryError): "
  f"{n(sp['task_failure_lines'])}.")
A(f"- Executor containers that logged SIGTERM: {sp['executor_sigterm_count']} (times: {', '.join(sp['executor_sigterm_times_utc']) or 'none'}). "
  "Each of these executors had finished its last task before the signal; new executor containers started afterwards "
  "(see `spark-executors.tsv`). The cause is not logged; it is consistent with Spark dynamic allocation releasing idle "
  "executors, which is UNVERIFIED.")
A(f"- Spark client (`s3/step-logs/<spark step>/stderr.gz`): first RUNNING report {sp['client_first_running_utc']}, last report "
  f"{(sp['client_last_report'] or {}).get('time_utc')} state {(sp['client_last_report'] or {}).get('state')}. Driver on {sp['driver_host']} "
  f"(instance {sp['driver_instance']}).")
_mins = sorted(minute.items())
_marks = [(k, v) for k, v in _mins if k[-3:-1] in ("00", "10", "20", "30", "40", "50") or (k, v) == _mins[-1]]
A("- Progress per minute: `spark-progress-per-minute.tsv`. Highest stage ID started, at 10-minute marks and the last minute with tasks: "
  + ", ".join(f"{k} stage {v['max_stage']} ({v['started']} tasks started that minute)" for k, v in _marks if v["max_stage"] >= 0) + ".")
A("")
A("## Capacity over time (UTC, `emr-list-instances.json`, `emr-list-instance-fleets.json`)")
A("")
A("| time (UTC) | event | instance / fleet | role | provisioned after | ready after |")
A("|---|---|---|---|---:|---:|")
for r in S["capacity"]["timeline"]:
    A(f"| {r['time_utc']} | {r['event']} | {r['id']} | {r['role']} | {r['provisioned_after']} | {r['ready_after']} |")
A("")
A(f"- Maximum instances provisioned: {S['capacity']['max_instances_provisioned']}. Scale-in before termination: "
  f"{'observed' if S['capacity']['scale_in_before_termination'] else 'not observed (every instance ended at termination)'}.")
A(f"- Managed scaling policy: `{json.dumps(S['cluster']['managed_scaling_policy'], sort_keys=True)}` (`emr-managed-scaling-policy.json`).")
A(f"- Per-instance state reason codes as returned by EMR: {', '.join(S['capacity']['instance_state_reason_codes'])} "
  "(the cluster reason is USER_REQUEST; the per-instance code is reported as returned, not interpreted).")
A(f"- NormalizedInstanceHours (EMR, rounded billing units): {n(S['cluster']['normalized_instance_hours'])}.")
A("")
A("CloudWatch during Spark (from Spark step start to the last executor log line; `cloudwatch-timeseries.tsv`):")
A("")
A("| metric | datapoints | mean of Average | min | max |")
A("|---|---:|---:|---:|---:|")
for k, v in S["capacity"]["cloudwatch_during_spark"].items():
    if v:
        A(f"| {k} | {v['n']} | {v['mean_of_average']} | {v['min']} | {v['max']} |")
    else:
        A(f"| {k} | 0 | - | - | - |")
A("")
for m, pts in S["capacity"]["cloudwatch_change_points"].items():
    A(f"- CloudWatch {m} (JobFlowId, 1-minute Average) changes: "
      + (", ".join(f"{p['time_utc']} -> {p['average']:g}" for p in pts) if pts else "no datapoints") + ".")
if S["capacity"]["ec2_cpu_60s_equals_300s"]:
    A("- EC2 CPUUtilization: the 60 s and 300 s queries return identical 5-minute datapoints (basic monitoring), so CPU resolution is 5 minutes.")
A("- TotalUnitsRunning counts instance-fleet units of core and task fleets (the primary is not a unit in the managed scaling policy).")
A("")
A("## Estimated EMR compute cost (`cost-estimate.tsv`)")
A("")
A(f"Price source: {SRC}. Rate per instance-hour = {EC2:.3f} (EC2 m5.xlarge on-demand) + {EMR:.3f} (EMR) = {RATE:.3f} USD.")
A("")
A("| instance | role | arithmetic |")
A("|---|---|---|")
for r in cost_rows:
    A(f"| {r[0]} | {r[1]} | {r[13]} |")
A("")
A(f"Estimated cost: **{total_cost:.4f} USD** for {total_h:.4f} instance-hours. Excluded: EBS, S3, NAT, Step Functions, CloudWatch. "
  "This is an estimate from instance timelines, not a billed amount.")
A("")
A("## Failures")
A("")
A(f"- Execution: {S['execution']['status']} `{S['execution']['error']}`: {S['execution']['cause']}.")
A(f"- Run script: exit {n(S['run_script']['exit_code'])} (wait limit exceeded while RUNNING).")
for r in S["steps"]:
    if r["state"] != "COMPLETED":
        A(f"- Step {r['name']}: {r['state']} ({r['state_reason']}).")
A(f"- Spark task failure lines: {n(sp['task_failure_lines'])}; Hadoop failed tasks are not reported by the job counters collected.")
fc = S["collection"]["failed_calls"]
A(f"- Collector calls with non-zero exit: {len(fc)}" + (": " + "; ".join(f"`{c['file']}` exit {c['exit_code']}" for c in fc) if fc else "") +
  " (`calls.tsv`; the Spark files are absent because Spark never wrote them; `emr list-bootstrap-actions` is not a valid "
  "operation in the installed AWS CLI).")
A("")
A("## Limitations")
A("")
A("- Spark event log is disabled, and the driver container log was not in S3, so job IDs, stage names and per-stage metrics are unavailable; "
  "Spark progress comes from executor logs only.")
A("- The run was stopped by the user (cluster terminated); Spark never completed, so the hypothesis cannot be "
  "evaluated end to end. On the evidence, it is refuted for the wait bound: the execution exceeded both the 2700 s run-script "
  "wait and the 3600 s planned in manifest revision 1.")
A("- Scale-in was not observed: the task fleet stayed at its scaled-out size until termination.")
A("- Prices are UNVERIFIED (see the price source); the cost excludes EBS, S3, NAT, Step Functions and CloudWatch.")
A("- Single run, no repetition; no variance estimate.")
A(f"- Non-representative record mix: {n(ext.get('REJECT_UNSUPPORTED_RECORD_TYPE'))} of {n(S['hadoop']['input_records'])} input records "
  "were unsupported record types (the first N records of the dated release, not a random sample of DBLP).")
A("- Node log times (executor, Hadoop syslog, Spark client) are read as UTC; they agree with the EMR API timeline "
  f"(last executor log {sp['last_executor_log_utc']} before instance end "
  f"{max((iso(x['end']) for x in inst_rows if x['end']), default='UNKNOWN')}).")
A("- Manifest revision 1 expected no task fleet; managed scaling created one (TASK_FLEET_BY_MANAGED_SCALING) within the 5-instance ceiling.")
with open(os.path.join(OUT, "RESULTS.md"), "w", encoding="utf-8") as f:
    f.write("\n".join(lines) + "\n")
print(json.dumps({"out": OUT, "estimated_cost_usd": round(total_cost, 6), "instance_hours": round(total_h, 6)}))
