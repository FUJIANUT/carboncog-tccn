#!/usr/bin/env bash
# CarbonCog RQ3: Adaptive behaviour over time.
#
# Single 10-min simulation with a fast congestion oscillation
# (slow-period=2 min, fast-period=0.7 min) so the cognitive policy
# can be observed switching between OFFLOAD / COMPRESS_OFFLOAD / LOCAL
# as the WLAN saturates and clears.
#
# Default workload sits at data_scale=0.3 -- moderate enough that the
# CCD boundary actually flips with congestion (not all tasks are
# permanently in the CCD regime).
#
# Outputs go to sim_results/carboncog_rq3_temporal/. The summariser
# script bins decisions by 30-second windows and emits a tidy CSV.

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

DATA_SCALE=${DATA_SCALE:-0.3}
SLOW_PERIOD=${SLOW_PERIOD:-2.0}
FAST_PERIOD=${FAST_PERIOD:-0.7}
SIM_TIME=${SIM_TIME:-10}
RESULT_ROOT=${RESULT_ROOT:-sim_results/carboncog_rq3_temporal}
BIN_SECONDS=${BIN_SECONDS:-30}

CONFIG_FILE=${CONFIG_FILE:-scripts/carboncog/config/default_config_rq3.properties}
EDGE_FILE=${EDGE_FILE:-scripts/carbonmobile/config/edge_devices.xml}
APPS_FILE=${APPS_FILE:-scripts/carboncog/config/applications_cog.xml}
COG_FILE=${COG_FILE:-scripts/carboncog/config/carboncog.properties}

# Compile.
javac -d bin -cp "lib/*" $(find src -name "*.java")

mkdir -p "${RESULT_ROOT}"
out_dir="${RESULT_ROOT}/run"
mkdir -p "${out_dir}"

echo "[RQ3] data_scale=${DATA_SCALE} slow=${SLOW_PERIOD}min fast=${FAST_PERIOD}min sim=${SIM_TIME}min"

java -cp "bin:lib/*" -Xmx2g \
    -Dcarboncog.data_scale=${DATA_SCALE} \
    -Dcarboncog.congestion_slow_period_min=${SLOW_PERIOD} \
    -Dcarboncog.congestion_fast_period_min=${FAST_PERIOD} \
    -Dcarboncog.sim_time_min=${SIM_TIME} \
    edu.boun.edgecloudsim.applications.carboncog.MainApp \
    "${CONFIG_FILE}" "${EDGE_FILE}" "${APPS_FILE}" "${COG_FILE}" \
    "${out_dir}" "1" \
    | tee "${out_dir}/stdout.log"

echo
echo "[RQ3] Summarising temporal bins (${BIN_SECONDS}s each) ..."
python3 scripts/carboncog/summarize_rq3.py "${out_dir}" --bin "${BIN_SECONDS}" \
    --output "${RESULT_ROOT}/summary.csv"
