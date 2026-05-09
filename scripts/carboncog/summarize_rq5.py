#!/usr/bin/env python3
"""Summarise the CarbonCog RQ5 (congestion-observation noise) sweep.

Output CSV schema (one row per (noise_sigma, policy)):
    noise_sigma, policy, reps, raw_avg_cf_g,
    delta_vs_zero_pct (only for noisy rows),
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
from statistics import mean

POLICY_RE = re.compile(r"^COG_TWO_TIER_WITH_EO_(.+)_30DEV_COG_SUMMARY\.txt$")


def discover_runs(root: Path):
    for sigma_dir in sorted(root.glob("sigma_*")):
        try:
            sigma = float(sigma_dir.name.replace("sigma_", ""))
        except ValueError:
            continue
        for rep_dir in sorted(sigma_dir.glob("rep_*")):
            try:
                rep = int(rep_dir.name.replace("rep_", ""))
            except ValueError:
                continue
            yield sigma, rep, rep_dir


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
            "modes": cog["modes"],
            "raw_total_cf": raw_total,
            "raw_n": raw_n,
        })
    return rows


def aggregate(per_cell):
    rows_by_key = {}
    for (sigma, policy), entries in per_cell.items():
        if not entries:
            continue
        decisions = [e["decisions"] for e in entries]
        raw_total = [e["raw_total_cf"] for e in entries
                     if not math.isnan(e["raw_total_cf"])]
        raw_n = [e["raw_n"] for e in entries if e["raw_n"] > 0]
        modes_total = {"LOCAL": 0, "OFFLOAD": 0, "COMPRESS_OFFLOAD": 0}
        for e in entries:
            for k, v in e["modes"].items():
                modes_total[k] += v
        n_modes = sum(modes_total.values())
        pct = lambda k: (100.0 * modes_total[k] / n_modes) if n_modes else math.nan
        rows_by_key[(sigma, policy)] = {
            "noise_sigma": sigma,
            "policy": policy,
            "reps": len(entries),
            "tasks_mean": mean(decisions) if decisions else math.nan,
            "raw_total_cf_g": mean(raw_total) if raw_total else math.nan,
            "raw_avg_cf_g": (mean(raw_total) / mean(raw_n))
                            if raw_total and raw_n else math.nan,
            "mode_local_pct": pct("LOCAL"),
            "mode_offload_pct": pct("OFFLOAD"),
            "mode_compress_pct": pct("COMPRESS_OFFLOAD"),
        }

    # Compute delta vs sigma=0.
    for (sigma, policy), row in rows_by_key.items():
        base = rows_by_key.get((0.0, policy))
        if (base
                and not math.isnan(row["raw_avg_cf_g"])
                and not math.isnan(base["raw_avg_cf_g"])
                and base["raw_avg_cf_g"] > 0):
            row["delta_vs_zero_pct"] = (
                100.0 * (row["raw_avg_cf_g"] - base["raw_avg_cf_g"])
                / base["raw_avg_cf_g"]
            )
        else:
            row["delta_vs_zero_pct"] = math.nan
    return rows_by_key


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("result_root", type=Path)
    args = ap.parse_args()
    if not args.result_root.exists():
        sys.exit(f"result_root not found: {args.result_root}")

    per_cell = defaultdict(list)
    for sigma, rep, out_dir in discover_runs(args.result_root):
        for entry in collect_cell(out_dir):
            per_cell[(sigma, entry["policy"])].append(entry)

    rows_by_key = aggregate(per_cell)
    rows = sorted(rows_by_key.values(),
                  key=lambda r: (r["policy"], r["noise_sigma"]))
    if not rows:
        sys.exit("No rows assembled.")

    fields = list(rows[0].keys())
    summary_csv = args.result_root / "summary.csv"
    with summary_csv.open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=fields)
        w.writeheader()
        for r in rows:
            w.writerow(r)
    print(f"[RQ5] wrote {summary_csv}")

    print()
    print("RQ5 robustness: raw avg CF mg vs noise sigma "
          "(delta vs sigma=0 in parens)")
    policies = sorted({r["policy"] for r in rows})
    sigmas = sorted({r["noise_sigma"] for r in rows})
    header = "sigma | " + " | ".join(f"{p:<32}" for p in policies)
    print(header)
    print("-" * len(header))
    for s in sigmas:
        cells = []
        for p in policies:
            row = rows_by_key.get((s, p))
            if row and not math.isnan(row["raw_avg_cf_g"]):
                mg = row["raw_avg_cf_g"] * 1000
                d = row["delta_vs_zero_pct"]
                cells.append(f"{mg:>6.4f} mg ({d:+5.1f}%)")
            else:
                cells.append(f"{'-':<32}")
        print(f"{s:<5.2f} | " + " | ".join(cells))


if __name__ == "__main__":
    main()
