/*
 * Title:        CarbonCog - Mobile Device Manager
 *
 * Description:
 * Like the EdgeCloudSim DefaultMobileDeviceManager, but supports a
 * MOBILE_DATACENTER_ID branch (local-on-device execution) used by
 * CarbonCog when the cognitive orchestrator decides that offloading is
 * carbon-counterproductive (CCD regime). The default sample manager
 * crashes with "Unknown nextHopId" in that case.
 *
 * The implementation deliberately mirrors CarbonShift's manager so that
 * the only meaningful difference between the two Paper2/Paper3 setups
 * is the orchestration policy itself.
 */

package edu.boun.edgecloudsim.applications.carboncog.edge_client;

import org.cloudbus.cloudsim.UtilizationModel;
import org.cloudbus.cloudsim.UtilizationModelFull;
import org.cloudbus.cloudsim.Vm;
import org.cloudbus.cloudsim.core.CloudSim;
import org.cloudbus.cloudsim.core.CloudSimTags;
import org.cloudbus.cloudsim.core.SimEvent;

import edu.boun.edgecloudsim.core.SimManager;
import edu.boun.edgecloudsim.core.SimSettings;
import edu.boun.edgecloudsim.core.SimSettings.NETWORK_DELAY_TYPES;
import edu.boun.edgecloudsim.edge_client.CpuUtilizationModel_Custom;
import edu.boun.edgecloudsim.edge_client.MobileDeviceManager;
import edu.boun.edgecloudsim.edge_client.Task;
import edu.boun.edgecloudsim.network.NetworkModel;
import edu.boun.edgecloudsim.utils.Location;
import edu.boun.edgecloudsim.utils.SimLogger;
import edu.boun.edgecloudsim.utils.TaskProperty;

public class CarbonCogMobileDeviceManager extends MobileDeviceManager {

    private static final int BASE = 130000;
    private static final int REQUEST_RECEIVED_BY_CLOUD = BASE + 1;
    private static final int REQUEST_RECEIVED_BY_EDGE_DEVICE = BASE + 2;
    private static final int RESPONSE_RECEIVED_BY_MOBILE_DEVICE = BASE + 3;

    private int taskIdCounter = 0;

    public CarbonCogMobileDeviceManager() throws Exception {}

    @Override
    public void initialize() {}

    @Override
    public UtilizationModel getCpuUtilizationModel() {
        return new CpuUtilizationModel_Custom();
    }

    @Override
    protected void submitCloudlets() {}

    @Override
    protected void processCloudletReturn(SimEvent ev) {
        NetworkModel networkModel = SimManager.getInstance().getNetworkModel();
        Task task = (Task) ev.getData();

        SimLogger.getInstance().taskExecuted(task.getCloudletId());

        if (task.getAssociatedDatacenterId() == SimSettings.CLOUD_DATACENTER_ID) {
            double wanDelay = networkModel.getDownloadDelay(
                    SimSettings.CLOUD_DATACENTER_ID, task.getMobileDeviceId(), task);
            if (wanDelay > 0) {
                Location currentLocation = SimManager.getInstance().getMobilityModel()
                        .getLocation(task.getMobileDeviceId(), CloudSim.clock() + wanDelay);
                if (task.getSubmittedLocation().getServingWlanId()
                        == currentLocation.getServingWlanId()) {
                    networkModel.downloadStarted(
                            task.getSubmittedLocation(), SimSettings.CLOUD_DATACENTER_ID);
                    SimLogger.getInstance().setDownloadDelay(
                            task.getCloudletId(), wanDelay, NETWORK_DELAY_TYPES.WAN_DELAY);
                    schedule(getId(), wanDelay, RESPONSE_RECEIVED_BY_MOBILE_DEVICE, task);
                } else {
                    SimLogger.getInstance().failedDueToMobility(
                            task.getCloudletId(), CloudSim.clock());
                }
            } else {
                SimLogger.getInstance().failedDueToBandwidth(
                        task.getCloudletId(), CloudSim.clock(), NETWORK_DELAY_TYPES.WAN_DELAY);
            }
        } else if (task.getAssociatedDatacenterId() == SimSettings.MOBILE_DATACENTER_ID) {
            // Local execution: no download path, mark ended directly.
            SimLogger.getInstance().taskEnded(task.getCloudletId(), CloudSim.clock());
        } else {
            double wlanDelay = networkModel.getDownloadDelay(
                    task.getAssociatedHostId(), task.getMobileDeviceId(), task);
            if (wlanDelay > 0) {
                Location currentLocation = SimManager.getInstance().getMobilityModel()
                        .getLocation(task.getMobileDeviceId(), CloudSim.clock() + wlanDelay);
                if (task.getSubmittedLocation().getServingWlanId()
                        == currentLocation.getServingWlanId()) {
                    networkModel.downloadStarted(currentLocation, SimSettings.GENERIC_EDGE_DEVICE_ID);
                    SimLogger.getInstance().setDownloadDelay(
                            task.getCloudletId(), wlanDelay, NETWORK_DELAY_TYPES.WLAN_DELAY);
                    schedule(getId(), wlanDelay, RESPONSE_RECEIVED_BY_MOBILE_DEVICE, task);
                } else {
                    SimLogger.getInstance().failedDueToMobility(
                            task.getCloudletId(), CloudSim.clock());
                }
            } else {
                SimLogger.getInstance().failedDueToBandwidth(
                        task.getCloudletId(), CloudSim.clock(), NETWORK_DELAY_TYPES.WLAN_DELAY);
            }
        }
    }

    @Override
    protected void processOtherEvent(SimEvent ev) {
        if (ev == null) {
            SimLogger.printLine(getName() + ".processOtherEvent(): null event");
            System.exit(1);
            return;
        }
        NetworkModel networkModel = SimManager.getInstance().getNetworkModel();
        switch (ev.getTag()) {
            case REQUEST_RECEIVED_BY_CLOUD: {
                Task task = (Task) ev.getData();
                networkModel.uploadFinished(
                        task.getSubmittedLocation(), SimSettings.CLOUD_DATACENTER_ID);
                submitTaskToVm(task, 0, SimSettings.CLOUD_DATACENTER_ID);
                break;
            }
            case REQUEST_RECEIVED_BY_EDGE_DEVICE: {
                Task task = (Task) ev.getData();
                networkModel.uploadFinished(
                        task.getSubmittedLocation(), SimSettings.GENERIC_EDGE_DEVICE_ID);
                submitTaskToVm(task, 0, SimSettings.GENERIC_EDGE_DEVICE_ID);
                break;
            }
            case RESPONSE_RECEIVED_BY_MOBILE_DEVICE: {
                Task task = (Task) ev.getData();
                if (task.getAssociatedDatacenterId() == SimSettings.CLOUD_DATACENTER_ID) {
                    networkModel.downloadFinished(
                            task.getSubmittedLocation(), SimSettings.CLOUD_DATACENTER_ID);
                } else if (task.getAssociatedDatacenterId()
                        != SimSettings.MOBILE_DATACENTER_ID) {
                    networkModel.downloadFinished(
                            task.getSubmittedLocation(), SimSettings.GENERIC_EDGE_DEVICE_ID);
                }
                SimLogger.getInstance().taskEnded(task.getCloudletId(), CloudSim.clock());
                break;
            }
            default:
                SimLogger.printLine(getName() + ".processOtherEvent(): unknown event");
                System.exit(1);
                break;
        }
    }

    @Override
    public void submitTask(TaskProperty edgeTask) {
        Task task = createTask(edgeTask);
        Location arrivalLocation = SimManager.getInstance().getMobilityModel()
                .getLocation(task.getMobileDeviceId(), CloudSim.clock());
        task.setSubmittedLocation(arrivalLocation);

        SimLogger.getInstance().addLog(task.getMobileDeviceId(),
                task.getCloudletId(),
                task.getTaskType(),
                (int) task.getCloudletLength(),
                (int) task.getCloudletFileSize(),
                (int) task.getCloudletOutputSize());

        dispatchTask(task);
    }

    private void dispatchTask(Task task) {
        NetworkModel networkModel = SimManager.getInstance().getNetworkModel();
        Location dispatchLocation = SimManager.getInstance().getMobilityModel()
                .getLocation(task.getMobileDeviceId(), CloudSim.clock());
        task.setSubmittedLocation(dispatchLocation);

        int nextHopId = SimManager.getInstance().getEdgeOrchestrator().getDeviceToOffload(task);

        if (nextHopId == SimSettings.CLOUD_DATACENTER_ID) {
            double wanDelay = networkModel.getUploadDelay(
                    task.getMobileDeviceId(), nextHopId, task);
            if (wanDelay > 0) {
                networkModel.uploadStarted(dispatchLocation, nextHopId);
                SimLogger.getInstance().taskStarted(task.getCloudletId(), CloudSim.clock());
                SimLogger.getInstance().setUploadDelay(
                        task.getCloudletId(), wanDelay, NETWORK_DELAY_TYPES.WAN_DELAY);
                schedule(getId(), wanDelay, REQUEST_RECEIVED_BY_CLOUD, task);
            } else {
                SimLogger.getInstance().rejectedDueToBandwidth(
                        task.getCloudletId(), CloudSim.clock(),
                        SimSettings.VM_TYPES.CLOUD_VM.ordinal(),
                        NETWORK_DELAY_TYPES.WAN_DELAY);
            }
        } else if (nextHopId == SimSettings.GENERIC_EDGE_DEVICE_ID) {
            double wlanDelay = networkModel.getUploadDelay(
                    task.getMobileDeviceId(), nextHopId, task);
            if (wlanDelay > 0) {
                networkModel.uploadStarted(dispatchLocation, nextHopId);
                schedule(getId(), wlanDelay, REQUEST_RECEIVED_BY_EDGE_DEVICE, task);
                SimLogger.getInstance().taskStarted(task.getCloudletId(), CloudSim.clock());
                SimLogger.getInstance().setUploadDelay(
                        task.getCloudletId(), wlanDelay, NETWORK_DELAY_TYPES.WLAN_DELAY);
            } else {
                SimLogger.getInstance().rejectedDueToBandwidth(
                        task.getCloudletId(), CloudSim.clock(),
                        SimSettings.VM_TYPES.EDGE_VM.ordinal(),
                        NETWORK_DELAY_TYPES.WLAN_DELAY);
            }
        } else if (nextHopId == SimSettings.MOBILE_DATACENTER_ID) {
            // Local execution: no upload, no WAN/WLAN delay charged.
            SimLogger.getInstance().taskStarted(task.getCloudletId(), CloudSim.clock());
            submitTaskToVm(task, 0, SimSettings.MOBILE_DATACENTER_ID);
        } else {
            SimLogger.printLine("Unknown nextHopId! Terminating simulation...");
            System.exit(1);
        }
    }

    private void submitTaskToVm(Task task, double delay, int datacenterId) {
        Vm selectedVM = SimManager.getInstance().getEdgeOrchestrator()
                .getVmToOffload(task, datacenterId);

        int vmType;
        if (datacenterId == SimSettings.CLOUD_DATACENTER_ID) {
            vmType = SimSettings.VM_TYPES.CLOUD_VM.ordinal();
        } else if (datacenterId == SimSettings.MOBILE_DATACENTER_ID) {
            vmType = SimSettings.VM_TYPES.MOBILE_VM.ordinal();
        } else {
            vmType = SimSettings.VM_TYPES.EDGE_VM.ordinal();
        }

        if (selectedVM != null) {
            if (datacenterId == SimSettings.CLOUD_DATACENTER_ID) {
                task.setAssociatedDatacenterId(SimSettings.CLOUD_DATACENTER_ID);
            } else if (datacenterId == SimSettings.MOBILE_DATACENTER_ID) {
                task.setAssociatedDatacenterId(SimSettings.MOBILE_DATACENTER_ID);
            } else {
                task.setAssociatedDatacenterId(selectedVM.getHost().getDatacenter().getId());
            }
            task.setAssociatedHostId(selectedVM.getHost().getId());
            task.setAssociatedVmId(selectedVM.getId());

            getCloudletList().add(task);
            bindCloudletToVm(task.getCloudletId(), selectedVM.getId());
            schedule(getVmsToDatacentersMap().get(task.getVmId()),
                    delay, CloudSimTags.CLOUDLET_SUBMIT, task);

            SimLogger.getInstance().taskAssigned(task.getCloudletId(),
                    selectedVM.getHost().getDatacenter().getId(),
                    selectedVM.getHost().getId(),
                    selectedVM.getId(),
                    vmType);
        } else {
            SimLogger.getInstance().rejectedDueToVMCapacity(
                    task.getCloudletId(), CloudSim.clock(), vmType);
        }
    }

    private Task createTask(TaskProperty edgeTask) {
        UtilizationModel utilizationModel = new UtilizationModelFull();
        UtilizationModel utilizationModelCPU = getCpuUtilizationModel();

        Task task = new Task(edgeTask.getMobileDeviceId(), ++taskIdCounter,
                edgeTask.getLength(), edgeTask.getPesNumber(),
                edgeTask.getInputFileSize(), edgeTask.getOutputFileSize(),
                utilizationModelCPU, utilizationModel, utilizationModel);

        task.setUserId(this.getId());
        task.setTaskType(edgeTask.getTaskType());

        if (utilizationModelCPU instanceof CpuUtilizationModel_Custom) {
            ((CpuUtilizationModel_Custom) utilizationModelCPU).setTask(task);
        }

        return task;
    }
}
