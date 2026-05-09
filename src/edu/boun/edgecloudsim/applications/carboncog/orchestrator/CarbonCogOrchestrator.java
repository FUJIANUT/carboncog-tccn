/*
 * Title:        CarbonCog - Cognitive Network-Aware Orchestrator
 *
 * Description:
 * Paper3 orchestrator. For every task, it perceives:
 *   1. live network congestion (WLAN + WAN)
 *   2. spatio-temporal carbon intensity at mobile location, each edge,
 *      and the cloud
 *   3. task data-to-compute ratio
 *
 * It then estimates Communication Carbon Dominance (CCD) for each
 * candidate (LOCAL / OFFLOAD_EDGE / OFFLOAD_CLOUD / COMPRESS_OFFLOAD)
 * and selects the action that minimises *total* end-to-end carbon under
 * deadline-feasibility.
 *
 * Supported policies:
 *   CARBONCOG_THRESHOLD       - rule-based CCD-threshold gate
 *   CARBONCOG_GREEDY          - lowest-total-CF among feasible actions
 *   CARBONCOG_LYAPUNOV        - greedy + comm-carbon virtual queue
 *   CARBONCOG_NETWORK_OBLIVIOUS - control: ignores network state (acts
 *                                 like a CarbonMobile greedy orchestrator
 *                                 but uses CarbonCog's logging path so
 *                                 the experiments are apples-to-apples)
 *   CARBONCOG_ALWAYS_LOCAL    - control: never offloads
 *   CARBONCOG_ALWAYS_OFFLOAD  - control: greedy lowest-CI edge target,
 *                                 ignores comm carbon entirely
 */

package edu.boun.edgecloudsim.applications.carboncog.orchestrator;

import java.util.HashMap;
import java.util.Map;

import org.cloudbus.cloudsim.core.CloudSim;

import edu.boun.edgecloudsim.applications.carbonmobile.carbon.CarbonAccounting;
import edu.boun.edgecloudsim.applications.carbonmobile.carbon.EnergyModel.Tier;
import edu.boun.edgecloudsim.applications.carbonmobile.logger.CarbonLogger;
import edu.boun.edgecloudsim.applications.carbonmobile.orchestrator.BaseCarbonOrchestrator;
import edu.boun.edgecloudsim.applications.carbonmobile.orchestrator.LyapunovQueueManager;
import edu.boun.edgecloudsim.applications.carboncog.carbon.CommCarbonModel;
import edu.boun.edgecloudsim.applications.carboncog.config.CarbonCogSettings;
import edu.boun.edgecloudsim.applications.carboncog.logger.CarbonCogLogger;
import edu.boun.edgecloudsim.core.SimManager;
import edu.boun.edgecloudsim.core.SimSettings;
import edu.boun.edgecloudsim.edge_client.Task;
import edu.boun.edgecloudsim.utils.Location;

public class CarbonCogOrchestrator extends BaseCarbonOrchestrator {

    private final CarbonCogSettings settings;
    private final CommCarbonModel commModel;
    private final CCDAnalyzer ccd;
    private final NetworkStateObserver netObs;
    private final CarbonCogLogger cogLogger;

    private final Map<Integer, CarbonCogDecision> plannedDecisions = new HashMap<>();
    private int numberOfHost;
    private double[] edgeX;
    private double[] edgeY;

    /** Default communication-carbon Lyapunov virtual queue (only used by
     *  CARBONCOG_LYAPUNOV; reset to 0 each run). */
    private double commCarbonQueue = 0.0;
    private double commCarbonBudget = 0.0;  // per-task budget proxy
    private long commCarbonSamples = 0;

    public CarbonCogOrchestrator(String policy, String simScenario,
                                 CarbonAccounting carbonAccounting,
                                 LyapunovQueueManager lyapunov,
                                 CarbonLogger logger,
                                 CommCarbonModel commModel,
                                 CCDAnalyzer ccd,
                                 NetworkStateObserver netObs,
                                 CarbonCogSettings settings,
                                 CarbonCogLogger cogLogger) {
        super(policy, simScenario, carbonAccounting, lyapunov, logger);
        this.settings = settings;
        this.commModel = commModel;
        this.ccd = ccd;
        this.netObs = netObs;
        this.cogLogger = cogLogger;
    }

    @Override
    public void initialize() {
        numberOfHost = SimSettings.getInstance().getNumOfEdgeHosts();
        cacheEdgePositions();
    }

    /**
     * Compute the per-task decision. Called eagerly by the mobile device
     * manager so that the cognitive perception happens at task arrival,
     * not at dispatch (which can be later under congestion).
     */
    public CarbonCogDecision plan(Task task) {
        double now = CloudSim.clock();
        double[] tp = SimSettings.getInstance().getTaskLookUpTable()[task.getTaskType()];

        double wlanCong = netObs.wlanCongestion(now);
        double wanCong = netObs.wanCongestion(now);

        // Always-local control policy: short-circuit.
        if (policy.equalsIgnoreCase("CARBONCOG_ALWAYS_LOCAL")) {
            return makeLocalDecision(task, tp, now, wlanCong, wanCong,
                    "always_local");
        }
        if (policy.equalsIgnoreCase("CARBONCOG_ALWAYS_OFFLOAD")) {
            return planNetworkObliviousOffload(task, tp, now, wlanCong, wanCong,
                    /*ignoreComm=*/true);
        }
        if (policy.equalsIgnoreCase("CARBONCOG_NETWORK_OBLIVIOUS")) {
            return planNetworkObliviousOffload(task, tp, now, wlanCong, wanCong,
                    /*ignoreComm=*/false);
        }

        // ENERGY_AWARE: minimise energy (not carbon). The cognitive
        // orchestrator's CCD-aware path is reused, but the score is
        // replaced by per-tier operational ENERGY (J), so grid CI no
        // longer matters in the decision -- only execution time and
        // power do.  Useful as a non-trivial baseline for the
        // "energy-optimal != carbon-optimal" claim in the discussion.
        if (policy.equalsIgnoreCase("CARBONCOG_ENERGY_AWARE")) {
            return planEnergyAware(task, tp, now, wlanCong, wanCong);
        }

        // FIXED_COMM: cognitive scoring with a CONSTANT congestion
        // estimate (the configured baseline). This isolates the value
        // of having a live network-state observer vs. a static average.
        if (policy.equalsIgnoreCase("CARBONCOG_FIXED_COMM")) {
            double cFixed = settings.getCongestionBaseline();
            return planCognitive(task, tp, now, cFixed, cFixed);
        }

        // ORACLE / Perfect-Sensing Greedy: CCD-aware planning fed the
        // TRUE congestion (no noise overlay) and live CI rather than
        // forecast CI. NOT a global-optimisation oracle; isolates the
        // value of perfect current network-state sensing.
        if (policy.equalsIgnoreCase("CARBONCOG_ORACLE")) {
            double trueWlan = netObs.wlanCongestionTrue(now);
            double trueWan  = netObs.wanCongestionTrue(now);
            return planCognitive(task, tp, now, trueWlan, trueWan);
        }

        // LATENCY_AWARE: pick the candidate that minimises end-to-end
        // latency, ignoring carbon entirely. Useful as a non-trivial
        // baseline showing that pure-latency optimisation differs from
        // carbon-optimal.
        if (policy.equalsIgnoreCase("CARBONCOG_LATENCY_AWARE")) {
            return planLatencyAware(task, tp, now, wlanCong, wanCong);
        }

        // AVG_CONGESTION: CCD-aware scoring with a running mean of
        // the live observer rather than the instantaneous value.
        // Tests whether short-horizon network sensing is necessary.
        if (policy.equalsIgnoreCase("CARBONCOG_AVG_CONG")) {
            double avgWlan = updateAndReadAvgCong(now, wlanCong, /*wan=*/false);
            double avgWan  = updateAndReadAvgCong(now, wanCong, /*wan=*/true);
            return planCognitive(task, tp, now, avgWlan, avgWan);
        }

        return planCognitive(task, tp, now, wlanCong, wanCong);
    }

    // -------- Avg-Congestion baseline state --------
    private double avgWlanCong = 0.0;
    private double avgWanCong = 0.0;
    private long avgCongSamples = 0;

    private double updateAndReadAvgCong(double now, double sample, boolean wan) {
        if (wan) {
            avgWanCong = (avgWanCong * avgCongSamples + sample) / (avgCongSamples + 1);
        } else {
            avgWlanCong = (avgWlanCong * avgCongSamples + sample) / (avgCongSamples + 1);
            avgCongSamples++;  // sample count tracked on the WLAN side
        }
        return wan ? avgWanCong : avgWlanCong;
    }

    /**
     * Latency-aware baseline: choose the candidate with the smallest
     * predicted end-to-end latency.
     */
    private CarbonCogDecision planLatencyAware(Task task, double[] tp, double now,
                                               double wlanCong, double wanCong) {
        double mobileExecSec = mobileExecSeconds(task);
        double targetExecSec = targetExecSeconds(task, /*cloudMips=*/true);

        Candidate localCand = localCandidate(task, tp, now, mobileExecSec);
        Candidate edgeCand = bestEdgeCandidate(task, tp, now,
                mobileExecSec, targetExecSec, wlanCong, /*compress=*/false);
        Candidate cloudCand = cloudCandidate(task, tp, now,
                mobileExecSec, targetExecSec, wanCong, /*compress=*/false);

        Candidate winner = localCand;
        CarbonCogDecision.Mode mode = CarbonCogDecision.Mode.LOCAL;
        double bestLatency = localCand.latencySec;
        if (edgeCand != null && edgeCand.latencySec < bestLatency) {
            bestLatency = edgeCand.latencySec;
            winner = edgeCand;
            mode = CarbonCogDecision.Mode.OFFLOAD;
        }
        if (cloudCand != null && cloudCand.latencySec < bestLatency) {
            bestLatency = cloudCand.latencySec;
            winner = cloudCand;
            mode = CarbonCogDecision.Mode.OFFLOAD;
        }
        return finaliseDecision(task, tp, now, wlanCong, wanCong,
                localCand, edgeCand, cloudCand, /*compress=*/null,
                winner, mode, winner.score);
    }

    private CarbonCogDecision planCognitive(Task task, double[] tp, double now,
                                            double wlanCong, double wanCong) {
        double mobileExecSec = mobileExecSeconds(task);
        double targetExecSec = targetExecSeconds(task, /*cloudMips=*/true);
        Location loc = SimManager.getInstance().getMobilityModel()
                .getLocation(task.getMobileDeviceId(), now);

        // Local candidate
        Candidate localCand = localCandidate(task, tp, now, mobileExecSec);

        // Best edge candidate (offload + compress-offload)
        Candidate bestEdge = bestEdgeCandidate(task, tp, now,
                mobileExecSec, targetExecSec, wlanCong, /*compress=*/false);
        Candidate bestEdgeCompress = settings.isCompressDisabled() ? null
                : bestEdgeCandidate(task, tp, now,
                        mobileExecSec, targetExecSec, wlanCong, /*compress=*/true);

        // Cloud candidate
        Candidate cloudCand = cloudCandidate(task, tp, now,
                mobileExecSec, targetExecSec, wanCong, /*compress=*/false);
        Candidate cloudCandCompress = settings.isCompressDisabled() ? null
                : cloudCandidate(task, tp, now,
                        mobileExecSec, targetExecSec, wanCong, /*compress=*/true);

        // Lyapunov adjustment: penalise comm-carbon proportional to virtual queue
        double penaltyV = settings.getCommCarbonPenaltyV();
        boolean lyap = policy.equalsIgnoreCase("CARBONCOG_LYAPUNOV");

        double localScore = localCand.totalCF;
        double offloadEdgeScore = bestEdge != null
                ? bestEdge.totalCF + (lyap ? penaltyV * commCarbonQueue * bestEdge.commCF : 0)
                : Double.POSITIVE_INFINITY;
        double offloadCloudScore = cloudCand != null
                ? cloudCand.totalCF + (lyap ? penaltyV * commCarbonQueue * cloudCand.commCF : 0)
                : Double.POSITIVE_INFINITY;
        double compressEdgeScore = bestEdgeCompress != null
                ? bestEdgeCompress.totalCF
                  + (lyap ? penaltyV * commCarbonQueue * bestEdgeCompress.commCF : 0)
                : Double.POSITIVE_INFINITY;
        double compressCloudScore = cloudCandCompress != null
                ? cloudCandCompress.totalCF
                  + (lyap ? penaltyV * commCarbonQueue * cloudCandCompress.commCF : 0)
                : Double.POSITIVE_INFINITY;

        // Threshold-based gate (Paper3's "rule-based" baseline)
        if (policy.equalsIgnoreCase("CARBONCOG_THRESHOLD")) {
            double bestEdgeCcd = bestEdge != null
                    ? bestEdge.ccd : Double.POSITIVE_INFINITY;
            double cloudCcd = cloudCand != null
                    ? cloudCand.ccd : Double.POSITIVE_INFINITY;
            double thr = settings.getCcdThreshold();
            if (bestEdgeCcd <= thr || cloudCcd <= thr) {
                Candidate winner = pickByScore(bestEdge, cloudCand);
                return finaliseDecision(task, tp, now, wlanCong, wanCong,
                        localCand, bestEdge, cloudCand, bestEdgeCompress,
                        winner, winner == bestEdge ? CarbonCogDecision.Mode.OFFLOAD
                                                    : CarbonCogDecision.Mode.OFFLOAD,
                        winner.score);
            }
            // CCD too high -> compress-then-offload if still feasible
            Candidate compressBest = settings.isCompressDisabled() ? null
                    : pickByScore(bestEdgeCompress, cloudCandCompress);
            if (compressBest != null
                    && compressBest.totalCF < localCand.totalCF) {
                return finaliseDecision(task, tp, now, wlanCong, wanCong,
                        localCand, bestEdge, cloudCand, bestEdgeCompress,
                        compressBest, CarbonCogDecision.Mode.COMPRESS_OFFLOAD,
                        compressBest.score);
            }
            return finaliseDecision(task, tp, now, wlanCong, wanCong,
                    localCand, bestEdge, cloudCand, bestEdgeCompress,
                    localCand, CarbonCogDecision.Mode.LOCAL, localScore);
        }

        // GREEDY / LYAPUNOV: choose the lowest-score feasible candidate.
        // The cog_disable_cognitive_local flag forces the policy to
        // never pick LOCAL (used for the "spatial-only" comparator in
        // RQ4 to isolate the value of the LOCAL-mode decision).
        boolean allowLocal = !settings.isCognitiveLocalDisabled();

        double bestScore = allowLocal ? localScore : Double.POSITIVE_INFINITY;
        Candidate bestCand = allowLocal ? localCand : null;
        CarbonCogDecision.Mode bestMode = allowLocal
                ? CarbonCogDecision.Mode.LOCAL
                : CarbonCogDecision.Mode.OFFLOAD;

        if (offloadEdgeScore < bestScore) {
            bestScore = offloadEdgeScore;
            bestCand = bestEdge;
            bestMode = CarbonCogDecision.Mode.OFFLOAD;
        }
        if (offloadCloudScore < bestScore) {
            bestScore = offloadCloudScore;
            bestCand = cloudCand;
            bestMode = CarbonCogDecision.Mode.OFFLOAD;
        }
        if (compressEdgeScore < bestScore) {
            bestScore = compressEdgeScore;
            bestCand = bestEdgeCompress;
            bestMode = CarbonCogDecision.Mode.COMPRESS_OFFLOAD;
        }
        if (compressCloudScore < bestScore) {
            bestScore = compressCloudScore;
            bestCand = cloudCandCompress;
            bestMode = CarbonCogDecision.Mode.COMPRESS_OFFLOAD;
        }
        if (bestCand == null) {
            // Safety net: if disable_cognitive_local removed every
            // option, fall back to the local candidate so the task is
            // still placed.
            bestCand = localCand;
            bestMode = CarbonCogDecision.Mode.LOCAL;
            bestScore = localScore;
        }
        return finaliseDecision(task, tp, now, wlanCong, wanCong,
                localCand, bestEdge, cloudCand, bestEdgeCompress,
                bestCand, bestMode, bestScore);
    }

    /**
     * Energy-aware baseline: pick the candidate that minimises an
     * approximate execution-energy proxy, ignoring grid CI entirely.
     * The proxy is execSeconds * representative power per tier
     * (mobile ~3.5W, edge per-VM share ~125W, cloud per-VM share ~50W),
     * plus a comm-energy term proportional to data * (1+alpha c^2)/(B(1-beta c))
     * to capture the data-vs-compute trade-off.
     */
    private CarbonCogDecision planEnergyAware(Task task, double[] tp, double now,
                                              double wlanCong, double wanCong) {
        double mobileExecSec = mobileExecSeconds(task);
        double targetExecSec = targetExecSeconds(task, /*cloudMips=*/true);
        double dataUpKB = tp[5];
        double dataDownKB = tp[6];

        // Representative average power (W).
        double pMobile = 2.5;
        double pEdgePerVm = 125.0;
        double pCloudPerVm = 50.0;

        double bwWlan = SimSettings.getInstance().getWlanBandwidth() / 1000.0;
        double bwWan  = SimSettings.getInstance().getWanBandwidth() / 1000.0;
        double commEnergyEdge = commModel.effectiveTxSeconds(dataUpKB + dataDownKB,
                bwWlan, wlanCong) * settings.getCommLinkPowerWlan();
        double commEnergyCloud = commModel.effectiveTxSeconds(dataUpKB + dataDownKB,
                bwWan, wanCong) * settings.getCommLinkPowerWan();

        double localEnergy  = pMobile * mobileExecSec;
        double edgeEnergy   = pEdgePerVm * targetExecSec + commEnergyEdge;
        double cloudEnergy  = pCloudPerVm * targetExecSec + commEnergyCloud;

        // Pick the lowest-energy candidate.
        Candidate localCand = localCandidate(task, tp, now, mobileExecSec);
        Candidate edgeCand  = bestEdgeCandidate(task, tp, now,
                mobileExecSec, targetExecSec, wlanCong, /*compress=*/false);
        Candidate cloudCand = cloudCandidate(task, tp, now,
                mobileExecSec, targetExecSec, wanCong, /*compress=*/false);

        Candidate winner = localCand;
        CarbonCogDecision.Mode mode = CarbonCogDecision.Mode.LOCAL;
        double bestEnergy = localEnergy;
        if (edgeCand != null && edgeEnergy < bestEnergy) {
            bestEnergy = edgeEnergy; winner = edgeCand;
            mode = CarbonCogDecision.Mode.OFFLOAD;
        }
        if (cloudCand != null && cloudEnergy < bestEnergy) {
            bestEnergy = cloudEnergy; winner = cloudCand;
            mode = CarbonCogDecision.Mode.OFFLOAD;
        }
        return finaliseDecision(task, tp, now, wlanCong, wanCong,
                localCand, edgeCand, cloudCand, /*compress=*/null,
                winner, mode, winner.score);
    }

    private CarbonCogDecision planNetworkObliviousOffload(Task task, double[] tp,
                                                          double now,
                                                          double wlanCong,
                                                          double wanCong,
                                                          boolean ignoreComm) {
        // For these control policies we still compute carbon estimates the
        // same way, but ignore network congestion in the cost (we set
        // congestion=0 in the comm-carbon term while keeping the actual
        // runtime simulator behaviour).
        double useCong = ignoreComm ? 0.0 : 0.0; // both control variants ignore comm
        double mobileExecSec = mobileExecSeconds(task);
        double targetExecSec = targetExecSeconds(task, true);
        Location loc = SimManager.getInstance().getMobilityModel()
                .getLocation(task.getMobileDeviceId(), now);

        Candidate localCand = localCandidate(task, tp, now, mobileExecSec);
        Candidate bestEdge = bestEdgeCandidate(task, tp, now,
                mobileExecSec, targetExecSec, useCong, false);
        Candidate cloudCand = cloudCandidate(task, tp, now,
                mobileExecSec, targetExecSec, useCong, false);

        Candidate winner = bestEdge;
        if (winner == null || (cloudCand != null && cloudCand.totalCF < winner.totalCF)) {
            winner = cloudCand;
        }
        if (winner == null) winner = localCand;

        CarbonCogDecision.Mode mode = (winner == localCand)
                ? CarbonCogDecision.Mode.LOCAL
                : CarbonCogDecision.Mode.OFFLOAD;
        return finaliseDecision(task, tp, now, wlanCong, wanCong,
                localCand, bestEdge, cloudCand, /*compress=*/null,
                winner, mode, winner.score);
    }

    private CarbonCogDecision makeLocalDecision(Task task, double[] tp, double now,
                                                double wlanCong, double wanCong,
                                                String reason) {
        double mobileExecSec = mobileExecSeconds(task);
        Candidate localCand = localCandidate(task, tp, now, mobileExecSec);
        return finaliseDecision(task, tp, now, wlanCong, wanCong,
                localCand, null, null, null, localCand,
                CarbonCogDecision.Mode.LOCAL, localCand.score);
    }

    private CarbonCogDecision finaliseDecision(Task task, double[] tp, double now,
                                               double wlanCong, double wanCong,
                                               Candidate localCand, Candidate edgeCand,
                                               Candidate cloudCand, Candidate compressCand,
                                               Candidate winner,
                                               CarbonCogDecision.Mode mode,
                                               double score) {
        double bestOffloadCF = Double.POSITIVE_INFINITY;
        double bestOffloadCommCF = 0;
        double bestOffloadCompCF = 0;
        Candidate offloadProbe = edgeCand;
        if (offloadProbe == null
                || (cloudCand != null && cloudCand.totalCF < offloadProbe.totalCF)) {
            offloadProbe = cloudCand;
        }
        if (offloadProbe != null) {
            bestOffloadCF = offloadProbe.totalCF;
            bestOffloadCommCF = offloadProbe.commCF;
            bestOffloadCompCF = offloadProbe.compCF;
        }
        double compressCF = (compressCand != null) ? compressCand.totalCF
                : Double.POSITIVE_INFINITY;
        double ccdScore = (offloadProbe != null) ? offloadProbe.ccd
                : Double.POSITIVE_INFINITY;

        double[] tpForSlo = SimSettings.getInstance()
                .getTaskLookUpTable()[task.getTaskType()];
        double sloSec = (tpForSlo.length >= 14 && tpForSlo[13] > 0)
                ? tpForSlo[13] : Double.POSITIVE_INFINITY;

        CarbonCogDecision decision = new CarbonCogDecision(
                task.getCloudletId(), task.getMobileDeviceId(),
                task.getTaskType(), now,
                mode, winner.deviceTypeId, winner.hostId,
                ccdScore, wlanCong, wanCong,
                localCand.totalCF, bestOffloadCF, bestOffloadCommCF,
                bestOffloadCompCF, compressCF,
                winner.totalCF, winner.latencySec, sloSec, score);

        plannedDecisions.put(task.getCloudletId(), decision);
        if (cogLogger != null) cogLogger.record(decision);

        // Feed queue-driven congestion observer (Reviewer 02 2.7).
        // Pure LOCAL execution does not load the network.
        if (winner.deviceTypeId == SimSettings.GENERIC_EDGE_DEVICE_ID) {
            netObs.recordOffload(/*wan=*/false);
        } else if (winner.deviceTypeId == SimSettings.CLOUD_DATACENTER_ID) {
            netObs.recordOffload(/*wan=*/true);
        }

        // Update Lyapunov virtual queue for comm carbon with the actual
        // chosen decision.
        commCarbonSamples++;
        commCarbonBudget = (commCarbonBudget * (commCarbonSamples - 1)
                + winner.commCF) / commCarbonSamples;
        commCarbonQueue = Math.max(0, commCarbonQueue
                + winner.commCF - commCarbonBudget);

        return decision;
    }

    @Override
    protected Target pickTarget(Task task) {
        CarbonCogDecision decision = plannedDecisions.remove(task.getCloudletId());
        if (decision == null) {
            decision = plan(task);
            plannedDecisions.remove(task.getCloudletId());
        }
        // Cache decision so the recordChosenCF override below can apply
        // the matching per-VM-shared accounting and (for COMPRESS_OFFLOAD)
        // the compressed payload size + compression CPU cost.
        recentDecisions.put(task.getCloudletId(), decision);
        return new Target(decision.targetDeviceTypeId, decision.targetHostId);
    }

    /** Decision cache consumed by recordChosenCF; entries are removed
     *  after recording. */
    private final Map<Integer, CarbonCogDecision> recentDecisions = new HashMap<>();

    /**
     * CarbonCog-specific accounting that:
     *   1) applies per-VM sharing to operational compute carbon at the
     *      target tier (matching CCDAnalyzer's perception);
     *   2) for COMPRESS_OFFLOAD, charges the compression CPU energy at
     *      the mobile tier and uses the compressed up-link size.
     *
     * Falls back to the base implementation if no CarbonCog decision
     * is available for the task (e.g. in mixed-policy runs).
     */
    @Override
    protected void recordChosenCF(Task task, Target t) {
        CarbonCogDecision decision = recentDecisions.remove(task.getCloudletId());
        if (decision == null) {
            super.recordChosenCF(task, t);
            return;
        }
        recordCarbonCogTask(task, t, decision);
    }

    private void recordCarbonCogTask(Task task, Target t, CarbonCogDecision decision) {
        double now = CloudSim.clock();
        double[] tp = SimSettings.getInstance().getTaskLookUpTable()[task.getTaskType()];
        double dataUpKB = tp[5];
        double dataDownKB = tp[6];
        double mobileExecSec = mobileExecSeconds(task);
        double targetExecSec = targetExecSeconds(task, /*cloudMips=*/true);
        int devId = task.getMobileDeviceId();

        int tier;
        int nodeId;
        double opComp = 0;
        double opComm = 0;
        double emb = 0;
        double execSeconds;
        double sharing;

        if (t.deviceTypeId == SimSettings.MOBILE_DATACENTER_ID) {
            // LOCAL execution
            tier = 0;
            nodeId = devId;
            execSeconds = mobileExecSec;
            opComp = carbonAccounting.computeOperationalCF(devId,
                    edu.boun.edgecloudsim.applications.carbonmobile.carbon
                            .EnergyModel.Tier.MOBILE,
                    tp[11] / 100.0, mobileExecSec, now);
            // Local execution has zero radio comm carbon (no offload).
            opComm = 0;
            emb = carbonAccounting.embodiedCF(
                    edu.boun.edgecloudsim.applications.carbonmobile.carbon
                            .EnergyModel.Tier.MOBILE,
                    mobileExecSec, 1);
        } else {
            boolean isEdge = (t.deviceTypeId == SimSettings.GENERIC_EDGE_DEVICE_ID);
            tier = isEdge ? 1 : 2;
            nodeId = isEdge ? t.hostId : -1;
            execSeconds = targetExecSec;
            sharing = isEdge ? 4.0 : 8.0;
            double util = isEdge ? tp[9] / 100.0 : tp[10] / 100.0;
            double bw = isEdge
                    ? SimSettings.getInstance().getWlanBandwidth() / 1000.0
                    : SimSettings.getInstance().getWanBandwidth() / 1000.0;
            double linkPower = isEdge
                    ? settings.getCommLinkPowerWlan()
                    : settings.getCommLinkPowerWan();
            edu.boun.edgecloudsim.applications.carbonmobile.carbon.EnergyModel.Tier
                    targetTier = isEdge
                    ? edu.boun.edgecloudsim.applications.carbonmobile.carbon
                            .EnergyModel.Tier.EDGE
                    : edu.boun.edgecloudsim.applications.carbonmobile.carbon
                            .EnergyModel.Tier.CLOUD;

            // Per-VM-shared operational compute carbon at the target.
            opComp = carbonAccounting.computeOperationalCF(nodeId, targetTier,
                    util, targetExecSec, now) / sharing;

            // Communication carbon uses the TRUE congestion (recording
            // path), not the noisy observation. This is what makes RQ5
            // honest: a cognitive agent acting on a noisy congestion
            // estimate still pays the real congestion cost.
            double cong = isEdge
                    ? netObs.wlanCongestionTrue(now)
                    : netObs.wanCongestionTrue(now);
            double dataUpEffectiveKB = decision.mode
                    == CarbonCogDecision.Mode.COMPRESS_OFFLOAD
                    ? dataUpKB * settings.getCompressionRatio()
                    : dataUpKB;
            opComm = commModel.commCarbonG(dataUpEffectiveKB, bw, linkPower,
                    devId, nodeId, now, cong)
                    + commModel.commCarbonG(dataDownKB, bw, linkPower,
                    devId, nodeId, now, cong);

            emb = carbonAccounting.embodiedCF(targetTier, targetExecSec,
                    (int) sharing);

            // For COMPRESS_OFFLOAD the user spends extra CPU at the
            // mobile tier to compress; charge that here and treat its
            // CI as the user-side grid.
            if (decision.mode == CarbonCogDecision.Mode.COMPRESS_OFFLOAD) {
                double mips = SimSettings.getInstance().getMipsForMobileVM();
                if (mips <= 0) mips = 5000;
                double compressionInstr = dataUpKB
                        * settings.getCompressionCyclesPerKB() / 1e6;
                double compressSec = compressionInstr / Math.max(mips, 1.0);
                double compressUtil = Math.min(1.0,
                        (tp[11] / 100.0) + 0.3);
                opComp += carbonAccounting.computeOperationalCF(devId,
                        edu.boun.edgecloudsim.applications.carbonmobile
                                .carbon.EnergyModel.Tier.MOBILE,
                        compressUtil, compressSec, now)
                        * settings.getCompressionCarbonOverhead();
            }
        }

        double migrationCF = 0.0;
        Integer prevEdge = userCurrentEdge.get(devId);
        if (t.deviceTypeId == SimSettings.GENERIC_EDGE_DEVICE_ID) {
            if (prevEdge != null && prevEdge >= 0 && prevEdge != t.hostId) {
                double bwManMbps = SimSettings.getInstance().getManBandwidth() / 1000.0;
                if (bwManMbps <= 0) bwManMbps = 50;
                migrationCF = carbonAccounting.migrationCF(
                        MIGRATION_STATE_KB, bwManMbps,
                        12.0, prevEdge, now);
            }
            userCurrentEdge.put(devId, t.hostId);
        } else {
            userCurrentEdge.put(devId, -1);
        }

        double q = (lyapunov != null) ? lyapunov.getQ() : 0.0;
        double total = opComp + opComm + emb + migrationCF;
        if (lyapunov != null) {
            lyapunov.update(now, total);
        }

        double slo = (tp.length >= 14 && tp[13] > 0)
                ? tp[13] : Double.POSITIVE_INFINITY;
        double netLat = (t.deviceTypeId == SimSettings.MOBILE_DATACENTER_ID)
                ? 0.0
                : decision.chosenLatencySec;
        double e2eLat = execSeconds + netLat;
        boolean qosViolated = e2eLat > slo;

        logger.recordTask(new edu.boun.edgecloudsim.applications.carbonmobile
                .logger.CarbonLogger.TaskRecord(
                ++cogRecordCounter, devId, tier, nodeId,
                now, now + execSeconds,
                opComp, opComm, emb, migrationCF, e2eLat, qosViolated, q));
    }

    private int cogRecordCounter = 0;

    public CarbonCogDecision getOrPlan(Task task) {
        CarbonCogDecision d = plannedDecisions.get(task.getCloudletId());
        if (d != null) return d;
        return plan(task);
    }

    public void bindDecision(Task task, CarbonCogDecision decision) {
        plannedDecisions.put(task.getCloudletId(), decision);
    }

    // ---------------- candidate helpers ----------------

    private Candidate localCandidate(Task task, double[] tp, double now,
                                     double mobileExecSec) {
        double utilMobile = tp[11] / 100.0;
        // Mobile compute carbon (operational)
        double opComp = carbonAccounting.computeOperationalCF(task.getMobileDeviceId(),
                Tier.MOBILE, utilMobile, mobileExecSec, now);
        double emb = carbonAccounting.embodiedCF(Tier.MOBILE, mobileExecSec, 1);
        double total = opComp + emb;
        return new Candidate(SimSettings.MOBILE_DATACENTER_ID, -1,
                /*commCF*/0.0, /*compCF*/opComp, /*embCF*/emb, total,
                mobileExecSec, /*ccd*/0.0, total);
    }

    private Candidate bestEdgeCandidate(Task task, double[] tp, double now,
                                        double mobileExecSec, double targetExecSec,
                                        double congestion, boolean compress) {
        Candidate best = null;
        for (int h = 0; h < numberOfHost; h++) {
            Candidate c = edgeCandidateForHost(task, tp, now,
                    mobileExecSec, targetExecSec, h, congestion, compress);
            if (c == null) continue;
            if (best == null || c.totalCF < best.totalCF) best = c;
        }
        return best;
    }

    private Candidate edgeCandidateForHost(Task task, double[] tp, double now,
                                           double mobileExecSec, double targetExecSec,
                                           int hostId,
                                           double congestion, boolean compress) {
        if (!hasEdgeCapacity(task, hostId)) return null;
        double bw = SimSettings.getInstance().getWlanBandwidth() / 1000.0;
        double linkPower = settings.getCommLinkPowerWlan();

        // Edge VM sharing factor: each edge typically multiplexes 2-4
        // VMs per host. We use 4 as a representative average.
        CCDAnalyzer.Estimate est = compress
                ? ccd.estimateCompressOffload(tp, mobileExecSec, targetExecSec,
                        Tier.EDGE, hostId, task.getMobileDeviceId(),
                        now, congestion, bw, linkPower, 4)
                : ccd.estimateOffload(tp, mobileExecSec, targetExecSec,
                        Tier.EDGE, hostId, task.getMobileDeviceId(),
                        now, congestion, bw, linkPower, 4);

        double txSec = commModel.effectiveTxSeconds(
                tp[5] * (compress ? settings.getCompressionRatio() : 1.0)
                        + tp[6],
                bw, congestion);
        double latency = txSec + targetExecSec
                + SimSettings.getInstance().getInternalLanDelay();

        return new Candidate(SimSettings.GENERIC_EDGE_DEVICE_ID, hostId,
                est.commCF, est.compCFTarget, est.embCFTarget, est.totalTargetCF,
                latency, est.ccdScore, est.totalTargetCF);
    }

    private Candidate cloudCandidate(Task task, double[] tp, double now,
                                     double mobileExecSec, double targetExecSec,
                                     double congestion, boolean compress) {
        double bw = SimSettings.getInstance().getWanBandwidth() / 1000.0;
        double linkPower = settings.getCommLinkPowerWan();

        // Cloud VM sharing: 8x-16x typical for hyperscale. Use 8 here.
        CCDAnalyzer.Estimate est = compress
                ? ccd.estimateCompressOffload(tp, mobileExecSec, targetExecSec,
                        Tier.CLOUD, -1, task.getMobileDeviceId(),
                        now, congestion, bw, linkPower, 8)
                : ccd.estimateOffload(tp, mobileExecSec, targetExecSec,
                        Tier.CLOUD, -1, task.getMobileDeviceId(),
                        now, congestion, bw, linkPower, 8);

        double txSec = commModel.effectiveTxSeconds(
                tp[5] * (compress ? settings.getCompressionRatio() : 1.0)
                        + tp[6],
                bw, congestion);
        double latency = txSec + targetExecSec
                + 2.0 * SimSettings.getInstance().getWanPropagationDelay();

        return new Candidate(SimSettings.CLOUD_DATACENTER_ID, -1,
                est.commCF, est.compCFTarget, est.embCFTarget, est.totalTargetCF,
                latency, est.ccdScore, est.totalTargetCF);
    }

    private Candidate pickByScore(Candidate a, Candidate b) {
        if (a == null) return b;
        if (b == null) return a;
        return a.totalCF <= b.totalCF ? a : b;
    }

    private double mobileExecSeconds(Task task) {
        int mips = SimSettings.getInstance().getMipsForMobileVM();
        if (mips <= 0) mips = 5000;
        return task.getCloudletLength() / (double) mips;
    }

    private double targetExecSeconds(Task task, boolean cloudMips) {
        int mips = cloudMips
                ? SimSettings.getInstance().getMipsForCloudVM()
                : Math.max(1, SimSettings.getInstance().getMipsForMobileVM());
        return task.getCloudletLength() / (double) mips;
    }

    private void cacheEdgePositions() {
        org.w3c.dom.Document doc = SimSettings.getInstance().getEdgeDevicesDocument();
        org.w3c.dom.NodeList list = doc.getElementsByTagName("datacenter");
        edgeX = new double[list.getLength()];
        edgeY = new double[list.getLength()];
        for (int i = 0; i < list.getLength(); i++) {
            org.w3c.dom.Element loc = (org.w3c.dom.Element)
                    ((org.w3c.dom.Element) list.item(i))
                            .getElementsByTagName("location").item(0);
            edgeX[i] = Double.parseDouble(loc.getElementsByTagName("x_pos").item(0).getTextContent());
            edgeY[i] = Double.parseDouble(loc.getElementsByTagName("y_pos").item(0).getTextContent());
        }
    }

    private static class Candidate {
        final int deviceTypeId;
        final int hostId;
        final double commCF;
        final double compCF;
        final double embCF;
        final double totalCF;
        final double latencySec;
        final double ccd;
        final double score;

        Candidate(int deviceTypeId, int hostId, double commCF, double compCF, double embCF,
                  double totalCF, double latencySec, double ccd, double score) {
            this.deviceTypeId = deviceTypeId;
            this.hostId = hostId;
            this.commCF = commCF;
            this.compCF = compCF;
            this.embCF = embCF;
            this.totalCF = totalCF;
            this.latencySec = latencySec;
            this.ccd = ccd;
            this.score = score;
        }
    }
}
