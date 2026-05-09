#!/usr/bin/env python3
"""Summarise the CarbonCog RQ3 (temporal) run.

Reads each policy's COG_TASKS.csv from the run directory, bins decisions
by `--bin` seconds, and produces a tidy CSV with one row per
(policy, bin_start_s) cell containing:

    policy, bin_start_s, n_tasks,
    mode_local_pct, mode_offload_pct, mode_compress_pct,
    avg_wlan_cong, avg_ccd_score, avg_chosen_cf_g

Also prints a compact text-mode timeline for a quick sanity check.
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

POLICY_RE = re.compile(r"^COG_TWO_TIER_WITH_EO_(.+)_30DEV_COG_TASKS\.csv$")


def discover_policy_files(run_dir: Path):
    for f in sorted(run_dir.glob("COG_*_COG_TASKS.csv")):
        m = POLICY_RE.match(f.name)
        if m:
            yield m.group(1), f


def bin_decisions(path: Path, bin_seconds: int):
    bins: dict[int, dict] = defaultdict(lambda: {
        "n": 0,
        "local": 0,
        "offload": 0,
        "compress": 0,
        "wlan": 0.0,
        "ccd": [],
        "cf": 0.0,
    })
    with path.open() as f:
        for r in csv.DictReader(f):
            try:
                t = float(r["arrival_s"])
            except ValueError:
                continue
            b = int(t // bin_seconds) * bin_seconds
            cell = bins[b]
            cell["n"] += 1
            mode = r.get("mode", "")
            if mode == "LOCAL":
                cell["local"] += 1
            elif mode == "OFFLOAD":
                cell["offload"] += 1
            elif mode == "COMPRESS_OFFLOAD":
                cell["compress"] += 1
            try:
                cell["wlan"] += float(r["wlan_cong"])
            except ValueError:
                pass
            try:
                ccd = float(r["ccd_score"])
                if math.isfinite(ccd) and ccd < 1e10:
                    cell["ccd"].append(ccd)
            except ValueError:
                pass
            try:
                cell["cf"] += float(r["chosen_cf"])
            except ValueError:
                pass
    return bins


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("run_dir", type=Path,
                    help="Directory containing COG_*_COG_TASKS.csv files")
    ap.add_argument("--bin", type=int, default=30,
                    help="Bin width in seconds (default 30)")
    ap.add_argument("--output", type=Path, required=True,
                    help="Output summary CSV path")
    args = ap.parse_args()

    if not args.run_dir.exists():
        sys.exit(f"run_dir not found: {args.run_dir}")

    rows = []
    per_policy_bins: dict[str, dict[int, dict]] = {}
    for policy, path in discover_policy_files(args.run_dir):
        per_policy_bins[policy] = bin_decisions(path, args.bin)

    if not per_policy_bins:
        sys.exit("No COG_TASKS.csv files found.")

    all_bins = sorted({b for bins in per_policy_bins.values() for b in bins})
    for policy, bins in sorted(per_policy_bins.items()):
        for b in all_bins:
            cell = bins.get(b)
            if not cell or cell["n"] == 0:
                continue
            rows.append({
                "policy": policy,
                "bin_start_s": b,
                "n_tasks": cell["n"],
                "mode_local_pct": 100.0 * cell["local"] / cell["n"],
                "mode_offload_pct": 100.0 * cell["offload"] / cell["n"],
                "mode_compress_pct": 100.0 * cell["compress"] / cell["n"],
                "avg_wlan_cong": cell["wlan"] / cell["n"],
                "avg_ccd_score": mean(cell["ccd"]) if cell["ccd"] else math.nan,
                "avg_chosen_cf_g": cell["cf"] / cell["n"],
            })

    args.output.parent.mkdir(parents=True, exist_ok=True)
    with args.output.open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
        w.writeheader()
        for r in rows:
            w.writerow(r)
    print(f"[RQ3] wrote {args.output}")

    # Text-mode timeline: per policy, one row per bin showing congestion
    # bar, mode breakdown, and chosen CF.
    print()
    for policy in sorted(per_policy_bins):
        print(f"--- {policy} ---")
        print(f"{'time':>8} | {'cong':>6} | "
              f"{'L/O/C %':>14} | {'cf (mg)':>9}")
        bins = per_policy_bins[policy]
        for b in all_bins:
            cell = bins.get(b)
            if not cell or cell["n"] == 0:
                continue
            n = cell["n"]
            cong = cell["wlan"] / n
            bar = make_bar(cong, width=20)
            local = 100.0 * cell["local"] / n
            off = 100.0 * cell["offload"] / n
            comp = 100.0 * cell["compress"] / n
            cf_mg = (cell["cf"] / n) * 1000
            print(f"{b:>8} | {cong:>6.3f} {bar} "
                  f"L={local:>5.1f} O={off:>5.1f} C={comp:>5.1f} | {cf_mg:>9.4f}")
        print()


def make_bar(value: float, width: int = 20) -> str:
    n = int(round(value * width))
    n = max(0, min(width, n))
    return "[" + "#" * n + "." * (width - n) + "]"


if __name__ == "__main__":
    main()
