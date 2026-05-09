#!/usr/bin/env python3
"""Generate camera-ready figures for the CarbonCog paper.

Reads the per-RQ summary.csv files produced by the sweep summarisers
and emits PNG + PDF figures into <out_dir> (default paper3/figures/).

Figures produced:
  fig_rq1_ccd_crossover.{png,pdf}   - Cog vs Oblivious vs Local across data scale
  fig_rq2_congestion.{png,pdf}      - Cog vs Oblivious as congestion grows
  fig_rq3_temporal.{png,pdf}        - Stacked mode share + congestion line over time
  fig_rq4_compress_ablation.{png,pdf} - Compression delta per cognitive policy
  fig_rq5_noise_robustness.{png,pdf} - Cog CF stable vs noise sigma
  fig_rq6_user_grid.{png,pdf}       - Bar chart of CF by user region x policy

Each figure also embeds the underlying CSV path in the filename log so
the camera-ready editor can trace any number back to its source.
"""

from __future__ import annotations

import argparse
import csv
import math
from pathlib import Path

import matplotlib

matplotlib.use("Agg")  # headless rendering
import matplotlib.pyplot as plt

PROJECT_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_OUT = PROJECT_ROOT / "paper3" / "figures"

POLICY_PRETTY = {
    "CARBONCOG_NETWORK_OBLIVIOUS": "Network-Oblivious",
    "CARBONCOG_GREEDY": "CarbonCog-Greedy",
    "CARBONCOG_LYAPUNOV": "CarbonCog-Lyapunov",
    "CARBONCOG_THRESHOLD": "CarbonCog-Threshold",
    "CARBONCOG_ALWAYS_LOCAL": "Always-Local",
    "CARBONCOG_ALWAYS_OFFLOAD": "Always-Offload",
    "CARBONCOG_ORACLE": "Perfect-Sensing Greedy",
    "CARBONCOG_ENERGY_AWARE": "Energy-Aware",
    "CARBONCOG_FIXED_COMM": "Fixed-Comm",
    "CARBONCOG_LATENCY_AWARE": "Latency-Aware",
    "CARBONCOG_AVG_CONG": "Avg-Congestion",
}

# Consistent colour palette across figures.
POLICY_COLORS = {
    "CARBONCOG_NETWORK_OBLIVIOUS": "#d62728",  # red
    "CARBONCOG_GREEDY":            "#1f77b4",  # blue
    "CARBONCOG_LYAPUNOV":          "#9467bd",  # purple
    "CARBONCOG_THRESHOLD":         "#17becf",  # cyan
    "CARBONCOG_ALWAYS_LOCAL":      "#2ca02c",  # green
    "CARBONCOG_ALWAYS_OFFLOAD":    "#ff7f0e",  # orange
    "CARBONCOG_ORACLE":            "#000000",  # black (perfect-sensing)
    "CARBONCOG_ENERGY_AWARE":      "#7f7f7f",  # grey
    "CARBONCOG_FIXED_COMM":        "#bcbd22",  # yellow
    "CARBONCOG_LATENCY_AWARE":     "#e377c2",  # pink
    "CARBONCOG_AVG_CONG":          "#8c564b",  # brown
}

POLICY_MARKERS = {
    "CARBONCOG_NETWORK_OBLIVIOUS": "X",
    "CARBONCOG_GREEDY":            "o",
    "CARBONCOG_LYAPUNOV":          "s",
    "CARBONCOG_THRESHOLD":         "^",
    "CARBONCOG_ALWAYS_LOCAL":      "D",
    "CARBONCOG_ALWAYS_OFFLOAD":    "v",
    "CARBONCOG_ORACLE":            "*",
    "CARBONCOG_ENERGY_AWARE":      "P",
    "CARBONCOG_FIXED_COMM":        "h",
    "CARBONCOG_LATENCY_AWARE":     "<",
    "CARBONCOG_AVG_CONG":          ">",
}


def read_csv(path: Path) -> list[dict]:
    if not path.exists():
        return []
    with path.open() as f:
        return list(csv.DictReader(f))


def safe_float(s: str) -> float:
    try:
        return float(s)
    except (TypeError, ValueError):
        return math.nan


def save(fig, out_dir: Path, name: str) -> None:
    out_dir.mkdir(parents=True, exist_ok=True)
    fig.tight_layout()
    fig.savefig(out_dir / f"{name}.png", dpi=180, bbox_inches="tight")
    fig.savefig(out_dir / f"{name}.pdf", bbox_inches="tight")
    plt.close(fig)
    print(f"  wrote {out_dir / name}.{{png,pdf}}")


def plot_rq1(out_dir: Path, summary_path: Path):
    rows = read_csv(summary_path)
    if not rows:
        print(f"  skip RQ1: missing {summary_path}")
        return
    policies = sorted({r["policy"] for r in rows},
                      key=lambda p: list(POLICY_COLORS).index(p)
                      if p in POLICY_COLORS else 99)
    fig, ax = plt.subplots(figsize=(6.0, 3.6))
    for policy in policies:
        xs, ys = [], []
        for r in rows:
            if r["policy"] != policy:
                continue
            xs.append(safe_float(r["data_scale"]))
            ys.append(safe_float(r["raw_avg_cf_g"]) * 1000)
        order = sorted(range(len(xs)), key=lambda i: xs[i])
        xs = [xs[i] for i in order]
        ys = [ys[i] for i in order]
        ax.plot(xs, ys,
                color=POLICY_COLORS.get(policy, "#444"),
                marker=POLICY_MARKERS.get(policy, "o"),
                label=POLICY_PRETTY.get(policy, policy),
                linewidth=1.6, markersize=6)
    ax.set_xscale("log")
    ax.set_xlabel("Data scale (relative to baseline workload)")
    ax.set_ylabel(r"Avg carbon footprint per task (mg CO$_2$eq)")
    ax.set_title("RQ1: CCD crossover (calibrated CI)")
    ax.grid(True, which="both", linestyle=":", alpha=0.5)
    ax.legend(fontsize=8, loc="upper left")
    save(fig, out_dir, "fig_rq1_ccd_crossover")


def plot_rq2(out_dir: Path, summary_path: Path):
    rows = read_csv(summary_path)
    if not rows:
        print(f"  skip RQ2: missing {summary_path}")
        return
    policies = sorted({r["policy"] for r in rows},
                      key=lambda p: list(POLICY_COLORS).index(p)
                      if p in POLICY_COLORS else 99)
    fig, ax = plt.subplots(figsize=(6.0, 3.6))
    for policy in policies:
        xs, ys = [], []
        for r in rows:
            if r["policy"] != policy:
                continue
            xs.append(safe_float(r["congestion_baseline"]))
            ys.append(safe_float(r["raw_avg_cf_g"]) * 1000)
        order = sorted(range(len(xs)), key=lambda i: xs[i])
        xs = [xs[i] for i in order]
        ys = [ys[i] for i in order]
        ax.plot(xs, ys,
                color=POLICY_COLORS.get(policy, "#444"),
                marker=POLICY_MARKERS.get(policy, "o"),
                label=POLICY_PRETTY.get(policy, policy),
                linewidth=1.6, markersize=6)
    ax.set_xlabel("Congestion baseline")
    ax.set_ylabel(r"Avg carbon footprint per task (mg CO$_2$eq)")
    ax.set_title("RQ2: Carbon vs network congestion (calibrated CI)")
    ax.grid(True, linestyle=":", alpha=0.5)
    ax.legend(fontsize=8, loc="upper left")
    save(fig, out_dir, "fig_rq2_congestion")


def plot_rq3(out_dir: Path, summary_path: Path):
    rows = read_csv(summary_path)
    if not rows:
        print(f"  skip RQ3: missing {summary_path}")
        return
    # Focus on the cognitive policy; show stacked mode share with
    # WLAN congestion overlay.
    cog_rows = [r for r in rows if r["policy"] == "CARBONCOG_GREEDY"]
    if not cog_rows:
        print("  skip RQ3: no CARBONCOG_GREEDY rows")
        return
    cog_rows.sort(key=lambda r: safe_float(r["bin_start_s"]))
    times = [safe_float(r["bin_start_s"]) for r in cog_rows]
    local = [safe_float(r["mode_local_pct"]) for r in cog_rows]
    offload = [safe_float(r["mode_offload_pct"]) for r in cog_rows]
    compress = [safe_float(r["mode_compress_pct"]) for r in cog_rows]
    cong = [safe_float(r["avg_wlan_cong"]) for r in cog_rows]

    fig, ax1 = plt.subplots(figsize=(6.5, 3.6))
    ax1.stackplot(times, local, compress, offload,
                  labels=["LOCAL", "COMPRESS_OFFLOAD", "OFFLOAD"],
                  colors=["#2ca02c", "#17becf", "#1f77b4"],
                  alpha=0.85)
    ax1.set_xlabel("Simulation time (s)")
    ax1.set_ylabel("CarbonCog-Greedy mode share (%)")
    ax1.set_ylim(0, 100)
    ax1.legend(loc="upper left", fontsize=8, framealpha=0.9)
    ax2 = ax1.twinx()
    ax2.plot(times, cong, color="#d62728", linewidth=1.6,
             label="WLAN congestion")
    ax2.set_ylabel("WLAN congestion", color="#d62728")
    ax2.tick_params(axis="y", labelcolor="#d62728")
    ax2.set_ylim(0, 1)
    ax1.set_title("RQ3: Adaptive mode share vs network congestion")
    save(fig, out_dir, "fig_rq3_temporal")


def plot_rq4(out_dir: Path, summary_path: Path):
    rows = read_csv(summary_path)
    if not rows:
        print(f"  skip RQ4: missing {summary_path}")
        return
    cog_policies = sorted({r["policy"] for r in rows
                           if r["policy"].startswith("CARBONCOG_")
                           and r["policy"] not in ("CARBONCOG_NETWORK_OBLIVIOUS",
                                                   "CARBONCOG_ALWAYS_LOCAL",
                                                   "CARBONCOG_ALWAYS_OFFLOAD")})
    scales = sorted({safe_float(r["data_scale"]) for r in rows})

    fig, ax = plt.subplots(figsize=(6.5, 3.6))
    width = 0.22
    x = list(range(len(scales)))
    for idx, policy in enumerate(cog_policies):
        deltas = []
        for s in scales:
            row = next((r for r in rows
                        if r["compress"] == "off"
                        and safe_float(r["data_scale"]) == s
                        and r["policy"] == policy), None)
            deltas.append(safe_float(row["delta_vs_compress_on_pct"])
                          if row else math.nan)
        offsets = [xi + (idx - len(cog_policies) / 2 + 0.5) * width
                   for xi in x]
        ax.bar(offsets, deltas, width=width,
               color=POLICY_COLORS.get(policy, "#444"),
               label=POLICY_PRETTY.get(policy, policy))
    ax.set_xticks(x)
    ax.set_xticklabels([f"{s:g}x" for s in scales])
    ax.set_xlabel("Data scale")
    ax.set_ylabel("Carbon penalty when compress is disabled (%)")
    ax.set_title("RQ4: Marginal value of COMPRESS_OFFLOAD")
    ax.axhline(0, color="black", linewidth=0.5)
    ax.legend(fontsize=8, loc="upper right")
    ax.grid(True, axis="y", linestyle=":", alpha=0.5)
    save(fig, out_dir, "fig_rq4_compress_ablation")


def plot_rq5(out_dir: Path, summary_path: Path):
    rows = read_csv(summary_path)
    if not rows:
        print(f"  skip RQ5: missing {summary_path}")
        return
    policies = sorted({r["policy"] for r in rows},
                      key=lambda p: list(POLICY_COLORS).index(p)
                      if p in POLICY_COLORS else 99)
    fig, ax = plt.subplots(figsize=(6.0, 3.6))
    for policy in policies:
        xs, ys = [], []
        for r in rows:
            if r["policy"] != policy:
                continue
            xs.append(safe_float(r["noise_sigma"]))
            ys.append(safe_float(r["raw_avg_cf_g"]) * 1000)
        order = sorted(range(len(xs)), key=lambda i: xs[i])
        xs = [xs[i] for i in order]
        ys = [ys[i] for i in order]
        ax.plot(xs, ys,
                color=POLICY_COLORS.get(policy, "#444"),
                marker=POLICY_MARKERS.get(policy, "o"),
                label=POLICY_PRETTY.get(policy, policy),
                linewidth=1.6, markersize=6)
    ax.set_xlabel(r"Congestion-observation noise $\sigma$")
    ax.set_ylabel(r"Avg carbon footprint per task (mg CO$_2$eq)")
    ax.set_title("RQ5: Robustness to network-state noise")
    ax.grid(True, linestyle=":", alpha=0.5)
    ax.legend(fontsize=8, loc="center right")
    save(fig, out_dir, "fig_rq5_noise_robustness")


def plot_rq6(out_dir: Path, summary_path: Path):
    rows = read_csv(summary_path)
    if not rows:
        print(f"  skip RQ6: missing {summary_path}")
        return
    regions = sorted({r["user_region"] for r in rows})
    policies = sorted({r["policy"] for r in rows},
                      key=lambda p: list(POLICY_COLORS).index(p)
                      if p in POLICY_COLORS else 99)
    fig, ax = plt.subplots(figsize=(7.0, 3.8))
    width = 0.16
    x = list(range(len(regions)))
    for idx, policy in enumerate(policies):
        ys = []
        for region in regions:
            row = next((r for r in rows
                        if r["policy"] == policy
                        and r["user_region"] == region), None)
            ys.append(safe_float(row["raw_avg_cf_g"]) * 1000
                      if row else math.nan)
        offsets = [xi + (idx - len(policies) / 2 + 0.5) * width
                   for xi in x]
        ax.bar(offsets, ys, width=width,
               color=POLICY_COLORS.get(policy, "#444"),
               label=POLICY_PRETTY.get(policy, policy))
    ax.set_xticks(x)
    ax.set_xticklabels(regions)
    ax.set_xlabel("User-side grid")
    ax.set_ylabel(r"Avg carbon footprint per task (mg CO$_2$eq)")
    ax.set_title("RQ6: Carbon by user-grid region (calibrated CI)")
    ax.legend(fontsize=8, loc="upper left")
    ax.grid(True, axis="y", linestyle=":", alpha=0.5)
    save(fig, out_dir, "fig_rq6_user_grid")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", type=Path, default=DEFAULT_OUT,
                    help="Output figure directory (default paper3/figures)")
    ap.add_argument("--rq1", type=Path,
                    default=PROJECT_ROOT / "sim_results"
                    / "carboncog_calibrated_rq1_data_sweep" / "summary.csv")
    ap.add_argument("--rq2", type=Path,
                    default=PROJECT_ROOT / "sim_results"
                    / "carboncog_calibrated_rq2_congestion_sweep" / "summary.csv")
    ap.add_argument("--rq3", type=Path,
                    default=PROJECT_ROOT / "sim_results"
                    / "carboncog_rq3_temporal" / "summary.csv")
    ap.add_argument("--rq4", type=Path,
                    default=PROJECT_ROOT / "sim_results"
                    / "carboncog_rq4_compress_ablation" / "summary.csv")
    ap.add_argument("--rq5", type=Path,
                    default=PROJECT_ROOT / "sim_results"
                    / "carboncog_rq5_noise_sweep" / "summary.csv")
    ap.add_argument("--rq6", type=Path,
                    default=PROJECT_ROOT / "sim_results"
                    / "carboncog_calibrated_rq6_user_grid_sweep" / "summary.csv")
    args = ap.parse_args()

    print(f"[plot] writing figures to {args.out}")
    plot_rq1(args.out, args.rq1)
    plot_rq2(args.out, args.rq2)
    plot_rq3(args.out, args.rq3)
    plot_rq4(args.out, args.rq4)
    plot_rq5(args.out, args.rq5)
    plot_rq6(args.out, args.rq6)


if __name__ == "__main__":
    main()
