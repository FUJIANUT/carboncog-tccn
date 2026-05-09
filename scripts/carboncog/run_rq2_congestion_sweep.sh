#!/usr/bin/env bash
# CarbonCog RQ2: Sweep the network congestion baseline so we can
# quantify how much carbon reduction comes from being network-aware.
#
# Each (congestion_baseline, policy) cell runs `REPS` repetitions with
# deterministic seeds.
#
# Usage:
#   bash scripts/carboncog/run_rq2_congestion_sweep.sh
#   REPS=3 BASELINES="0.05 0.1 0.2 0.4 0.6 0.8" bash .../run_rq2_congestion_sweep.sh

set -e

PROJECT_ROOT=$(cd "$(dirname "$0")/../.." && pwd)
cd "$PROJECT_ROOT"

if [ -z "${JAVA_HOME:-}" ]; then
    if [ -d /opt/homebrew/opt/openjdk@21 ]; then
        export JAVA_HOME=/opt/homebrew/opt/openjdk@21
    elif [ -d /usr/local/opt/openjdk@21 ]; then
        export JAVA_HOME=/usr/local/opt/openjdk@21
    fi
fi
export PATH=${JAVA_HOME}/bin:${PATH}

REPS=${REPS:-2}
BASELINES=${BASELINES:-"0.05 0.10 0.20 0.40 0.60 0.80"}
RESULT_ROOT=${RESULT_ROOT:-sim_results/carboncog_rq2_congestion_sweep}

CONFIG_FILE=${CONFIG_FILE:-scripts/carboncog/config/default_config.properties}
EDGE_FILE=${EDGE_FILE:-scripts/carbonmobile/config/edge_devices.xml}
APPS_FILE=${APPS_FILE:-scripts/carboncog/config/applications_cog.xml}
COG_FILE=${COG_FILE:-scripts/carboncog/config/carboncog.properties}

# Compile once.
javac -d bin -cp "lib/*" $(find src -name "*.java")

mkdir -p "${RESULT_ROOT}"
SUMMARY="${RESULT_ROOT}/raw_runs.csv"
echo "congestion_baseline,rep,policy,output_dir" > "${SUMMARY}"

for baseline in ${BASELINES}; do
    for rep in $(seq 1 ${REPS}); do
        out_dir="${RESULT_ROOT}/cong_${baseline}/rep_${rep}"
        mkdir -p "${out_dir}"
        echo "[RQ2] congestion_baseline=${baseline} rep=${rep}"

        java -cp "bin:lib/*" -Xmx2g \
            -Dcarboncog.congestion_baseline=${baseline} \
            edu.boun.edgecloudsim.applications.carboncog.MainApp \
            "${CONFIG_FILE}" "${EDGE_FILE}" "${APPS_FILE}" "${COG_FILE}" \
            "${out_dir}" "${rep}" \
            > "${out_dir}/stdout.log" 2>&1 || {
                echo "  ERROR see ${out_dir}/stdout.log"; continue;
            }

        for policy_summary in "${out_dir}"/COG_*_COG_SUMMARY.txt; do
            if [ -f "${policy_summary}" ]; then
                policy=$(basename "${policy_summary}" \
                    | sed 's/^COG_TWO_TIER_WITH_EO_//' \
                    | sed 's/_30DEV_COG_SUMMARY.txt$//')
                echo "${baseline},${rep},${policy},${out_dir}" >> "${SUMMARY}"
            fi
        done
    done
done

echo
echo "[RQ2] runs complete. Summarising to ${RESULT_ROOT}/summary.csv ..."
python3 scripts/carboncog/summarize_rq2.py "${RESULT_ROOT}"
