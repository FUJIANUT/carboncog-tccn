#!/usr/bin/env bash
# CarbonCog: main default-scenario sweep used to populate the
# Carbon-Latency trade-off table (Reviewer 02 2.3 / 3.2).
# Holds all settings at the default values and varies only the seed.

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

REPS=${REPS:-5}
RESULT_ROOT=${RESULT_ROOT:-sim_results/carboncog_v3_main_default}

CONFIG_FILE=${CONFIG_FILE:-scripts/carboncog/config/default_config.properties}
EDGE_FILE=${EDGE_FILE:-scripts/carbonmobile/config/edge_devices.xml}
APPS_FILE=${APPS_FILE:-scripts/carboncog/config/applications_cog.xml}
COG_FILE=${COG_FILE:-scripts/carboncog/config/carboncog_calibrated.properties}

javac -d bin -cp "lib/*" $(find src -name "*.java")
mkdir -p "${RESULT_ROOT}"

for rep in $(seq 1 ${REPS}); do
    out_dir="${RESULT_ROOT}/rep_${rep}"
    mkdir -p "${out_dir}"
    echo "[main] rep=${rep}"
    java -cp "bin:lib/*" -Xmx2g \
        edu.boun.edgecloudsim.applications.carboncog.MainApp \
        "${CONFIG_FILE}" "${EDGE_FILE}" "${APPS_FILE}" "${COG_FILE}" \
        "${out_dir}" "${rep}" \
        > "${out_dir}/stdout.log" 2>&1 || {
            echo "  ERROR see ${out_dir}/stdout.log"; continue;
        }
done

echo
echo "[main] done; summarising into ${RESULT_ROOT}/latency_summary.csv ..."
python3 scripts/carboncog/summarize_main_default.py "${RESULT_ROOT}"
