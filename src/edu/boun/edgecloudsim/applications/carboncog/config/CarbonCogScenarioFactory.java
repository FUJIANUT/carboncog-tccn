/*
 * Title:        CarbonCog - Scenario Factory
 *
 * Description:
 * Paper3 scenario wiring. Reuses CarbonMobile's CI provider, energy
 * model, embodied model, mobility traces, and Lyapunov queue manager.
 * Adds:
 *   - CommCarbonModel (network-state-dependent comm carbon)
 *   - NetworkStateObserver (cognitive perception input)
 *   - CCDAnalyzer (CCD score computation)
 *   - CarbonCogOrchestrator (the cognitive policy)
 *   - CarbonCogLogger (per-task decision/CCD/mode logging)
 *
 * Like CarbonShift, the load generator is deterministic so that
 * task arrivals are identical across all policies for a fair
 * apples-to-apples comparison.
 */

package edu.boun.edgecloudsim.applications.carboncog.config;

import java.io.File;
import java.io.IOException;

import edu.boun.edgecloudsim.applications.carbonmobile.carbon.CarbonAccounting;
import edu.boun.edgecloudsim.applications.carbonmobile.carbon.CarbonIntensityProvider;
import edu.boun.edgecloudsim.applications.carbonmobile.carbon.EmbodiedCarbonModel;
import edu.boun.edgecloudsim.applications.carbonmobile.carbon.EnergyModel;
import edu.boun.edgecloudsim.applications.carbonmobile.config.CarbonMobileSettings;
import edu.boun.edgecloudsim.applications.carbonmobile.logger.CarbonLogger;
import edu.boun.edgecloudsim.applications.carbonmobile.mobility.TraceBasedMobilityModel;
import edu.boun.edgecloudsim.applications.carbonmobile.orchestrator.CarbonMobileOrchestrator;
import edu.boun.edgecloudsim.applications.carbonmobile.orchestrator.LyapunovQueueManager;
import edu.boun.edgecloudsim.applications.carbonmobile.orchestrator.baselines.CloudOnlyOrchestrator;
import edu.boun.edgecloudsim.applications.carbonmobile.orchestrator.baselines.EdgeGreedyOrchestrator;
import edu.boun.edgecloudsim.applications.carbonmobile.orchestrator.baselines.RandomOrchestrator;
import edu.boun.edgecloudsim.applications.carboncog.carbon.CommCarbonModel;
import edu.boun.edgecloudsim.applications.carboncog.edge_client.CarbonCogMobileDeviceManager;
import edu.boun.edgecloudsim.applications.carboncog.logger.CarbonCogLogger;
import edu.boun.edgecloudsim.applications.carboncog.orchestrator.CCDAnalyzer;
import edu.boun.edgecloudsim.applications.carboncog.orchestrator.CarbonCogOrchestrator;
import edu.boun.edgecloudsim.applications.carboncog.orchestrator.NetworkStateObserver;
import edu.boun.edgecloudsim.applications.carbonshift.DeterministicIdleActiveLoadGenerator;
import edu.boun.edgecloudsim.cloud_server.CloudServerManager;
import edu.boun.edgecloudsim.cloud_server.DefaultCloudServerManager;
import edu.boun.edgecloudsim.core.ScenarioFactory;
import edu.boun.edgecloudsim.core.SimSettings;
import edu.boun.edgecloudsim.edge_client.MobileDeviceManager;
import edu.boun.edgecloudsim.edge_client.mobile_processing_unit.MobileServerManager;
import edu.boun.edgecloudsim.applications.sample_app3.SampleMobileServerManager;
import edu.boun.edgecloudsim.edge_orchestrator.EdgeOrchestrator;
import edu.boun.edgecloudsim.edge_server.DefaultEdgeServerManager;
import edu.boun.edgecloudsim.edge_server.EdgeServerManager;
import edu.boun.edgecloudsim.mobility.MobilityModel;
import edu.boun.edgecloudsim.network.MM1Queue;
import edu.boun.edgecloudsim.network.NetworkModel;
import edu.boun.edgecloudsim.task_generator.LoadGeneratorModel;

public class CarbonCogScenarioFactory implements ScenarioFactory {

    private final int numOfDevices;
    private final double simulationTime;
    private final String orchestratorPolicy;
    private final String simScenario;
    private final String outputFolder;
    private final String runId;

    private CarbonAccounting carbonAccounting;
    private CarbonIntensityProvider ciProvider;
    private EnergyModel energyModel;
    private LyapunovQueueManager lyapunov;
    private CarbonLogger carbonLogger;
    private CarbonCogLogger cogLogger;
    private CommCarbonModel commModel;
    private CCDAnalyzer ccd;
    private NetworkStateObserver netObs;

    public CarbonCogScenarioFactory(int numOfDevices, double simulationTime,
                                    String orchestratorPolicy, String simScenario,
                                    String outputFolder, String runId) {
        this.numOfDevices = numOfDevices;
        this.simulationTime = simulationTime;
        this.orchestratorPolicy = orchestratorPolicy;
        this.simScenario = simScenario;
        this.outputFolder = outputFolder;
        this.runId = runId;
        bootstrap();
    }

    private void bootstrap() {
        CarbonMobileSettings cms = CarbonMobileSettings.getInstance();
        ciProvider = new CarbonIntensityProvider(cms.getEpochStartSeconds());
        loadCarbonTraces(ciProvider, cms.getCarbonTracesDir());

        energyModel = new EnergyModel();
        EmbodiedCarbonModel emb = new EmbodiedCarbonModel();
        carbonAccounting = new CarbonAccounting(ciProvider, energyModel, emb);

        if (orchestratorPolicy.toUpperCase().contains("LYAPUNOV")) {
            lyapunov = new LyapunovQueueManager(
                    cms.getTotalCarbonBudgetG(), simulationTime, cms.getLyapunovV());
        }

        carbonLogger = new CarbonLogger(outputFolder, runId);
        cogLogger = new CarbonCogLogger(outputFolder, runId);

        CarbonCogSettings cogSettings = CarbonCogSettings.getInstance();
        commModel = new CommCarbonModel(carbonAccounting, ciProvider,
                energyModel, cogSettings);
        ccd = new CCDAnalyzer(carbonAccounting, commModel, cogSettings);
        netObs = new NetworkStateObserver(cogSettings, numOfDevices);
    }

    private void loadCarbonTraces(CarbonIntensityProvider ci, String dir) {
        File traces = new File(dir);
        File[] files = traces.exists()
                ? traces.listFiles((d, name) -> name.endsWith(".csv"))
                : null;
        if (files == null || files.length == 0) return;
        java.util.Arrays.sort(files,
                (a, b) -> a.getName().compareTo(b.getName()));
        for (File f : files) {
            String regionId = f.getName().replace(".csv", "");
            try {
                ci.loadRegionTrace(regionId, f.getAbsolutePath());
            } catch (IOException e) {
                e.printStackTrace();
            }
        }
        int numEdges = SimSettings.getInstance().getNumOfEdgeDatacenters();
        for (int e = 0; e < numEdges; e++) {
            String region = files[e % files.length].getName().replace(".csv", "");
            ci.bindNodeToRegion(e, region);
        }
        // Cloud is in the cleanest region (hyperscale operators commonly
        // procure renewable PPAs).
        ci.bindNodeToRegion(-1, files[0].getName().replace(".csv", ""));
        // Mobile devices share a single user-side grid. By default we
        // map the user pool to the LAST region in the sorted list
        // (typically the dirtier grid). This is the Paper3 default
        // setup: high local CI + high access-point comm CI -> CCD
        // becomes visible whenever congestion rises.
        //
        // The RQ6 location-sweep overrides the default via the JVM
        // system property `carboncog.user_region`, e.g.
        // `-Dcarboncog.user_region=CLEAN_REGION`.
        String userRegion = System.getProperty("carboncog.user_region",
                files[files.length - 1].getName().replace(".csv", ""));
        for (int dev = 0; dev < numOfDevices; dev++) {
            ci.bindNodeToRegion(dev, userRegion);
        }
    }

    @Override
    public LoadGeneratorModel getLoadGeneratorModel() {
        return new DeterministicIdleActiveLoadGenerator(numOfDevices,
                simulationTime, simScenario);
    }

    @Override
    public EdgeOrchestrator getEdgeOrchestrator() {
        CarbonMobileSettings cms = CarbonMobileSettings.getInstance();
        switch (orchestratorPolicy.toUpperCase()) {
            case "CARBONCOG_THRESHOLD":
            case "CARBONCOG_GREEDY":
            case "CARBONCOG_LYAPUNOV":
            case "CARBONCOG_NETWORK_OBLIVIOUS":
            case "CARBONCOG_ALWAYS_LOCAL":
            case "CARBONCOG_ALWAYS_OFFLOAD":
            case "CARBONCOG_ENERGY_AWARE":
            case "CARBONCOG_FIXED_COMM":
            case "CARBONCOG_ORACLE":
            case "CARBONCOG_LATENCY_AWARE":
            case "CARBONCOG_AVG_CONG":
                return new CarbonCogOrchestrator(orchestratorPolicy, simScenario,
                        carbonAccounting, lyapunov, carbonLogger,
                        commModel, ccd, netObs,
                        CarbonCogSettings.getInstance(), cogLogger);
            case "CLOUD_ONLY":
                return new CloudOnlyOrchestrator(orchestratorPolicy, simScenario,
                        carbonAccounting, lyapunov, carbonLogger);
            case "EDGE_GREEDY":
                return new EdgeGreedyOrchestrator(orchestratorPolicy, simScenario,
                        carbonAccounting, lyapunov, carbonLogger);
            case "RANDOM":
                return new RandomOrchestrator(orchestratorPolicy, simScenario,
                        carbonAccounting, lyapunov, carbonLogger);
            case "LYAPUNOV":
            case "CARBON_GREEDY":
            default:
                return new CarbonMobileOrchestrator(orchestratorPolicy, simScenario,
                        carbonAccounting, lyapunov, carbonLogger,
                        cms.getAlphaLatency(), cms.getBetaMigration());
        }
    }

    @Override
    public MobilityModel getMobilityModel() {
        return new TraceBasedMobilityModel(numOfDevices, simulationTime);
    }

    @Override
    public NetworkModel getNetworkModel() {
        return new MM1Queue(numOfDevices, simScenario);
    }

    @Override
    public EdgeServerManager getEdgeServerManager() {
        return new DefaultEdgeServerManager();
    }

    @Override
    public CloudServerManager getCloudServerManager() {
        return new DefaultCloudServerManager();
    }

    @Override
    public MobileServerManager getMobileServerManager() {
        // CarbonCog needs real mobile VMs because the cognitive policy
        // can decide to keep tasks on-device whenever offloading would be
        // carbon-counterproductive (CCD regime). DefaultMobileServerManager
        // creates no VMs and would fail VM-capacity checks.
        return new SampleMobileServerManager(numOfDevices);
    }

    @Override
    public MobileDeviceManager getMobileDeviceManager() throws Exception {
        return new CarbonCogMobileDeviceManager();
    }

    public CarbonLogger getCarbonLogger() { return carbonLogger; }
    public CarbonCogLogger getCogLogger() { return cogLogger; }
    public CommCarbonModel getCommModel() { return commModel; }
    public NetworkStateObserver getNetworkStateObserver() { return netObs; }
}
