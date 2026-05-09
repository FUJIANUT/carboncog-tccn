#!/usr/bin/env bash
# CarbonCog alpha / beta / P_link sensitivity sweep (Reviewer 02 2.6).
# Sweeps the comm-energy parameters across plausible ranges to show
# that the CCD crossover does not depend on the calibration choice.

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
RESULT_ROOT=${RESULT_ROOT:-sim_results/carboncog_v3_alpha_beta}

CONFIG_FILE=${CONFIG_FILE:-scripts/carboncog/config/default_config.properties}
EDGE_FILE=${EDGE_FILE:-scripts/carbonmobile/config/edge_devices.xml}
APPS_FILE=${APPS_FILE:-scripts/carboncog/config/applications_cog.xml}
COG_FILE=${COG_FILE:-scripts/carboncog/config/carboncog_calibrated.properties}

javac -d bin -cp "lib/*" $(find src -name "*.java")
mkdir -p "${RESULT_ROOT}"
SUMMARY="${RESULT_ROOT}/raw_runs.csv"
echo "alpha,beta,p_link_wlan,rep,policy,output_dir" > "${SUMMARY}"

# Three knobs at low/mid/high. Mid-mid-mid coincides with the default
# calibration so it is comparable to RQ1 at scale=1.0.
for ALPHA in 1.0 2.0 4.0; do
  for BETA in 0.3 0.7 0.9; do
    for PLINK in 1.0 1.5 2.5; do
      for rep in $(seq 1 ${REPS}); do
        out_dir="${RESULT_ROOT}/a_${ALPHA}_b_${BETA}_p_${PLINK}/rep_${rep}"
        mkdir -p "${out_dir}"
        echo "[alpha-beta] alpha=${ALPHA} beta=${BETA} P_link=${PLINK} rep=${rep}"
        java -cp "bin:lib/*" -Xmx2g \
            -Dcarboncog.alpha=${ALPHA} \
            -Dcarboncog.beta=${BETA} \
            -Dcarboncog.comm_link_power_wlan=${PLINK} \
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
                echo "${ALPHA},${BETA},${PLINK},${rep},${policy},${out_dir}" >> "${SUMMARY}"
            fi
        done
      done
    done
  done
done

python3 scripts/carboncog/summarize_alpha_beta.py "${RESULT_ROOT}"
