#!/usr/bin/env python3
"""Compute SD and Wilcoxon signed-rank p-values for the headline
comparisons reported in the manuscript (Reviewer 4 M3 + M4).

Reads per-rep CarbonLogger TASKS.csv files for the main-default
sweep (5 seeds, 10 policies) and emits:

  * per-policy mean, SD, 95% CI half-width on per-task CF (mg)
  * Wilcoxon signed-rank p-values for the three headline pairs
      (CarbonCog-Greedy vs Network-Oblivious)
      (CarbonCog-Greedy vs Always-Local)
      (CarbonCog-Greedy vs CarbonCog-Lyapunov)

Falls back to pure-Python implementations if scipy is unavailable.
"""

from __future__ import annotations

import argparse
import csv
import math
import re
from pathlib import Path
from statistics import mean, pstdev, stdev

POLICY_RE = re.compile(r"^COG_TWO_TIER_WITH_EO_CARBONCOG_(.+)_30DEV_TASKS\.csv$")


def per_rep_avg_cf_mg(rep_dir: Path) -> dict:
    """Return {policy: avg per-task CF (mg)} for one rep."""
    out = {}
    for f in rep_dir.glob("COG_TWO_TIER_WITH_EO_CARBONCOG_*_30DEV_TASKS.csv"):
        m = POLICY_RE.match(f.name)
        if not m:
            continue
        policy = m.group(1)
        total, n = 0.0, 0
        with f.open() as fh:
            for r in csv.DictReader(fh):
                try:
                    total += float(r.get("total_cf", 0))
                    n += 1
                except ValueError:
                    pass
        if n:
            out[policy] = (total / n) * 1000.0  # mg
    return out


def stderr95(values):
    n = len(values)
    if n < 2:
        return 0.0
    return 1.96 * pstdev(values) / (n ** 0.5)


def wilcoxon_signed_rank(x, y):
    """Two-sided Wilcoxon signed-rank test (small-n exact).

    Returns (W, p). For n <= 10 we enumerate all 2^n sign assignments
    of the absolute differences and count how many give |W'| >= |W|.
    """
    diffs = [a - b for a, b in zip(x, y) if a - b != 0.0]
    n = len(diffs)
    if n == 0:
        return 0.0, 1.0
    abs_diffs = sorted([(abs(d), 1 if d > 0 else -1) for d in diffs])
    # Average ranks for ties on |d|.
    ranks = [0.0] * n
    i = 0
    while i < n:
        j = i
        while j + 1 < n and abs_diffs[j + 1][0] == abs_diffs[i][0]:
            j += 1
        avg_rank = 0.5 * (i + 1 + j + 1)
        for k in range(i, j + 1):
            ranks[k] = avg_rank
        i = j + 1
    w_obs = sum(r * sign for r, (_, sign) in zip(ranks, abs_diffs))

    # Exact enumeration of sign assignments.
    from itertools import product
    count_ge = 0
    total = 0
    for signs in product([-1, 1], repeat=n):
        w = sum(r * s for r, s in zip(ranks, signs))
        if abs(w) >= abs(w_obs):
            count_ge += 1
        total += 1
    p = count_ge / total
    return w_obs, p


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("result_root", type=Path,
                    default=Path("sim_results/carboncog_v3_main_default"),
                    nargs="?")
    args = ap.parse_args()
    if not args.result_root.exists():
        raise SystemExit(f"missing dir: {args.result_root}")

    per_policy_per_rep: dict[str, list[float]] = {}
    rep_dirs = sorted(args.result_root.glob("rep_*"))
    for rd in rep_dirs:
        for pol, cf in per_rep_avg_cf_mg(rd).items():
            per_policy_per_rep.setdefault(pol, []).append(cf)

    print(f"# Source: {args.result_root}  ({len(rep_dirs)} reps)")
    print()
    print(f"{'Policy':<18} {'mean (mg)':>11} {'SD':>8}"
          f" {'95% CI':>9} {'reps':>5}")
    print("-" * 55)
    for pol in sorted(per_policy_per_rep):
        v = per_policy_per_rep[pol]
        m = mean(v)
        sd = stdev(v) if len(v) >= 2 else 0.0
        ci = stderr95(v)
        print(f"{pol:<18} {m:>11.4f} {sd:>8.4f} {ci:>9.4f} {len(v):>5}")

    print()
    print("# Wilcoxon signed-rank tests (per-rep paired)")
    pairs = [
        ("GREEDY", "NETWORK_OBLIVIOUS"),
        ("GREEDY", "ALWAYS_LOCAL"),
        ("GREEDY", "LYAPUNOV"),
        ("GREEDY", "THRESHOLD"),
        ("GREEDY", "ORACLE"),
    ]
    print(f"{'A':<10} {'B':<20} {'W':>6} {'p (two-sided)':>15}")
    print("-" * 55)
    for a, b in pairs:
        if a not in per_policy_per_rep or b not in per_policy_per_rep:
            continue
        x = per_policy_per_rep[a]
        y = per_policy_per_rep[b]
        # Pair by rep index.
        n = min(len(x), len(y))
        w, p = wilcoxon_signed_rank(x[:n], y[:n])
        print(f"{a:<10} {b:<20} {w:>6.1f} {p:>15.4f}")


if __name__ == "__main__":
    main()
