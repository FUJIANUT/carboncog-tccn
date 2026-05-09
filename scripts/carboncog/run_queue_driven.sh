#!/usr/bin/env bash
# CarbonCog queue-driven congestion experiment (Reviewer 02 2.7).
# Switches NetworkStateObserver into queue-driven mode (per-link
# offload counter feeding M/M/1-style utilisation), then re-runs the
# default RQ1-style data-scale sweep so we can show the CCD crossover
# survives endogenous congestion generation.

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
SCALES=${SCALES:-"0.5 1.0 2.0 4.0"}
RESULT_ROOT=${RESULT_ROOT:-sim_results/carboncog_v3_queue_driven}

CONFIG_FILE=${CONFIG_FILE:-scripts/carboncog/config/default_config.properties}
EDGE_FILE=${EDGE_FILE:-scripts/carbonmobile/config/edge_devices.xml}
APPS_FILE=${APPS_FILE:-scripts/carboncog/config/applications_cog.xml}
COG_FILE=${COG_FILE:-scripts/carboncog/config/carboncog_calibrated.properties}

javac -d bin -cp "lib/*" $(find src -name "*.java")
mkdir -p "${RESULT_ROOT}"
SUMMARY="${RESULT_ROOT}/raw_runs.csv"
echo "data_scale,rep,policy,output_dir" > "${SUMMARY}"

for scale in ${SCALES}; do
    for rep in $(seq 1 ${REPS}); do
        out_dir="${RESULT_ROOT}/scale_${scale}/rep_${rep}"
        mkdir -p "${out_dir}"
        echo "[queue-driven] data_scale=${scale} rep=${rep}"
        java -cp "bin:lib/*" -Xmx2g \
            -Dcarboncog.congestion_queue_driven=true \
            -Dcarboncog.congestion_queue_capacity=15 \
            -Dcarboncog.data_scale=${scale} \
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
                echo "${scale},${rep},${policy},${out_dir}" >> "${SUMMARY}"
            fi
        done
    done
done

python3 scripts/carboncog/summarize_rq1.py "${RESULT_ROOT}"
