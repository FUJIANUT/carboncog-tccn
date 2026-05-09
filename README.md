# CarbonCog

Reference implementation of **CarbonCog: Cognitive Network-Aware
Carbon Optimization for Communication-Computation Synergy in Mobile
Edge Computing**, an extension of the EdgeCloudSim simulator that
introduces the *Communication Carbon Dominance* (CCD) regime and a
perception-reasoning-decision orchestrator.

This repository contains only the source code, configuration, and
calibrated grid-CI traces required to reproduce the paper's
experiments. The paper itself, the reviewer correspondence, and the
raw simulation outputs (per-rep `TASKS.csv`) are kept out of version
control to keep the repository small.

## Repository layout

```
src/edu/boun/edgecloudsim/applications/carboncog/
    MainApp.java                       Simulator entry point.
    config/
        CarbonCogScenarioFactory.java  Scenario wiring.
        CarbonCogSettings.java         Property loader.
    orchestrator/
        CarbonCogOrchestrator.java     The 11 policies (Greedy,
                                       Threshold, Lyapunov,
                                       Network-Oblivious,
                                       Always-Local, Always-Offload,
                                       Energy-Aware, Latency-Aware,
                                       Avg-Cong, Fixed-Comm,
                                       Perfect-Sensing-Greedy).
        CarbonCogDecision.java         Per-task decision record.
        CCDAnalyzer.java               Closed-form CCD score
                                       and rho* computation.
        NetworkStateObserver.java      Live congestion / queue
                                       observer (analytic surrogate
                                       and offload-counter feedback
                                       modes).
    carbon/
        CommCarbonModel.java           Weighted-CI communication
                                       carbon model
                                       (Eq. 5 / Sec. III).
    edge_client/
        CarbonCogMobileDeviceManager.java
    logger/
        CarbonCogLogger.java           Decision and CF logging
                                       (writes COG_*_TASKS.csv).

scripts/carboncog/
    config/
        applications_cog.xml           Six task classes:
                                       VIDEO_ANALYTICS, SENSOR_BURST,
                                       HEALTH_INFERENCE, HEAVY_COMP,
                                       INFOTAINMENT, IOT_PING.
        carboncog.properties           Default scenario.
        carboncog_calibrated.properties
                                       Calibrated default
                                       (data-scale 1.0, c=0.20,
                                       omega_u=0.8).
        default_config.properties      Generic EdgeCloudSim defaults.
        default_config_rq3.properties  RQ3 temporal sweep variant.

    data/
        carbon_calibrated/             Three real grid traces:
            HYDRO_QUEBEC.csv           ~57 g CO2eq/kWh (cloud).
            PJM.csv                    ~404 g/kWh (edges).
            WYOMING.csv                ~705 g/kWh (users).
        carbon_demo/                   Synthetic demo traces.

    run_*.sh                           Per-RQ sweep drivers
                                       (RQ1-RQ7, RQ-LAT, RQ-AB,
                                       RQ-Q).
    summarize_*.py                     Per-RQ table generators
                                       (5-seed CI half-widths).
    headline_stats.py                  SD + exact-Wilcoxon
                                       signed-rank for the
                                       headline-stats table.
    plot_paper_figures.py              Figure generation.
    analyze_rq5_decision_change.py     Decision-flip ratio for RQ5.
```

## Building and running

CarbonCog is implemented inside the EdgeCloudSim Java source tree and
inherits its build system. To use this code you need an existing
EdgeCloudSim 5.x checkout:

1. Clone EdgeCloudSim:
   ```
   git clone https://github.com/CagataySonmez/EdgeCloudSim.git
   ```

2. Drop this repository's `src/edu/boun/edgecloudsim/applications/carboncog/`
   directory into the corresponding path of the EdgeCloudSim tree.

3. Drop `scripts/carboncog/` into the EdgeCloudSim project root.

4. Build with Eclipse or with the EdgeCloudSim Ant build, then run any
   sweep with e.g.:
   ```
   bash scripts/carboncog/run_main_default.sh
   bash scripts/carboncog/run_calibrated_rq1_data_sweep.sh
   ```

   Each sweep writes a per-rep tree under `sim_results/`. Run the
   matching `summarize_*.py` to regenerate the table cells in the
   paper.

## Configuration

The default operating point used in the paper (`carboncog_calibrated.properties`):

| Parameter         | Value | Source                                           |
|-------------------|-------|--------------------------------------------------|
| data-scale        | 1.0   | scaling factor on `applications_cog.xml`         |
| congestion `c`    | 0.20  | analytic baseline                                |
| `omega_u`         | 0.80  | user-side CI weight in weighted-CI mixture       |
| `alpha`           | 2.0   | retransmission-overhead exponent                 |
| `beta`            | 0.7   | bandwidth-derating slope                         |
| `P_link,WLAN`     | 1.5 W | end-to-end RF + AP power                         |
| `P_link,WAN`      | 8.0 W | cellular + backhaul power                        |
| `s_EDGE`          | 4     | per-VM share factor on edge tier                 |
| `s_CLOUD`         | 8     | per-VM share factor on cloud tier                |
| `r_compress`      | 0.4   | uniform compression ratio across task classes    |

All parameters can be overridden per run from the command line via
`-Dcarboncog.<param>=<value>`. See `CarbonCogSettings.java`.

## Reproducing the paper's tables

| Table          | Sweep script                                | Summariser                       |
|----------------|---------------------------------------------|----------------------------------|
| Table III/RQ1  | `run_calibrated_rq1_data_sweep.sh`          | `summarize_rq1.py`               |
| Table IV/RQ2   | `run_calibrated_rq2_congestion_sweep.sh`    | `summarize_rq2.py`               |
| Table V/RQ-LAT | `run_main_default.sh`                       | `summarize_main_default.py`      |
| Table VI/RQ4   | `run_rq4_compress_ablation.sh`              | `summarize_rq4.py`               |
| Table VII/RQ5  | `run_rq5_noise_sweep.sh`                    | `summarize_rq5.py`               |
| Table VIII/RQ6 | `run_calibrated_rq6_user_grid_sweep.sh`     | `summarize_rq6.py`               |
| Table IX/RQ7   | `run_rq7_omega_sweep.sh`                    | `summarize_rq7_omega.py`         |
| Table X/RQ-AB  | `run_alpha_beta_sensitivity.sh`             | `summarize_alpha_beta.py`        |
| Table XI/RQ-Q  | `run_queue_driven.sh`                       | `summarize_main_default.py`      |
| Headline stats | (uses outputs of `run_main_default.sh`)     | `headline_stats.py`              |

Each sweep takes 5-30 minutes per seed on a modern laptop; full
five-seed sweeps for all RQs run overnight.

## License

This code extends the EdgeCloudSim simulator (Sonmez, Ozgovde, Ersoy;
GPLv2) and is therefore released under the same GPLv2 terms. See
`LICENSE`.

## Citing

If you use CarbonCog or its CCD framework, please cite:

```
@article{carboncog,
  author  = {Anonymous Authors},
  title   = {CarbonCog: Cognitive Network-Aware Carbon Optimization
             for Communication-Computation Synergy in Mobile Edge
             Computing},
  journal = {IEEE Transactions on Cognitive Communications and
             Networking (under review)},
  year    = {2026}
}
```

The full citation will be updated once the paper is accepted.
