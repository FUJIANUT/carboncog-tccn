#!/usr/bin/env bash
# CarbonCog RQ7 (Reviewer 3.3): user-side CI weight sensitivity.
# Sweep omega_u over {0.3, 0.5, 0.8, 1.0}; the residual is split
# 50/50 between omega_b and omega_t.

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
OMEGAS=${OMEGAS:-"0.3 0.5 0.8 1.0"}
DATA_SCALE=${DATA_SCALE:-1.0}
RESULT_ROOT=${RESULT_ROOT:-sim_results/carboncog_v2_rq7_omega}

CONFIG_FILE=${CONFIG_FILE:-scripts/carboncog/config/default_config.properties}
EDGE_FILE=${EDGE_FILE:-scripts/carbonmobile/config/edge_devices.xml}
APPS_FILE=${APPS_FILE:-scripts/carboncog/config/applications_cog.xml}
COG_FILE=${COG_FILE:-scripts/carboncog/config/carboncog_calibrated.properties}

javac -d bin -cp "lib/*" $(find src -name "*.java")

mkdir -p "${RESULT_ROOT}"
SUMMARY="${RESULT_ROOT}/raw_runs.csv"
echo "omega_u,rep,policy,output_dir" > "${SUMMARY}"

for omega_u in ${OMEGAS}; do
    # Split residual evenly between backhaul and target.
    omega_remain=$(python3 -c "print((1.0 - ${omega_u}) / 2.0)")
    for rep in $(seq 1 ${REPS}); do
        out_dir="${RESULT_ROOT}/omega_${omega_u}/rep_${rep}"
        mkdir -p "${out_dir}"
        echo "[RQ7] omega_u=${omega_u} (omega_b=${omega_remain}, omega_t=${omega_remain}) rep=${rep}"

        java -cp "bin:lib/*" -Xmx2g \
            -Dcarboncog.data_scale=${DATA_SCALE} \
            -Dcarboncog.comm_ci_omega_user=${omega_u} \
            -Dcarboncog.comm_ci_omega_backhaul=${omega_remain} \
            -Dcarboncog.comm_ci_omega_target=${omega_remain} \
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
                echo "${omega_u},${rep},${policy},${out_dir}" >> "${SUMMARY}"
            fi
        done
    done
done

echo
echo "[RQ7] runs complete. Use scripts/carboncog/summarize_rq7_omega.py to aggregate."
python3 scripts/carboncog/summarize_rq7_omega.py "${RESULT_ROOT}" || true
