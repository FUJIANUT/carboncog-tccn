#!/usr/bin/env python3
"""Summarise the alpha / beta / P_link sensitivity sweep into a tidy
CSV with one row per (alpha, beta, P_link, policy) cell."""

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
    for cell in sorted(root.glob("a_*")):
        m = re.match(r"a_([\d.]+)_b_([\d.]+)_p_([\d.]+)", cell.name)
        if not m:
            continue
        alpha, beta, p = (float(m.group(i)) for i in (1, 2, 3))
        for rep_dir in sorted(cell.glob("rep_*")):
            try:
                rep = int(rep_dir.name.replace("rep_", ""))
            except ValueError:
                continue
            yield alpha, beta, p, rep, rep_dir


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


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("result_root", type=Path)
    args = ap.parse_args()

    per_cell = defaultdict(list)
    for alpha, beta, p, rep, rep_dir in discover_runs(args.result_root):
        for cog_summary in rep_dir.glob("COG_*_COG_SUMMARY.txt"):
            m = POLICY_RE.match(cog_summary.name)
            if not m:
                continue
            policy = m.group(1)
            tasks_csv = rep_dir / cog_summary.name.replace(
                "_COG_SUMMARY.txt", "_TASKS.csv")
            if tasks_csv.exists():
                t, n = parse_carbon_tasks(tasks_csv)
            else:
                t, n = math.nan, 0
            per_cell[(alpha, beta, p, policy)].append({
                "raw_total_cf": t, "raw_n": n,
            })

    rows = []
    for (alpha, beta, p, policy), entries in sorted(per_cell.items()):
        per_run = [e["raw_total_cf"] / e["raw_n"]
                   for e in entries if e["raw_n"] > 0]
        if not per_run:
            continue
        rows.append({
            "alpha": alpha, "beta": beta, "p_link_wlan": p,
            "policy": policy,
            "reps": len(per_run),
            "raw_avg_cf_g": mean(per_run),
            "raw_avg_cf_ci95": stderr95(per_run),
        })

    if not rows:
        sys.exit("no rows assembled")
    out_csv = args.result_root / "summary.csv"
    fields = list(rows[0].keys())
    with out_csv.open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=fields)
        w.writeheader()
        for r in rows:
            w.writerow(r)
    print(f"[alpha-beta] wrote {out_csv}")
    print()
    keys = sorted({(r["alpha"], r["beta"], r["p_link_wlan"]) for r in rows})
    print(f"{'alpha':>6} {'beta':>6} {'P_link':>7} | "
          f"{'Oblivious mg':>14} {'Greedy mg':>11} {'Cog vs Obl.':>13}")
    print("-" * 80)
    for alpha, beta, p in keys:
        obl = next((r for r in rows if r["alpha"] == alpha
                    and r["beta"] == beta and r["p_link_wlan"] == p
                    and r["policy"] == "CARBONCOG_NETWORK_OBLIVIOUS"), None)
        gre = next((r for r in rows if r["alpha"] == alpha
                    and r["beta"] == beta and r["p_link_wlan"] == p
                    and r["policy"] == "CARBONCOG_GREEDY"), None)
        if obl and gre:
            obl_mg = obl["raw_avg_cf_g"] * 1000
            gre_mg = gre["raw_avg_cf_g"] * 1000
            sav = 100.0 * (obl_mg - gre_mg) / obl_mg
            print(f"{alpha:>6.2f} {beta:>6.2f} {p:>7.2f} | "
                  f"{obl_mg:>11.3f}    {gre_mg:>8.3f}    {sav:>+9.1f}%")


if __name__ == "__main__":
    main()
