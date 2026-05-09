#!/usr/bin/env python3
"""Summarise the main default-scenario sweep for the Carbon-Latency
trade-off table requested by Reviewer 02 (Section 2.3 / 3.2).
"""

from __future__ import annotations

import argparse
import csv
import math
import re
import sys
from collections import defaultdict
from pathlib import Path
from statistics import mean, pstdev


def stderr95(values):
    n = len(values)
    if n < 2:
        return 0.0
    return 1.96 * pstdev(values) / (n ** 0.5)


POLICY_RE = re.compile(r"^COG_TWO_TIER_WITH_EO_(.+)_30DEV_COG_SUMMARY\.txt$")
PARSE_KEYS = {
    "Decisions logged":              "decisions",
    "Average chosen CF (g)":         "chosen_cf_perceived",
    "Average chosen latency (s)":    "lat_mean",
    "P95 chosen latency (s)":        "lat_p95",
    "P99 chosen latency (s)":        "lat_p99",
    "Predicted SLO violation rate":  "slo_viol",
}


def parse_carbon_tasks_total(path: Path) -> tuple[float, int]:
    """Sum total_cf from the simulator-side CarbonLogger TASKS.csv,
    which includes migration carbon and matches the numbers used by
    summarize_rq1.py / summarize_rq2.py / summarize_rq6.py. Using
    this column keeps the latency table consistent with all other
    paper tables (Reviewer 03 1.1)."""
    total, n = 0.0, 0
    with path.open() as f:
        for r in csv.DictReader(f):
            try:
                total += float(r.get("total_cf", 0))
                n += 1
            except ValueError:
                pass
    return total, n


def parse_summary(path: Path) -> dict:
    metrics = {v: math.nan for v in PARSE_KEYS.values()}
    metrics["modes"] = {"LOCAL": 0, "OFFLOAD": 0, "COMPRESS_OFFLOAD": 0}
    in_modes = False
    with path.open() as f:
        for raw in f:
            line = raw.rstrip()
            if line.startswith("Mode distribution"):
                in_modes = True
                continue
            if in_modes:
                stripped = line.strip()
                if not stripped:
                    continue
                tokens = stripped.split()
                if tokens[0] in metrics["modes"] and len(tokens) >= 2:
                    try:
                        metrics["modes"][tokens[0]] = int(tokens[1])
                    except ValueError:
                        pass
                continue
            for prefix, key in PARSE_KEYS.items():
                if line.startswith(prefix):
                    try:
                        metrics[key] = float(line.split(":")[1].strip())
                    except (ValueError, IndexError):
                        pass
                    break
    return metrics


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("result_root", type=Path)
    args = ap.parse_args()
    if not args.result_root.exists():
        sys.exit(f"missing dir: {args.result_root}")

    per_policy = defaultdict(list)
    for rep_dir in sorted(args.result_root.glob("rep_*")):
        for summary in rep_dir.glob("COG_*_COG_SUMMARY.txt"):
            m = POLICY_RE.match(summary.name)
            if not m:
                continue
            metrics = parse_summary(summary)
            tasks_csv = rep_dir / summary.name.replace(
                "_COG_SUMMARY.txt", "_TASKS.csv")
            if tasks_csv.exists():
                t, n = parse_carbon_tasks_total(tasks_csv)
                metrics["raw_total_cf"] = t
                metrics["raw_n"] = n
            else:
                metrics["raw_total_cf"] = math.nan
                metrics["raw_n"] = 0
            per_policy[m.group(1)].append(metrics)

    if not per_policy:
        sys.exit("no summaries parsed")

    rows = []
    for policy, reps in sorted(per_policy.items()):
        # Per-rep mean carbon footprint based on simulator-recorded
        # CarbonLogger TASKS.csv (so the column matches RQ1/2/6 tables).
        cf = []
        for r in reps:
            if r.get("raw_n", 0) > 0:
                cf.append(r["raw_total_cf"] / r["raw_n"])
        lat = [r["lat_mean"] for r in reps if not math.isnan(r["lat_mean"])]
        p95 = [r["lat_p95"] for r in reps if not math.isnan(r["lat_p95"])]
        p99 = [r["lat_p99"] for r in reps if not math.isnan(r["lat_p99"])]
        slo = [r["slo_viol"] for r in reps if not math.isnan(r["slo_viol"])]
        modes_total = {"LOCAL": 0, "OFFLOAD": 0, "COMPRESS_OFFLOAD": 0}
        for r in reps:
            for k, v in r["modes"].items():
                modes_total[k] += v
        n_modes = sum(modes_total.values())
        pct = lambda k: 100.0 * modes_total[k] / n_modes if n_modes else math.nan
        rows.append({
            "policy": policy,
            "reps": len(reps),
            "chosen_cf_mg":   mean(cf) * 1000 if cf else math.nan,
            "chosen_cf_ci95": stderr95(cf) * 1000 if cf else math.nan,
            "lat_mean_s":     mean(lat) if lat else math.nan,
            "lat_p95_s":      mean(p95) if p95 else math.nan,
            "lat_p99_s":      mean(p99) if p99 else math.nan,
            "slo_viol_pct":   100.0 * mean(slo) if slo else math.nan,
            "mode_local_pct":    pct("LOCAL"),
            "mode_offload_pct":  pct("OFFLOAD"),
            "mode_compress_pct": pct("COMPRESS_OFFLOAD"),
        })

    out_csv = args.result_root / "latency_summary.csv"
    fields = list(rows[0].keys())
    with out_csv.open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=fields)
        w.writeheader()
        for r in rows:
            w.writerow(r)
    print(f"[main] wrote {out_csv}")
    print()
    print(f"{'policy':<32}{'CF (mg)':>10}{'avg lat':>10}"
          f"{'P95':>10}{'P99':>10}{'SLO%':>8}{'L/O/C %':>20}")
    print("-" * 100)
    for r in rows:
        print(f"{r['policy']:<32}"
              f"{r['chosen_cf_mg']:>10.4f}"
              f"{r['lat_mean_s']:>10.3f}"
              f"{r['lat_p95_s']:>10.3f}"
              f"{r['lat_p99_s']:>10.3f}"
              f"{r['slo_viol_pct']:>7.2f}%"
              f"  {r['mode_local_pct']:>4.0f}/"
              f"{r['mode_offload_pct']:>4.0f}/"
              f"{r['mode_compress_pct']:>4.0f}")


if __name__ == "__main__":
    main()
