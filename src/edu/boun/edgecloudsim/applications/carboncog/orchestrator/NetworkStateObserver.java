/*
 * Title:        CarbonCog - Network State Observer
 *
 * Description:
 * Lightweight, deterministic congestion model used for Paper3.
 * EdgeCloudSim's MM1Queue does not expose live queue occupancy in a
 * convenient way, so we provide an analytic surrogate driven by:
 *   - the active mobile-device count over the link
 *   - a configurable baseline (so the smoke test exercises CCD even at
 *     low device counts)
 *   - a deterministic perturbation derived from sim time and a fixed
 *     seed (so CCD pressure varies across the simulation but stays
 *     reproducible across policies for fair comparison).
 *
 * Returns congestion in [0,1].  0.0 means an idle link; 1.0 means the
 * link is essentially saturated and offloading should be expensive.
 */

package edu.boun.edgecloudsim.applications.carboncog.orchestrator;

import java.util.Random;

import edu.boun.edgecloudsim.applications.carboncog.config.CarbonCogSettings;
import edu.boun.edgecloudsim.core.SimSettings;

public class NetworkStateObserver {

    private final CarbonCogSettings settings;
    private final int numberOfDevices;
    private final Random noiseRng;

    public NetworkStateObserver(CarbonCogSettings settings, int numberOfDevices) {
        this.settings = settings;
        this.numberOfDevices = Math.max(numberOfDevices, 1);
        // Deterministic seed so noise is reproducible across reps with
        // identical random-stream offsets. The seed is derived from the
        // device count so different cell sizes get different streams.
        this.noiseRng = new Random(0xC02B1ECAFEL ^ numberOfDevices);
    }

    /**
     * "True" WLAN congestion (the environment value used to compute the
     * actual carbon cost during recording). Not noised.
     *
     * When queue-driven mode is enabled (Reviewer 02 2.7), the observer
     * additionally folds an endogenously-generated M/M/1-style queue
     * occupancy into the analytic surrogate, blending the two so the
     * deterministic time-varying surrogate is preserved while the
     * workload itself contributes to the observed congestion.
     */
    public double wlanCongestionTrue(double simTime) {
        double base = baseCongestion(simTime, /*linkSpread=*/0.0);
        if (settings.isCongestionQueueDriven()) {
            return clamp01(0.5 * base + 0.5 * queueCongestion(/*wan=*/false));
        }
        return base;
    }

    /**
     * "True" WAN congestion (no noise).
     */
    public double wanCongestionTrue(double simTime) {
        double base = clamp01(baseCongestion(simTime, /*linkSpread=*/-0.2) * 0.7);
        if (settings.isCongestionQueueDriven()) {
            return clamp01(0.5 * base + 0.5 * queueCongestion(/*wan=*/true));
        }
        return base;
    }

    /**
     * Notify the observer that one new offload has started on a link.
     * Called by the orchestrator when it commits to an OFFLOAD or
     * COMPRESS_OFFLOAD action. Counts decay slowly so old offloads
     * stop contributing.
     */
    public void recordOffload(boolean wan) {
        if (wan) {
            wanActive = wanActive * QUEUE_DECAY + 1.0;
        } else {
            wlanActive = wlanActive * QUEUE_DECAY + 1.0;
        }
    }

    private double wlanActive = 0.0;
    private double wanActive = 0.0;
    private static final double QUEUE_DECAY = 0.95; // light exponential decay

    private double queueCongestion(boolean wan) {
        double active = wan ? wanActive : wlanActive;
        double cap = Math.max(1.0, settings.getCongestionQueueCapacity());
        // M/M/1-style utilisation rho = lambda/mu; clamp to [0, 0.95]
        // so the model never reports a fully saturated link (which
        // would also break the bandwidth-derating term in CommCarbonModel).
        return clamp01(active / cap);
    }

    /**
     * WLAN congestion seen by the cognitive orchestrator. If the
     * RQ5 noise sigma is non-zero, returns the true value plus
     * iid Gaussian noise (clamped to [0,1]).
     */
    public double wlanCongestion(double simTime) {
        return applyNoise(wlanCongestionTrue(simTime));
    }

    /**
     * WAN congestion seen by the cognitive orchestrator (with optional
     * RQ5 noise).
     */
    public double wanCongestion(double simTime) {
        return applyNoise(wanCongestionTrue(simTime));
    }

    private double applyNoise(double value) {
        double sigma = settings.getCongestionObsNoiseSigma();
        if (sigma <= 0) return value;
        return clamp01(value + noiseRng.nextGaussian() * sigma);
    }

    private double baseCongestion(double simTime, double linkSpread) {
        // Density proxy: more devices per nominal capacity -> more congestion.
        // SimSettings does not expose link capacity, so we normalise by 200
        // (a representative WLAN concurrency cap).
        double density = (double) numberOfDevices / 200.0;
        density = Math.min(density, 0.85);

        double baseline = settings.getCongestionBaseline();
        double amp = settings.getCongestionRandomAmp();

        // Deterministic time-varying component using a smooth sine plus
        // a faster oscillation to mimic congestion bursts. Periods are
        // configurable so RQ3 can run with shorter cycles to fit a
        // 5-15 min simulation window cleanly.
        double t = simTime / 60.0; // minutes
        double slowPeriod = Math.max(0.1, settings.getCongestionSlowPeriodMin());
        double fastPeriod = Math.max(0.1, settings.getCongestionFastPeriodMin());
        double slowOmega = 2.0 * Math.PI / slowPeriod;
        double fastOmega = 2.0 * Math.PI / fastPeriod;
        double slow = 0.5 + 0.5 * Math.sin(slowOmega * t + linkSpread);
        double fast = 0.5 + 0.5 * Math.sin(fastOmega * t + 1.3 + linkSpread);
        double mix = 0.6 * slow + 0.4 * fast;

        double congestion = baseline + density + amp * mix;
        return clamp01(congestion);
    }

    private static double clamp01(double v) {
        if (v < 0) return 0;
        if (v > 1) return 1;
        return v;
    }

    public static double clamp01Public(double v) { return clamp01(v); }
}
