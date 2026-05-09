/*
 * Title:        CarbonCog - Decision Record
 *
 * Description:
 * Captures the cognitive orchestrator's per-task decision plus all the
 * intermediate quantities a reviewer would want to see (CCD score,
 * congestion level, communication vs computation carbon estimates,
 * and the chosen action mode).
 */

package edu.boun.edgecloudsim.applications.carboncog.orchestrator;

public class CarbonCogDecision {

    public enum Mode {
        /** Network-side carbon dominates; execute on device. */
        LOCAL,
        /** Network is clear and edge/cloud CI differential justifies offload. */
        OFFLOAD,
        /** Compress payload locally, then offload. */
        COMPRESS_OFFLOAD
    }

    public final int taskId;
    public final int deviceId;
    public final int taskType;
    public final double arrivalTimeSec;

    public final Mode mode;
    public final int targetDeviceTypeId;
    public final int targetHostId;

    public final double ccdScore;
    public final double wlanCongestion;
    public final double wanCongestion;

    public final double estimatedLocalTotalCF;
    public final double estimatedOffloadTotalCF;
    public final double estimatedOffloadCommCF;
    public final double estimatedOffloadCompCF;
    public final double estimatedCompressOffloadCF;
    public final double chosenEstimatedCF;
    public final double chosenLatencySec;
    public final double sloSec;
    public final double score;

    public CarbonCogDecision(int taskId, int deviceId, int taskType,
                             double arrivalTimeSec,
                             Mode mode, int targetDeviceTypeId, int targetHostId,
                             double ccdScore, double wlanCongestion, double wanCongestion,
                             double estimatedLocalTotalCF, double estimatedOffloadTotalCF,
                             double estimatedOffloadCommCF, double estimatedOffloadCompCF,
                             double estimatedCompressOffloadCF,
                             double chosenEstimatedCF, double chosenLatencySec,
                             double sloSec, double score) {
        this.taskId = taskId;
        this.deviceId = deviceId;
        this.taskType = taskType;
        this.arrivalTimeSec = arrivalTimeSec;
        this.mode = mode;
        this.targetDeviceTypeId = targetDeviceTypeId;
        this.targetHostId = targetHostId;
        this.ccdScore = ccdScore;
        this.wlanCongestion = wlanCongestion;
        this.wanCongestion = wanCongestion;
        this.estimatedLocalTotalCF = estimatedLocalTotalCF;
        this.estimatedOffloadTotalCF = estimatedOffloadTotalCF;
        this.estimatedOffloadCommCF = estimatedOffloadCommCF;
        this.estimatedOffloadCompCF = estimatedOffloadCompCF;
        this.estimatedCompressOffloadCF = estimatedCompressOffloadCF;
        this.chosenEstimatedCF = chosenEstimatedCF;
        this.chosenLatencySec = chosenLatencySec;
        this.sloSec = sloSec;
        this.score = score;
    }

    /** True if the orchestrator's own latency estimate exceeds the SLO. */
    public boolean predictedSloViolated() {
        return Double.isFinite(sloSec) && chosenLatencySec > sloSec;
    }
}
