#!/usr/bin/env python3
"""Summarise the CarbonCog RQ2 (congestion-baseline) sweep.

Reads the per-cell COG_TASKS.csv files produced by
`run_rq2_congestion_sweep.sh` and emits a tidy
<result_root>/summary.csv with one row per (congestion_baseline, policy)
cell, averaged across repetitions.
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


def discover_runs(root: Path):
    for cong_dir in sorted(root.glob("cong_*")):
        try:
            cong = float(cong_dir.name.replace("cong_", ""))
        except ValueError:
            continue
        for rep_dir in sorted(cong_dir.glob("rep_*")):
            try:
                rep = int(rep_dir.name.replace("rep_", ""))
            except ValueError:
                continue
            yield cong, rep, rep_dir


def parse_cog_summary(path: Path) -> dict:
    metrics = {"decisions": 0, "ccd_mean": math.nan, "ccd_gt1": math.nan,
               "wlan_cong": math.nan, "chosen_cf": math.nan}
    modes = {"LOCAL": 0, "OFFLOAD": 0, "COMPRESS_OFFLOAD": 0}
    with path.open() as f:
        in_modes = False
        for line in f:
            line = line.rstrip()
            if line.startswith("Decisions logged"):
                metrics["decisions"] = int(line.split(":")[1].strip())
            elif line.startswith("Average CCD score"):
                metrics["ccd_mean"] = float(line.split(":")[1].strip())
            elif line.startswith("CCD>1 fraction"):
                metrics["ccd_gt1"] = float(line.split(":")[1].strip())
            elif line.startswith("Average WLAN congestion"):
                metrics["wlan_cong"] = float(line.split(":")[1].strip())
            elif line.startswith("Average chosen CF"):
                metrics["chosen_cf"] = float(line.split(":")[1].strip())
            elif line.startswith("Mode distribution"):
                in_modes = True
            elif in_modes:
                line = line.strip()
                if not line:
                    continue
                tokens = line.split()
                if tokens[0] in modes and len(tokens) >= 2:
                    try:
                        modes[tokens[0]] = int(tokens[1])
                    except ValueError:
                        pass
    return {**metrics, "modes": modes}


def parse_carbon_tasks(path: Path) -> tuple[float, int]:
    total, n = 0.0, 0
    with path.open() as f:
        for row in csv.DictReader(f):
            try:
                total += float(row.get("total_cf", 0))
                n += 1
            except ValueError:
                continue
    return total, n


def collect_cell(out_dir: Path) -> list[dict]:
    rows = []
    for cog_summary in sorted(out_dir.glob("COG_*_COG_SUMMARY.txt")):
        m = POLICY_RE.match(cog_summary.name)
        if not m:
            continue
        policy = m.group(1)
        cog = parse_cog_summary(cog_summary)
        tasks_csv = out_dir / cog_summary.name.replace(
            "_COG_SUMMARY.txt", "_TASKS.csv")
        if tasks_csv.exists():
            raw_total, raw_n = parse_carbon_tasks(tasks_csv)
        else:
            raw_total, raw_n = math.nan, 0
        rows.append({
            "policy": policy,
            "decisions": cog["decisions"],
            "ccd_mean": cog["ccd_mean"],
            "ccd_gt1": cog["ccd_gt1"],
            "wlan_cong": cog["wlan_cong"],
            "chosen_cf": cog["chosen_cf"],
            "modes": cog["modes"],
            "raw_total_cf": raw_total,
            "raw_n": raw_n,
        })
    return rows


def aggregate(per_cell):
    out = []
    for (cong, policy), entries in sorted(per_cell.items()):
        if not entries:
            continue
        decisions = [e["decisions"] for e in entries]
        chosen_cf = [e["chosen_cf"] for e in entries if not math.isnan(e["chosen_cf"])]
        ccd_mean = [e["ccd_mean"] for e in entries if not math.isnan(e["ccd_mean"])]
        ccd_gt1 = [e["ccd_gt1"] for e in entries if not math.isnan(e["ccd_gt1"])]
        wlan = [e["wlan_cong"] for e in entries if not math.isnan(e["wlan_cong"])]
        raw_total = [e["raw_total_cf"] for e in entries if not math.isnan(e["raw_total_cf"])]
        raw_n = [e["raw_n"] for e in entries if e["raw_n"] > 0]
        per_run_avg = [t / n for t, n in zip(raw_total, raw_n)]
        modes_total = {"LOCAL": 0, "OFFLOAD": 0, "COMPRESS_OFFLOAD": 0}
        for e in entries:
            for k, v in e["modes"].items():
                modes_total[k] += v
        n_modes = sum(modes_total.values())
        pct = lambda k: (100.0 * modes_total[k] / n_modes) if n_modes else math.nan
        out.append({
            "congestion_baseline": cong,
            "policy": policy,
            "reps": len(entries),
            "tasks_mean": mean(decisions) if decisions else math.nan,
            "chosen_cf_mean_g": mean(chosen_cf) if chosen_cf else math.nan,
            "ccd_mean": mean(ccd_mean) if ccd_mean else math.nan,
            "ccd_gt1_mean": mean(ccd_gt1) if ccd_gt1 else math.nan,
            "wlan_cong_mean": mean(wlan) if wlan else math.nan,
            "mode_local_pct": pct("LOCAL"),
            "mode_offload_pct": pct("OFFLOAD"),
            "mode_compress_pct": pct("COMPRESS_OFFLOAD"),
            "raw_total_cf_g": mean(raw_total) if raw_total else math.nan,
            "raw_avg_cf_g": mean(per_run_avg) if per_run_avg else math.nan,
            "raw_avg_cf_ci95": stderr95(per_run_avg) if per_run_avg else math.nan,
        })
    return out


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("result_root", type=Path)
    args = parser.parse_args()
    if not args.result_root.exists():
        sys.exit(f"result_root not found: {args.result_root}")

    per_cell = defaultdict(list)
    for cong, rep, out_dir in discover_runs(args.result_root):
        for entry in collect_cell(out_dir):
            per_cell[(cong, entry["policy"])].append(entry)

    rows = aggregate(per_cell)
    if not rows:
        sys.exit("No runs collected.")

    fields = list(rows[0].keys())
    summary_csv = args.result_root / "summary.csv"
    with summary_csv.open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=fields)
        w.writeheader()
        for r in rows:
            w.writerow(r)
    print(f"[RQ2] wrote {summary_csv}")

    print()
    print("RQ2 summary (raw avg CF per task by congestion x policy, mg):")
    policies = sorted({r["policy"] for r in rows})
    congs = sorted({r["congestion_baseline"] for r in rows})
    header = "cong   | " + " | ".join(f"{p:<28}" for p in policies)
    print(header)
    print("-" * len(header))
    for c in congs:
        cells = []
        for p in policies:
            match = next((r for r in rows
                          if r["congestion_baseline"] == c and r["policy"] == p), None)
            if match and not math.isnan(match["raw_avg_cf_g"]):
                cells.append(f"{match['raw_avg_cf_g']*1e3:>8.4f} mg{'':<17}")
            else:
                cells.append(f"{'-':<28}")
        print(f"{c:<6.2f} | " + " | ".join(cells))


if __name__ == "__main__":
    main()
