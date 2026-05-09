/*
 * Title:        CarbonCog - Main Application (Paper3 entry point)
 *
 * Usage (from project root):
 *   java -cp "bin:lib/*" edu.boun.edgecloudsim.applications.carboncog.MainApp
 *
 * Or with explicit args:
 *   java ... MainApp <config> <edge_devices> <applications> \
 *                    <carboncog_props> <output_folder> <iteration>
 */

package edu.boun.edgecloudsim.applications.carboncog;

import java.io.IOException;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;

import org.cloudbus.cloudsim.Log;
import org.cloudbus.cloudsim.core.CloudSim;

import edu.boun.edgecloudsim.applications.carbonmobile.config.CarbonMobileSettings;
import edu.boun.edgecloudsim.applications.carboncog.config.CarbonCogScenarioFactory;
import edu.boun.edgecloudsim.applications.carboncog.config.CarbonCogSettings;
import edu.boun.edgecloudsim.core.SimManager;
import edu.boun.edgecloudsim.core.SimSettings;
import edu.boun.edgecloudsim.utils.SimLogger;
import edu.boun.edgecloudsim.utils.SimUtils;

public class MainApp {

    public static void main(String[] args) {
        Log.disable();
        SimLogger.enablePrintLog();

        String configFile;
        String edgeDevicesFile;
        String applicationsFile;
        String carbonCogConfigFile;
        String outputFolder;
        int iterationNumber = 1;

        if (args.length == 6) {
            configFile = args[0];
            edgeDevicesFile = args[1];
            applicationsFile = args[2];
            carbonCogConfigFile = args[3];
            outputFolder = args[4];
            iterationNumber = Integer.parseInt(args[5]);
        } else {
            SimLogger.printLine("Args missing - using CarbonCog default config paths.");
            configFile = "scripts/carboncog/config/default_config.properties";
            edgeDevicesFile = "scripts/carbonmobile/config/edge_devices.xml";
            applicationsFile = "scripts/carboncog/config/applications_cog.xml";
            carbonCogConfigFile = "scripts/carboncog/config/carboncog.properties";
            outputFolder = "sim_results/carboncog/ite" + iterationNumber;
        }

        SimSettings ss = SimSettings.getInstance();
        if (!ss.initialize(configFile, edgeDevicesFile, applicationsFile)) {
            SimLogger.printLine("Cannot initialize SimSettings.");
            System.exit(1);
        }
        if (!CarbonMobileSettings.getInstance().initialize(carbonCogConfigFile)) {
            SimLogger.printLine("Cannot initialize CarbonMobileSettings.");
            System.exit(1);
        }
        if (!CarbonCogSettings.getInstance().initialize(carbonCogConfigFile)) {
            SimLogger.printLine("Cannot initialize CarbonCogSettings.");
            System.exit(1);
        }

        // Paper3 RQ1 hooks: scale data sizes and/or compute length across
        // all task types via JVM system properties. We apply the scale
        // BEFORE any orchestrator runs, so both the cognitive perception
        // and the underlying simulator network model see the scaled
        // values consistently.
        applyTaskScalingFromSystemProps(ss);

        if (ss.getFileLoggingEnabled()) {
            SimLogger.enableFileLog();
            SimUtils.cleanOutputFolder(outputFolder);
        }

        DateFormat df = new SimpleDateFormat("dd/MM/yyyy HH:mm:ss");
        Date startDate = Calendar.getInstance().getTime();
        SimLogger.printLine("CarbonCog simulation started at " + df.format(startDate));
        SimLogger.printLine("----------------------------------------------------------");

        for (int j = ss.getMinNumOfMobileDev(); j <= ss.getMaxNumOfMobileDev();
             j += ss.getMobileDevCounterSize()) {
            for (String simScenario : ss.getSimulationScenarios()) {
                for (String policy : ss.getOrchestratorPolicies()) {
                    String runId = "COG_" + simScenario + "_" + policy + "_" + j + "DEV";
                    SimLogger.printLine("Running: " + runId);
                    SimLogger.getInstance().simStarted(outputFolder, runId);
                    try {
                        long seed = ((long) iterationNumber) * 100003L
                                  + ((long) j) * 31L
                                  + simScenario.hashCode();
                        SimUtils.RNG.setSeed(seed);

                        CloudSim.init(2, Calendar.getInstance(), false, 0.01);
                        CarbonCogScenarioFactory factory = new CarbonCogScenarioFactory(
                                j, ss.getSimulationTime(), policy, simScenario,
                                outputFolder, runId);
                        SimManager manager = new SimManager(factory, j, simScenario, policy);
                        manager.startSimulation();

                        try {
                            factory.getCarbonLogger().flush();
                            factory.getCogLogger().flush();
                        } catch (IOException e) {
                            SimLogger.printLine("Could not flush CarbonCog logs: "
                                    + e.getMessage());
                        }

                        SimLogger.printLine(String.format(
                                "  -> tasks=%d, avgChosenCF=%.6f, ccdAvg=%.4f, "
                                + "ccd>1=%.3f, avgWlanCong=%.3f",
                                factory.getCogLogger().numRecords(),
                                factory.getCogLogger().averageChosenCF(),
                                factory.getCogLogger().averageCcdScore(),
                                factory.getCogLogger().ccdRegimeFraction(1.0),
                                factory.getCogLogger().averageWlanCongestion()));

                        java.util.Map<edu.boun.edgecloudsim.applications.carboncog
                                .orchestrator.CarbonCogDecision.Mode, Long> dist =
                                factory.getCogLogger().modeDistribution();
                        StringBuilder sb = new StringBuilder("     mode dist:");
                        for (java.util.Map.Entry<?, Long> e : dist.entrySet()) {
                            sb.append(" ").append(e.getKey()).append("=").append(e.getValue());
                        }
                        SimLogger.printLine(sb.toString());
                    } catch (Exception e) {
                        SimLogger.printLine("Simulation failed: " + e.getMessage());
                        e.printStackTrace();
                    }
                }
            }
        }

        Date endDate = Calendar.getInstance().getTime();
        SimLogger.printLine("CarbonCog simulation finished at " + df.format(endDate)
                + " (took " + SimUtils.getTimeDifference(startDate, endDate) + ")");
    }

    /**
     * Scale task-property columns of the SimSettings task look-up table
     * based on JVM system properties:
     *
     *   -Dcarboncog.data_upload_scale     scales column 5 (data_upload KB)
     *   -Dcarboncog.data_download_scale   scales column 6 (data_download KB)
     *   -Dcarboncog.data_scale            shorthand: applies to BOTH 5 and 6
     *   -Dcarboncog.compute_scale         scales column 7 (task_length MI)
     *
     * Optional per-task-type override:
     *   -Dcarboncog.data_upload_scale.<TYPE_INDEX>=X  e.g. =0  for type 0
     *
     * Defaults are 1.0 (no change). Negative or zero values are clamped
     * to 1e-3 to avoid degenerate divisions inside the simulator.
     */
    private static void applyTaskScalingFromSystemProps(SimSettings ss) {
        double[][] table = ss.getTaskLookUpTable();
        if (table == null) return;
        double dataScale = parseScale("carboncog.data_scale", 1.0);
        double upScale   = parseScale("carboncog.data_upload_scale", dataScale);
        double downScale = parseScale("carboncog.data_download_scale", dataScale);
        double compScale = parseScale("carboncog.compute_scale", 1.0);

        boolean anyChange = (upScale != 1.0) || (downScale != 1.0) || (compScale != 1.0);
        for (int i = 0; i < table.length; i++) {
            double upI = parseScale("carboncog.data_upload_scale." + i, upScale);
            double downI = parseScale("carboncog.data_download_scale." + i, downScale);
            double compI = parseScale("carboncog.compute_scale." + i, compScale);
            table[i][5] = clampPos(table[i][5] * upI);
            table[i][6] = clampPos(table[i][6] * downI);
            table[i][7] = clampPos(table[i][7] * compI);
            if (upI != 1.0 || downI != 1.0 || compI != 1.0) anyChange = true;
        }
        if (anyChange) {
            SimLogger.printLine(String.format(
                    "[CarbonCog] task scaling applied: up=%.3fx down=%.3fx compute=%.3fx",
                    upScale, downScale, compScale));
        }
    }

    private static double parseScale(String key, double fallback) {
        String s = System.getProperty(key);
        if (s == null) return fallback;
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException nfe) {
            return fallback;
        }
    }

    private static double clampPos(double v) {
        return v > 1e-3 ? v : 1e-3;
    }
}
