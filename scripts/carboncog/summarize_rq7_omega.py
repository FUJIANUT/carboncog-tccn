#!/usr/bin/env python3
"""Summarise the CarbonCog RQ7 (omega_u sensitivity) sweep.

Reuses the same parsing helpers as summarize_rq2.py; treats omega_u
as the row variable.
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
    for omega_dir in sorted(root.glob("omega_*")):
        try:
            omega = float(omega_dir.name.replace("omega_", ""))
        except ValueError:
            continue
        for rep_dir in sorted(omega_dir.glob("rep_*")):
            try:
                rep = int(rep_dir.name.replace("rep_", ""))
            except ValueError:
                continue
            yield omega, rep, rep_dir


def parse_carbon_tasks(path: Path) -> tuple[float, int]:
    total, n = 0.0, 0
    with path.open() as f:
        for r in csv.DictReader(f):
            try:
                total += float(r.get("total_cf", 0))
                n += 1
            except ValueError:
                pass
    return total, n


def collect_cell(out_dir: Path) -> list[dict]:
    rows = []
    for cog_summary in sorted(out_dir.glob("COG_*_COG_SUMMARY.txt")):
        m = POLICY_RE.match(cog_summary.name)
        if not m:
            continue
        policy = m.group(1)
        tasks_csv = out_dir / cog_summary.name.replace(
            "_COG_SUMMARY.txt", "_TASKS.csv")
        if tasks_csv.exists():
            raw_total, raw_n = parse_carbon_tasks(tasks_csv)
        else:
            raw_total, raw_n = math.nan, 0
        rows.append({
            "policy": policy,
            "raw_total_cf": raw_total,
            "raw_n": raw_n,
        })
    return rows


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("result_root", type=Path)
    args = ap.parse_args()

    per_cell = defaultdict(list)
    for omega, rep, out_dir in discover_runs(args.result_root):
        for entry in collect_cell(out_dir):
            per_cell[(omega, entry["policy"])].append(entry)

    rows = []
    for (omega, policy), entries in sorted(per_cell.items()):
        if not entries:
            continue
        raw_total = [e["raw_total_cf"] for e in entries
                     if not math.isnan(e["raw_total_cf"])]
        raw_n = [e["raw_n"] for e in entries if e["raw_n"] > 0]
        per_run = [t / n for t, n in zip(raw_total, raw_n)]
        rows.append({
            "omega_u": omega,
            "policy": policy,
            "reps": len(entries),
            "raw_avg_cf_g": mean(per_run) if per_run else math.nan,
            "raw_avg_cf_ci95": stderr95(per_run) if per_run else math.nan,
        })

    if not rows:
        sys.exit("No rows assembled.")
    fields = list(rows[0].keys())
    out_csv = args.result_root / "summary.csv"
    with out_csv.open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=fields)
        w.writeheader()
        for r in rows:
            w.writerow(r)
    print(f"[RQ7] wrote {out_csv}")

    print()
    print("RQ7 omega_u sensitivity (raw avg CF mg, 95% CI):")
    policies = sorted({r["policy"] for r in rows})
    omegas = sorted({r["omega_u"] for r in rows})
    header = "omega | " + " | ".join(f"{p:<26}" for p in policies)
    print(header)
    print("-" * len(header))
    for o in omegas:
        cells = []
        for p in policies:
            row = next((r for r in rows
                        if r["omega_u"] == o and r["policy"] == p), None)
            if row and not math.isnan(row["raw_avg_cf_g"]):
                mg = row["raw_avg_cf_g"] * 1000
                ci = row["raw_avg_cf_ci95"] * 1000
                cells.append(f"{mg:>6.3f}±{ci:>4.2f} mg{'':<8}")
            else:
                cells.append(f"{'-':<26}")
        print(f"{o:<5.2f} | " + " | ".join(cells))


if __name__ == "__main__":
    main()
