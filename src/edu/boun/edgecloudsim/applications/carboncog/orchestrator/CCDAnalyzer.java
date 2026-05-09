/*
 * Title:        CarbonCog - Communication Carbon Dominance Analyzer
 *
 * Description:
 * Computes the Communication Carbon Dominance (CCD) score for a task /
 * candidate-target pair.  This is the central concept of Paper3.
 *
 *   CCD_score(task, target)
 *       = comm_carbon_estimate
 *         / max(eps, comp_carbon_local - comp_carbon_target)
 *
 * Interpretation:
 *   CCD_score < 1   : offloading saves carbon overall (comm cost is
 *                     smaller than the saved compute carbon).
 *   CCD_score ~ 1   : break-even.
 *   CCD_score > 1   : offloading is COUNTER-PRODUCTIVE; communication
 *                     carbon exceeds the saved compute carbon.  This is
 *                     the regime where naive carbon-aware orchestrators
 *                     make anti-green decisions and where CarbonCog
 *                     prefers local execution (or compress-then-offload).
 *
 * If the local-vs-target compute carbon difference is non-positive
 * (e.g. local CI < edge CI), the score is forced to +infinity, signalling
 * "compute carbon savings are zero or negative — do not offload for the
 * sake of carbon".
 *
 * The analyzer also returns the raw component carbons, so the
 * orchestrator can log them and (optionally) feed them into a Lyapunov
 * comm-carbon penalty.
 */

package edu.boun.edgecloudsim.applications.carboncog.orchestrator;

import edu.boun.edgecloudsim.applications.carbonmobile.carbon.CarbonAccounting;
import edu.boun.edgecloudsim.applications.carbonmobile.carbon.EnergyModel.Tier;
import edu.boun.edgecloudsim.applications.carboncog.carbon.CommCarbonModel;
import edu.boun.edgecloudsim.applications.carboncog.config.CarbonCogSettings;
import edu.boun.edgecloudsim.core.SimSettings;

public class CCDAnalyzer {

    public static class Estimate {
        public final double commCF;
        public final double compCFLocal;
        public final double compCFTarget;
        public final double embCFLocal;
        public final double embCFTarget;
        public final double totalLocalCF;
        public final double totalTargetCF;
        public final double ccdScore;

        public Estimate(double commCF, double compCFLocal, double compCFTarget,
                        double embCFLocal, double embCFTarget,
                        double totalLocalCF, double totalTargetCF, double ccdScore) {
            this.commCF = commCF;
            this.compCFLocal = compCFLocal;
            this.compCFTarget = compCFTarget;
            this.embCFLocal = embCFLocal;
            this.embCFTarget = embCFTarget;
            this.totalLocalCF = totalLocalCF;
            this.totalTargetCF = totalTargetCF;
            this.ccdScore = ccdScore;
        }
    }

    private final CarbonAccounting accounting;
    private final CommCarbonModel commModel;
    private final CarbonCogSettings settings;

    public CCDAnalyzer(CarbonAccounting accounting, CommCarbonModel commModel,
                       CarbonCogSettings settings) {
        this.accounting = accounting;
        this.commModel = commModel;
        this.settings = settings;
    }

    /**
     * Estimate CCD for an OFFLOAD candidate, comparing against local
     * mobile execution.
     *
     * @param taskProps      task look-up table row
     * @param mobileExecSec  mobile execution time
     * @param targetExecSec  target execution time
     * @param targetTier     EDGE or CLOUD
     * @param targetNodeId   edge index or -1 for cloud
     * @param mobileNodeId   mobile device id (used as a CI key)
     * @param now            current sim time
     * @param congestion     active link congestion in [0,1]
     * @param bwMbps         nominal link bandwidth (WLAN or WAN)
     * @param linkPower      base link power
     * @param sharingDenom   embodied carbon sharing factor for the target
     */
    public Estimate estimateOffload(double[] taskProps,
                                    double mobileExecSec, double targetExecSec,
                                    Tier targetTier, int targetNodeId, int mobileNodeId,
                                    double now, double congestion,
                                    double bwMbps, double linkPower, int sharingDenom) {
        double dataUpKB = taskProps[5];
        double dataDownKB = taskProps[6];
        double utilMobile = taskProps[11] / 100.0;
        double utilTarget = (targetTier == Tier.EDGE)
                ? taskProps[9] / 100.0
                : taskProps[10] / 100.0;

        double compLocal = accounting.computeOperationalCF(mobileNodeId, Tier.MOBILE,
                utilMobile, mobileExecSec, now);
        // Per-VM share: divide server-side operational carbon by the
        // VM-multiplexing factor.  This is the CarbonCog default; the
        // CarbonMobile path keeps the unmodified accounting for direct
        // baseline comparison.
        double rawCompTarget = accounting.computeOperationalCF(targetNodeId, targetTier,
                utilTarget, targetExecSec, now);
        double sharing = Math.max(1.0, sharingDenom);
        double compTarget = rawCompTarget / sharing;
        // Communication carbon uses the WEIGHTED user/backhaul/target
        // grid CI per paper Eq. (5). With the default omega_u=0.8 the
        // model behaves close to user-dominant; setting omega_t=1
        // recovers the conventional target-only attribution.
        double commUp = commModel.commCarbonForecastG(dataUpKB, bwMbps, linkPower,
                mobileNodeId, targetNodeId, now, congestion);
        double commDown = commModel.commCarbonForecastG(dataDownKB, bwMbps, linkPower,
                mobileNodeId, targetNodeId, now, congestion);
        double comm = commUp + commDown;
        double embLocal = accounting.embodiedCF(Tier.MOBILE, mobileExecSec, 1);
        double embTarget = accounting.embodiedCF(targetTier, targetExecSec, sharingDenom);

        double totalLocal = compLocal + embLocal;
        double totalTarget = compTarget + comm + embTarget;

        double saved = compLocal - compTarget;
        double ccd = (saved > 1e-9)
                ? comm / saved
                : Double.POSITIVE_INFINITY;

        return new Estimate(comm, compLocal, compTarget, embLocal, embTarget,
                totalLocal, totalTarget, ccd);
    }

    /**
     * Compress-then-offload variant. Compression cost is added to mobile
     * compute energy (extra CPU cycles) and the up-link payload shrinks
     * by `compressionRatio`. Target execution is still the original
     * compute length (we assume decompression is cheap relative to the
     * original task at the edge/cloud).
     */
    public Estimate estimateCompressOffload(double[] taskProps,
                                            double mobileExecSec, double targetExecSec,
                                            Tier targetTier, int targetNodeId,
                                            int mobileNodeId,
                                            double now, double congestion,
                                            double bwMbps, double linkPower,
                                            int sharingDenom) {
        double dataUpKB = taskProps[5];
        double dataDownKB = taskProps[6];
        double utilMobile = taskProps[11] / 100.0;
        double utilTarget = (targetTier == Tier.EDGE)
                ? taskProps[9] / 100.0
                : taskProps[10] / 100.0;

        // Compression CPU cost: cycles per KB at MOBILE tier, charged at
        // higher utilisation than the original task.
        double compressionCyclesPerKB = settings.getCompressionCyclesPerKB();
        double mipsMobile = SimSettings.getInstance().getMipsForMobileVM();
        if (mipsMobile <= 0) mipsMobile = 5000;
        double compressionInstructions = dataUpKB * compressionCyclesPerKB / 1e6;
        double compressionExecSec = compressionInstructions / Math.max(mipsMobile, 1.0);
        double compressionUtil = Math.min(1.0, utilMobile + 0.3);

        double compressionEnergyCF = accounting.computeOperationalCF(
                mobileNodeId, Tier.MOBILE, compressionUtil, compressionExecSec, now)
                * settings.getCompressionCarbonOverhead();

        double compLocal = accounting.computeOperationalCF(mobileNodeId, Tier.MOBILE,
                utilMobile, mobileExecSec, now);
        double rawCompTarget = accounting.computeOperationalCF(targetNodeId, targetTier,
                utilTarget, targetExecSec, now);
        double sharing = Math.max(1.0, sharingDenom);
        double compTarget = rawCompTarget / sharing;

        double compressedUp = dataUpKB * settings.getCompressionRatio();
        // Weighted user/backhaul/target CI (see estimateOffload).
        double commUp = commModel.commCarbonForecastG(compressedUp, bwMbps, linkPower,
                mobileNodeId, targetNodeId, now, congestion);
        double commDown = commModel.commCarbonForecastG(dataDownKB, bwMbps, linkPower,
                mobileNodeId, targetNodeId, now, congestion);
        double comm = commUp + commDown;

        double embLocal = accounting.embodiedCF(Tier.MOBILE, mobileExecSec, 1);
        double embTarget = accounting.embodiedCF(targetTier, targetExecSec, sharingDenom);

        double totalLocal = compLocal + embLocal;
        // For compress-then-offload we still incur the mobile compression
        // CPU and embodied amortisation, plus the target carbon.
        double totalTarget = compressionEnergyCF + compTarget + comm + embTarget
                + accounting.embodiedCF(Tier.MOBILE, compressionExecSec, 1);

        double saved = compLocal - (compressionEnergyCF + compTarget);
        double ccd = (saved > 1e-9)
                ? comm / saved
                : Double.POSITIVE_INFINITY;

        return new Estimate(comm, compLocal, compTarget, embLocal, embTarget,
                totalLocal, totalTarget, ccd);
    }
}
