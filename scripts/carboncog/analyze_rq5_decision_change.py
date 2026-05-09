#!/usr/bin/env python3
"""RQ5 deeper-dive: per-task decision-change rate under noise.

For each policy that consumes the noisy congestion observation
(GREEDY, THRESHOLD, LYAPUNOV), compare the per-task action against
the same policy at sigma=0 (the "noise-free reference"). Reports:

    sigma, policy, n_tasks, decisions_changed_pct, mode_flip_pct,
    target_changed_pct, ccd_margin_p50, ccd_margin_p90

The script reads the COG_TASKS.csv files produced by
`run_rq5_noise_sweep.sh` (default location
`sim_results/carboncog_v2_rq5_noise/sigma_*/rep_*/`).

Output: <result_root>/decision_change_summary.csv plus a printed table.
"""

from __future__ import annotations

import argparse
import csv
import math
import re
from collections import defaultdict
from pathlib import Path
from statistics import mean

POLICY_RE = re.compile(r"^COG_TWO_TIER_WITH_EO_(.+)_30DEV_COG_TASKS\.csv$")
NOISE_SENSITIVE_POLICIES = (
    "CARBONCOG_GREEDY",
    "CARBONCOG_THRESHOLD",
    "CARBONCOG_LYAPUNOV",
)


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


def load_decisions(path: Path) -> dict[int, dict]:
    out = {}
    with path.open() as f:
        for r in csv.DictReader(f):
            try:
                tid = int(r["task_id"])
            except (KeyError, ValueError):
                continue
            try:
                ccd = float(r["ccd_score"])
            except (KeyError, ValueError):
                ccd = math.nan
            out[tid] = {
                "mode": r.get("mode", ""),
                "target_device_type": r.get("target_device_type", ""),
                "target_host": r.get("target_host", ""),
                "ccd_score": ccd,
            }
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("result_root", type=Path)
    args = ap.parse_args()
    if not args.result_root.exists():
        raise SystemExit(f"result_root not found: {args.result_root}")

    # Index: policy -> (sigma -> rep -> {task_id: decision})
    runs = defaultdict(lambda: defaultdict(dict))
    for sigma, rep, rep_dir in discover_runs(args.result_root):
        for csv_path in rep_dir.glob("COG_*_COG_TASKS.csv"):
            m = POLICY_RE.match(csv_path.name)
            if not m:
                continue
            policy = m.group(1)
            if policy not in NOISE_SENSITIVE_POLICIES:
                continue
            runs[policy][sigma][rep] = load_decisions(csv_path)

    rows = []
    for policy in sorted(runs):
        if 0.0 not in runs[policy]:
            print(f"  skip {policy}: no sigma=0 baseline")
            continue
        for sigma in sorted(runs[policy]):
            if sigma == 0.0:
                continue
            mode_flips = []
            target_changes = []
            margins = []
            for rep, decisions in runs[policy][sigma].items():
                # Use the same rep at sigma=0 if available, else rep=1.
                ref = (runs[policy][0.0].get(rep)
                       or next(iter(runs[policy][0.0].values()), {}))
                if not ref:
                    continue
                for tid, dec in decisions.items():
                    ref_dec = ref.get(tid)
                    if ref_dec is None:
                        continue
                    mode_flips.append(1 if dec["mode"] != ref_dec["mode"] else 0)
                    target_changes.append(
                        1 if (dec["target_device_type"]
                              != ref_dec["target_device_type"]
                              or dec["target_host"] != ref_dec["target_host"])
                        else 0)
                    if math.isfinite(dec.get("ccd_score", math.nan)):
                        margins.append(abs(dec["ccd_score"] - 1.0))

            if not mode_flips:
                continue
            margins_sorted = sorted(margins) if margins else [math.nan]
            def pct(values, p):
                idx = max(0, min(len(values) - 1,
                                  int(round(p / 100.0 * (len(values) - 1)))))
                return values[idx]

            rows.append({
                "policy": policy,
                "sigma": sigma,
                "n_tasks": len(mode_flips),
                "decisions_changed_pct": 100.0 * mean(mode_flips
                                                     + target_changes) / 1.0,
                "mode_flip_pct": 100.0 * mean(mode_flips),
                "target_changed_pct": 100.0 * mean(target_changes),
                "ccd_margin_p50": pct(margins_sorted, 50.0),
                "ccd_margin_p90": pct(margins_sorted, 90.0),
            })

    if not rows:
        raise SystemExit("No comparable runs found.")

    out_csv = args.result_root / "decision_change_summary.csv"
    fields = list(rows[0].keys())
    with out_csv.open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=fields)
        w.writeheader()
        for r in rows:
            w.writerow(r)
    print(f"[RQ5+] wrote {out_csv}")

    print()
    print(f"{'policy':<22} {'sigma':>6} {'n':>6} "
          f"{'mode flip %':>13} {'target chg %':>14}")
    print("-" * 65)
    for r in rows:
        print(f"{r['policy']:<22} {r['sigma']:>6.2f} {r['n_tasks']:>6d} "
              f"{r['mode_flip_pct']:>12.2f}% {r['target_changed_pct']:>13.2f}%")


if __name__ == "__main__":
    main()
