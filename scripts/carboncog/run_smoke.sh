#!/usr/bin/env bash
# Compile and run the CarbonCog (Paper3) minimal prototype.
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

javac -d bin -cp "lib/*" $(find src -name "*.java")

mkdir -p sim_results/carboncog/ite1

java -cp "bin:lib/*" -Xmx2g \
    edu.boun.edgecloudsim.applications.carboncog.MainApp \
    scripts/carboncog/config/default_config.properties \
    scripts/carbonmobile/config/edge_devices.xml \
    scripts/carboncog/config/applications_cog.xml \
    scripts/carboncog/config/carboncog.properties \
    sim_results/carboncog/ite1 \
    1
