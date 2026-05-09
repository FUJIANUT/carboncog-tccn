#!/usr/bin/env python3
"""Summarise the CarbonCog RQ4 (compress ablation) sweep.

Output CSV schema (one row per (compress, data_scale, policy)):
    compress, data_scale, policy, reps,
    raw_avg_cf_g, mode_local_pct, mode_offload_pct, mode_compress_pct,
    delta_vs_compress_on_pct  (only meaningful for compress=off rows)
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
    for compress_dir in sorted(root.glob("compress_*")):
        compress = compress_dir.name.replace("compress_", "")
        for scale_dir in sorted(compress_dir.glob("scale_*")):
            try:
                scale = float(scale_dir.name.replace("scale_", ""))
            except ValueError:
                continue
            for rep_dir in sorted(scale_dir.glob("rep_*")):
                try:
                    rep = int(rep_dir.name.replace("rep_", ""))
                except ValueError:
                    continue
                yield compress, scale, rep, rep_dir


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


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("result_root", type=Path)
    args = ap.parse_args()
    if not args.result_root.exists():
        sys.exit(f"result_root not found: {args.result_root}")

    per_cell: dict[tuple[str, float, str], list[dict]] = defaultdict(list)
    for compress, scale, rep, out_dir in discover_runs(args.result_root):
        for entry in collect_cell(out_dir):
            per_cell[(compress, scale, entry["policy"])].append(entry)

    # First pass: aggregate raw metrics.
    rows_by_key = {}
    for (compress, scale, policy), entries in per_cell.items():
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
        rows_by_key[(compress, scale, policy)] = {
            "compress": compress,
            "data_scale": scale,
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

    # Second pass: compute delta vs compress=on (baseline).
    for (compress, scale, policy), row in rows_by_key.items():
        if compress == "off":
            base = rows_by_key.get(("on", scale, policy))
            if (base
                    and not math.isnan(row["raw_avg_cf_g"])
                    and not math.isnan(base["raw_avg_cf_g"])
                    and base["raw_avg_cf_g"] > 0):
                row["delta_vs_compress_on_pct"] = (
                    100.0 * (row["raw_avg_cf_g"] - base["raw_avg_cf_g"])
                    / base["raw_avg_cf_g"]
                )
            else:
                row["delta_vs_compress_on_pct"] = math.nan
        else:
            row["delta_vs_compress_on_pct"] = 0.0

    # Write CSV.
    rows = sorted(rows_by_key.values(),
                  key=lambda r: (r["compress"], r["data_scale"], r["policy"]))
    if not rows:
        sys.exit("No rows assembled.")

    fields = list(rows[0].keys())
    summary_csv = args.result_root / "summary.csv"
    with summary_csv.open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=fields)
        w.writeheader()
        for r in rows:
            w.writerow(r)
    print(f"[RQ4] wrote {summary_csv}")

    # Print compact comparison: only cognitive policies.
    print()
    print("RQ4 ablation: cognitive policies, raw avg CF mg "
          "(compress_on  ->  compress_off,  delta%)")
    cog_policies = sorted({r["policy"] for r in rows
                           if r["policy"].startswith("CARBONCOG_GREEDY")
                           or r["policy"].startswith("CARBONCOG_THRESHOLD")
                           or r["policy"].startswith("CARBONCOG_LYAPUNOV")})
    scales = sorted({r["data_scale"] for r in rows})
    header = "scale | " + " | ".join(f"{p:<32}" for p in cog_policies)
    print(header)
    print("-" * len(header))
    for s in scales:
        cells = []
        for p in cog_policies:
            on = rows_by_key.get(("on", s, p))
            off = rows_by_key.get(("off", s, p))
            if on and off and not math.isnan(on["raw_avg_cf_g"]):
                on_mg = on["raw_avg_cf_g"] * 1000
                off_mg = off["raw_avg_cf_g"] * 1000
                delta = off["delta_vs_compress_on_pct"]
                cells.append(f"{on_mg:>5.3f} -> {off_mg:>5.3f}  ({delta:+5.1f}%)")
            else:
                cells.append(f"{'-':<32}")
        print(f"{s:<5} | " + " | ".join(cells))


if __name__ == "__main__":
    main()
