/*
 * Title:        CarbonCog - Decision Logger
 *
 * Description:
 * Captures per-task cognitive decisions and the CCD score / network
 * state context that produced them.  This is the dataset used to plot
 * CCD prevalence, mode-distribution-vs-congestion, and network-state
 * sensitivity in Paper3.
 */

package edu.boun.edgecloudsim.applications.carboncog.logger;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import edu.boun.edgecloudsim.applications.carboncog.orchestrator.CarbonCogDecision;

public class CarbonCogLogger {

    private final String outputFolder;
    private final String runId;
    private final List<CarbonCogDecision> decisions = new ArrayList<>();

    public CarbonCogLogger(String outputFolder, String runId) {
        this.outputFolder = outputFolder;
        this.runId = runId;
    }

    public void record(CarbonCogDecision d) {
        decisions.add(d);
    }

    public int numRecords() { return decisions.size(); }

    public double averageCcdScore() {
        if (decisions.isEmpty()) return 0;
        double sum = 0;
        int count = 0;
        for (CarbonCogDecision d : decisions) {
            if (Double.isFinite(d.ccdScore)) {
                sum += d.ccdScore;
                count++;
            }
        }
        return count > 0 ? sum / count : 0;
    }

    public double ccdRegimeFraction(double threshold) {
        if (decisions.isEmpty()) return 0;
        long bad = decisions.stream().filter(d -> d.ccdScore > threshold).count();
        return (double) bad / decisions.size();
    }

    public double averageWlanCongestion() {
        if (decisions.isEmpty()) return 0;
        return decisions.stream().mapToDouble(d -> d.wlanCongestion).average().orElse(0);
    }

    public double averageChosenCF() {
        if (decisions.isEmpty()) return 0;
        return decisions.stream().mapToDouble(d -> d.chosenEstimatedCF).average().orElse(0);
    }

    public double averageChosenLatencySec() {
        if (decisions.isEmpty()) return 0;
        return decisions.stream().mapToDouble(d -> d.chosenLatencySec).average().orElse(0);
    }

    public double percentileChosenLatencySec(double pct) {
        if (decisions.isEmpty()) return 0;
        double[] vals = decisions.stream().mapToDouble(d -> d.chosenLatencySec)
                .sorted().toArray();
        int idx = Math.min(vals.length - 1,
                Math.max(0, (int) Math.round(pct / 100.0 * (vals.length - 1))));
        return vals[idx];
    }

    public double sloViolationRate() {
        if (decisions.isEmpty()) return 0;
        long bad = decisions.stream()
                .filter(CarbonCogDecision::predictedSloViolated).count();
        return (double) bad / decisions.size();
    }

    public Map<CarbonCogDecision.Mode, Long> modeDistribution() {
        Map<CarbonCogDecision.Mode, Long> dist =
                new EnumMap<>(CarbonCogDecision.Mode.class);
        for (CarbonCogDecision.Mode m : CarbonCogDecision.Mode.values()) {
            dist.put(m, 0L);
        }
        for (CarbonCogDecision d : decisions) {
            dist.merge(d.mode, 1L, Long::sum);
        }
        return dist;
    }

    public void flush() throws IOException {
        File dir = new File(outputFolder);
        if (!dir.exists()) dir.mkdirs();

        File csv = new File(dir, runId + "_COG_TASKS.csv");
        try (BufferedWriter bw = new BufferedWriter(new FileWriter(csv))) {
            bw.write("task_id,device_id,task_type,arrival_s,mode,"
                    + "target_device_type,target_host,"
                    + "ccd_score,wlan_cong,wan_cong,"
                    + "local_cf,offload_cf,offload_comm_cf,offload_comp_cf,"
                    + "compress_cf,chosen_cf,chosen_lat_s,slo_s,"
                    + "slo_violated,score\n");
            for (CarbonCogDecision d : decisions) {
                bw.write(String.format(
                        "%d,%d,%d,%.3f,%s,%d,%d,"
                        + "%.6f,%.4f,%.4f,"
                        + "%.6f,%.6f,%.6f,%.6f,"
                        + "%.6f,%.6f,%.4f,%.4f,"
                        + "%d,%.6f%n",
                        d.taskId, d.deviceId, d.taskType, d.arrivalTimeSec,
                        d.mode.name(),
                        d.targetDeviceTypeId, d.targetHostId,
                        finiteOrLarge(d.ccdScore),
                        d.wlanCongestion, d.wanCongestion,
                        d.estimatedLocalTotalCF, finiteOrLarge(d.estimatedOffloadTotalCF),
                        d.estimatedOffloadCommCF, d.estimatedOffloadCompCF,
                        finiteOrLarge(d.estimatedCompressOffloadCF),
                        d.chosenEstimatedCF, d.chosenLatencySec,
                        Double.isFinite(d.sloSec) ? d.sloSec : 1e6,
                        d.predictedSloViolated() ? 1 : 0,
                        finiteOrLarge(d.score)));
            }
        }

        File summary = new File(dir, runId + "_COG_SUMMARY.txt");
        try (BufferedWriter bw = new BufferedWriter(new FileWriter(summary))) {
            bw.write("CarbonCog run summary\n");
            bw.write("Run ID:                       " + runId + "\n");
            bw.write("Decisions logged:              " + decisions.size() + "\n");
            bw.write(String.format("Average CCD score:             %.4f%n",
                    averageCcdScore()));
            bw.write(String.format("CCD>1 fraction (CCD regime):   %.4f%n",
                    ccdRegimeFraction(1.0)));
            bw.write(String.format("Average WLAN congestion:       %.4f%n",
                    averageWlanCongestion()));
            bw.write(String.format("Average chosen CF (g):         %.6f%n",
                    averageChosenCF()));
            bw.write(String.format("Average chosen latency (s):    %.4f%n",
                    averageChosenLatencySec()));
            bw.write(String.format("P95 chosen latency (s):        %.4f%n",
                    percentileChosenLatencySec(95.0)));
            bw.write(String.format("P99 chosen latency (s):        %.4f%n",
                    percentileChosenLatencySec(99.0)));
            bw.write(String.format("Predicted SLO violation rate:  %.4f%n",
                    sloViolationRate()));
            Map<CarbonCogDecision.Mode, Long> modes = modeDistribution();
            bw.write("Mode distribution:\n");
            long total = decisions.size();
            for (Map.Entry<CarbonCogDecision.Mode, Long> e : modes.entrySet()) {
                double pct = total > 0 ? 100.0 * e.getValue() / total : 0;
                bw.write(String.format("  %-18s %8d  (%.1f%%)%n",
                        e.getKey().name(), e.getValue(), pct));
            }
        }
    }

    private static double finiteOrLarge(double v) {
        if (Double.isInfinite(v)) return 1e12;
        if (Double.isNaN(v)) return -1.0;
        return v;
    }
}
