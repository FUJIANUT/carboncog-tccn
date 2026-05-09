#!/usr/bin/env bash
# CarbonCog RQ6: user-side grid (location) sweep.
#
# CCD prevalence depends on where the mobile user sits on the grid.
# This sweep places the user pool in three different regions:
#   - CLEAN_REGION (low CI ~90 g/kWh)
#   - MIXED_REGION (medium CI ~300 g/kWh)
#   - DIRTY_REGION (high CI ~650 g/kWh)
#
# At a clean user grid, both local compute and access-point comm carbon
# are small, so CCD rarely binds and offload almost always wins.
# At a dirty user grid, both terms are high, CCD often binds, and the
# cognitive policy must keep tasks local or compress them.
#
# Usage:
#   bash scripts/carboncog/run_rq6_user_grid_sweep.sh
#   REPS=2 REGIONS="CLEAN_REGION MIXED_REGION DIRTY_REGION" \
#       bash .../run_rq6_user_grid_sweep.sh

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
REGIONS=${REGIONS:-"CLEAN_REGION MIXED_REGION DIRTY_REGION"}
DATA_SCALE=${DATA_SCALE:-1.0}
RESULT_ROOT=${RESULT_ROOT:-sim_results/carboncog_rq6_user_grid_sweep}

CONFIG_FILE=${CONFIG_FILE:-scripts/carboncog/config/default_config.properties}
EDGE_FILE=${EDGE_FILE:-scripts/carbonmobile/config/edge_devices.xml}
APPS_FILE=${APPS_FILE:-scripts/carboncog/config/applications_cog.xml}
COG_FILE=${COG_FILE:-scripts/carboncog/config/carboncog.properties}

javac -d bin -cp "lib/*" $(find src -name "*.java")

mkdir -p "${RESULT_ROOT}"
SUMMARY="${RESULT_ROOT}/raw_runs.csv"
echo "user_region,rep,policy,output_dir" > "${SUMMARY}"

for region in ${REGIONS}; do
    for rep in $(seq 1 ${REPS}); do
        out_dir="${RESULT_ROOT}/region_${region}/rep_${rep}"
        mkdir -p "${out_dir}"
        echo "[RQ6] user_region=${region} rep=${rep} (data_scale=${DATA_SCALE})"

        java -cp "bin:lib/*" -Xmx2g \
            -Dcarboncog.data_scale=${DATA_SCALE} \
            -Dcarboncog.user_region=${region} \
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
                echo "${region},${rep},${policy},${out_dir}" >> "${SUMMARY}"
            fi
        done
    done
done

echo
echo "[RQ6] runs complete. Summarising to ${RESULT_ROOT}/summary.csv ..."
python3 scripts/carboncog/summarize_rq6.py "${RESULT_ROOT}"
