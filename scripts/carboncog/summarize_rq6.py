#!/usr/bin/env python3
"""Summarise the CarbonCog RQ6 (user-grid region) sweep.

Output CSV schema (one row per (user_region, policy)):
    user_region, policy, reps, raw_avg_cf_g, ccd_gt1_mean,
    mode_local_pct, mode_offload_pct, mode_compress_pct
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
    for region_dir in sorted(root.glob("region_*")):
        region = region_dir.name.replace("region_", "")
        for rep_dir in sorted(region_dir.glob("rep_*")):
            try:
                rep = int(rep_dir.name.replace("rep_", ""))
            except ValueError:
                continue
            yield region, rep, rep_dir


def parse_cog_summary(path: Path) -> dict:
    metrics = {"decisions": 0, "ccd_mean": math.nan,
               "ccd_gt1": math.nan, "wlan_cong": math.nan,
               "chosen_cf": math.nan}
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
            "ccd_gt1": cog["ccd_gt1"],
            "modes": cog["modes"],
            "raw_total_cf": raw_total,
            "raw_n": raw_n,
        })
    return rows


def aggregate(per_cell):
    out = []
    for (region, policy), entries in per_cell.items():
        if not entries:
            continue
        decisions = [e["decisions"] for e in entries]
        ccd_gt1 = [e["ccd_gt1"] for e in entries if not math.isnan(e["ccd_gt1"])]
        raw_total = [e["raw_total_cf"] for e in entries
                     if not math.isnan(e["raw_total_cf"])]
        raw_n = [e["raw_n"] for e in entries if e["raw_n"] > 0]
        per_run_avg = [t / n for t, n in zip(raw_total, raw_n)]
        modes_total = {"LOCAL": 0, "OFFLOAD": 0, "COMPRESS_OFFLOAD": 0}
        for e in entries:
            for k, v in e["modes"].items():
                modes_total[k] += v
        n_modes = sum(modes_total.values())
        pct = lambda k: (100.0 * modes_total[k] / n_modes) if n_modes else math.nan
        out.append({
            "user_region": region,
            "policy": policy,
            "reps": len(entries),
            "tasks_mean": mean(decisions) if decisions else math.nan,
            "raw_total_cf_g": mean(raw_total) if raw_total else math.nan,
            "raw_avg_cf_g": mean(per_run_avg) if per_run_avg else math.nan,
            "raw_avg_cf_ci95": stderr95(per_run_avg) if per_run_avg else math.nan,
            "ccd_gt1_mean": mean(ccd_gt1) if ccd_gt1 else math.nan,
            "mode_local_pct": pct("LOCAL"),
            "mode_offload_pct": pct("OFFLOAD"),
            "mode_compress_pct": pct("COMPRESS_OFFLOAD"),
        })
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("result_root", type=Path)
    args = ap.parse_args()
    if not args.result_root.exists():
        sys.exit(f"result_root not found: {args.result_root}")

    per_cell = defaultdict(list)
    for region, rep, out_dir in discover_runs(args.result_root):
        for entry in collect_cell(out_dir):
            per_cell[(region, entry["policy"])].append(entry)

    rows = aggregate(per_cell)
    if not rows:
        sys.exit("No rows assembled.")
    rows.sort(key=lambda r: (r["user_region"], r["policy"]))
    fields = list(rows[0].keys())
    summary_csv = args.result_root / "summary.csv"
    with summary_csv.open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=fields)
        w.writeheader()
        for r in rows:
            w.writerow(r)
    print(f"[RQ6] wrote {summary_csv}")

    print()
    print("RQ6 user-grid sweep: raw avg CF mg, CCD>1 fraction, modes")
    policies = sorted({r["policy"] for r in rows})
    regions = sorted({r["user_region"] for r in rows})
    print(f"{'region':<14} {'policy':<32} {'cf (mg)':>9} {'ccd>1':>7} "
          f"{'L%':>5} {'O%':>5} {'C%':>5}")
    print("-" * 84)
    for region in regions:
        for policy in policies:
            row = next((r for r in rows
                        if r["user_region"] == region
                        and r["policy"] == policy), None)
            if row:
                mg = row["raw_avg_cf_g"] * 1000
                ccd = row["ccd_gt1_mean"] * 100
                print(f"{region:<14} {policy:<32} {mg:>9.4f} "
                      f"{ccd:>6.1f}% "
                      f"{row['mode_local_pct']:>4.0f}% "
                      f"{row['mode_offload_pct']:>4.0f}% "
                      f"{row['mode_compress_pct']:>4.0f}%")
        print()


if __name__ == "__main__":
    main()
