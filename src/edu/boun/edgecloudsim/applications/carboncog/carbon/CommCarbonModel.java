/*
 * Title:        CarbonCog - Communication Carbon Model
 *
 * Description:
 * Paper3 extension that turns communication carbon from a passive cost
 * into a first-class, network-state-dependent quantity.
 *
 * Three pieces are layered on top of CarbonAccounting.commCF():
 *
 *   1) Congestion-dependent retransmission overhead.  As the active
 *      flow count approaches link capacity, retransmissions and queueing
 *      raise the effective bytes-per-payload ratio.  We model this with
 *      a simple convex factor:
 *          retx_factor(c) = 1 + scale * c^2
 *      where c in [0,1] is the congestion level.
 *
 *   2) Effective bandwidth derating.  Under congestion, per-flow
 *      throughput drops, lengthening transmission time and therefore
 *      energy:
 *          bw_eff = bw_nominal * (1 - 0.7 * c)
 *
 *   3) Communication-side CI boost.  Base stations and aggregation
 *      switches sit in the access network, often on a different (and
 *      generally older / dirtier) grid than the edge data centre.  The
 *      CI used for comm-segment carbon is multiplied by
 *      `commCiBoostFactor`.
 *
 * The result is a comm-carbon estimate that varies with both the task's
 * data size AND the live network state, which is exactly the variable
 * CarbonCog needs to perceive in order to learn the CCD regime.
 */

package edu.boun.edgecloudsim.applications.carboncog.carbon;

import edu.boun.edgecloudsim.applications.carbonmobile.carbon.CarbonAccounting;
import edu.boun.edgecloudsim.applications.carbonmobile.carbon.CarbonIntensityProvider;
import edu.boun.edgecloudsim.applications.carbonmobile.carbon.EnergyModel;
import edu.boun.edgecloudsim.applications.carboncog.config.CarbonCogSettings;

public class CommCarbonModel {

    private static final double J_PER_KWH = 3.6e6;
    /**
     * Default bandwidth-derating slope $\beta$ used when the operator
     * does not override `carboncog.beta` via a JVM property.
     */
    private static final double BW_DERATE_SLOPE = 0.7;

    private final CarbonAccounting carbonAccounting;
    private final CarbonIntensityProvider ciProvider;
    private final EnergyModel energyModel;
    private final CarbonCogSettings settings;

    public CommCarbonModel(CarbonAccounting carbonAccounting,
                           CarbonIntensityProvider ciProvider,
                           EnergyModel energyModel,
                           CarbonCogSettings settings) {
        this.carbonAccounting = carbonAccounting;
        this.ciProvider = ciProvider;
        this.energyModel = energyModel;
        this.settings = settings;
    }

    /**
     * Convex retransmission overhead under congestion. Returns >= 1.
     * The exponent in $1+\alpha c^2$ is exposed via the
     * `carboncog.alpha` JVM property (defaults to the
     * `cog_congestion_scale` config key), so the RQ-sensitivity
     * sweeps in the companion repository can override it without
     * editing source.
     */
    public double retxFactor(double congestion) {
        double c = clamp01(congestion);
        return 1.0 + alphaOverride() * c * c;
    }

    /**
     * Bandwidth derating multiplier in (0, 1]. Capped at 0.05 to avoid
     * runaway transmission times in the worst case. The slope $\beta$
     * is exposed via the `carboncog.beta` JVM property.
     */
    public double bandwidthDeratingFactor(double congestion) {
        double c = clamp01(congestion);
        return Math.max(0.05, 1.0 - betaOverride() * c);
    }

    private double alphaOverride() {
        String s = System.getProperty("carboncog.alpha");
        if (s != null) {
            try { return Double.parseDouble(s); }
            catch (NumberFormatException ignored) { /* fall through */ }
        }
        return settings.getCongestionScale();
    }

    private double betaOverride() {
        String s = System.getProperty("carboncog.beta");
        if (s != null) {
            try { return Double.parseDouble(s); }
            catch (NumberFormatException ignored) { /* fall through */ }
        }
        return BW_DERATE_SLOPE;
    }

    /**
     * Effective communication carbon for one segment under live state,
     * using the weighted user/backhaul/target CI of paper Eq. (5).
     *
     * @param dataKB         payload size (KB)
     * @param bwMbpsNominal  nominal link bandwidth (Mbps)
     * @param linkPower      base link power (W)
     * @param userNodeId     mobile-device id (for CI_user lookup)
     * @param targetNodeId   target node id (for CI_target lookup);
     *                       use -1 for the cloud
     * @param simTime        current simulation time (s)
     * @param congestion     congestion level in [0,1]
     */
    public double commCarbonG(double dataKB, double bwMbpsNominal, double linkPower,
                              int userNodeId, int targetNodeId,
                              double simTime, double congestion) {
        if (dataKB <= 0) return 0;
        double bwEff = bwMbpsNominal * bandwidthDeratingFactor(congestion);
        double effDataKB = dataKB * retxFactor(congestion);
        double energyJ = energyModel.commEnergy(effDataKB, bwEff, linkPower);
        double ci = weightedCommCi(ciProvider.getCI(userNodeId, simTime),
                                   ciProvider.getCI(targetNodeId, simTime), simTime);
        return (energyJ / J_PER_KWH) * ci;
    }

    /**
     * Forecast variant for orchestrators that score candidate actions.
     */
    public double commCarbonForecastG(double dataKB, double bwMbpsNominal, double linkPower,
                                      int userNodeId, int targetNodeId,
                                      double simTime, double congestion) {
        if (dataKB <= 0) return 0;
        double bwEff = bwMbpsNominal * bandwidthDeratingFactor(congestion);
        double effDataKB = dataKB * retxFactor(congestion);
        double energyJ = energyModel.commEnergy(effDataKB, bwEff, linkPower);
        double ci = weightedCommCi(ciProvider.getForecastCI(userNodeId, simTime),
                                   ciProvider.getForecastCI(targetNodeId, simTime), simTime);
        return (energyJ / J_PER_KWH) * ci;
    }

    /**
     * Combine user-side, backhaul, and target-side CI per paper Eq. (5).
     * The backhaul contribution uses a system-wide average of the
     * region traces (we approximate with the mean of user and target).
     */
    private double weightedCommCi(double ciUser, double ciTarget, double simTime) {
        if (ciUser < 0) ciUser = 400;
        if (ciTarget < 0) ciTarget = 400;
        double ciBackhaul = 0.5 * (ciUser + ciTarget);
        double ci = settings.getCommCiOmegaUser() * ciUser
                  + settings.getCommCiOmegaBackhaul() * ciBackhaul
                  + settings.getCommCiOmegaTarget() * ciTarget;
        return ci * settings.getCommCiBoostFactor();
    }

    // ---- Backwards-compatibility shims for older 4-arg call sites. ----
    public double commCarbonG(double dataKB, double bwMbpsNominal, double linkPower,
                              int associatedNode, double simTime, double congestion) {
        return commCarbonG(dataKB, bwMbpsNominal, linkPower,
                           associatedNode, associatedNode, simTime, congestion);
    }

    public double commCarbonForecastG(double dataKB, double bwMbpsNominal, double linkPower,
                                      int associatedNode, double simTime, double congestion) {
        return commCarbonForecastG(dataKB, bwMbpsNominal, linkPower,
                                   associatedNode, associatedNode, simTime, congestion);
    }

    /**
     * Effective transmission seconds for the data given current congestion.
     */
    public double effectiveTxSeconds(double dataKB, double bwMbpsNominal, double congestion) {
        if (dataKB <= 0) return 0;
        double bwEff = bwMbpsNominal * bandwidthDeratingFactor(congestion);
        double effDataKB = dataKB * retxFactor(congestion);
        double dataMb = effDataKB * 8.0 / 1024.0;
        return dataMb / Math.max(bwEff, 1e-6);
    }

    /**
     * Convenience wrapper returning the Lyapunov virtual-queue adjusted
     * comm carbon: we expose the raw value for now; the queue is updated
     * by the orchestrator after dispatch.
     */
    public CarbonAccounting getBaseAccounting() { return carbonAccounting; }

    private static double clamp01(double v) {
        if (v < 0) return 0;
        if (v > 1) return 1;
        return v;
    }
}
