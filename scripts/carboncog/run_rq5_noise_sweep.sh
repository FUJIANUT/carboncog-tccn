#!/usr/bin/env bash
# CarbonCog RQ5: noise robustness.
#
# We sweep the congestion-observation noise sigma from 0 (perfect
# perception) up to 0.6 (very noisy, comparable to half the dynamic
# range of the congestion model). The cognitive policy continues to be
# evaluated against the TRUE congestion (recordChosenCF uses
# wlanCongestionTrue), so the experiment honestly captures the cost of
# acting on noisy observations.
#
# Usage:
#   bash scripts/carboncog/run_rq5_noise_sweep.sh
#   REPS=2 SIGMAS="0 0.1 0.2 0.4 0.6" bash .../run_rq5_noise_sweep.sh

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

REPS=${REPS:-3}
SIGMAS=${SIGMAS:-"0.0 0.05 0.10 0.20 0.30 0.50"}
DATA_SCALE=${DATA_SCALE:-1.0}
RESULT_ROOT=${RESULT_ROOT:-sim_results/carboncog_rq5_noise_sweep}

CONFIG_FILE=${CONFIG_FILE:-scripts/carboncog/config/default_config.properties}
EDGE_FILE=${EDGE_FILE:-scripts/carbonmobile/config/edge_devices.xml}
APPS_FILE=${APPS_FILE:-scripts/carboncog/config/applications_cog.xml}
COG_FILE=${COG_FILE:-scripts/carboncog/config/carboncog.properties}

javac -d bin -cp "lib/*" $(find src -name "*.java")

mkdir -p "${RESULT_ROOT}"
SUMMARY="${RESULT_ROOT}/raw_runs.csv"
echo "noise_sigma,rep,policy,output_dir" > "${SUMMARY}"

for sigma in ${SIGMAS}; do
    for rep in $(seq 1 ${REPS}); do
        out_dir="${RESULT_ROOT}/sigma_${sigma}/rep_${rep}"
        mkdir -p "${out_dir}"
        echo "[RQ5] congestion_obs_noise_sigma=${sigma} rep=${rep} (data_scale=${DATA_SCALE})"

        java -cp "bin:lib/*" -Xmx2g \
            -Dcarboncog.data_scale=${DATA_SCALE} \
            -Dcarboncog.congestion_obs_noise_sigma=${sigma} \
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
                echo "${sigma},${rep},${policy},${out_dir}" >> "${SUMMARY}"
            fi
        done
    done
done

echo
echo "[RQ5] runs complete. Summarising to ${RESULT_ROOT}/summary.csv ..."
python3 scripts/carboncog/summarize_rq5.py "${RESULT_ROOT}"
