package com.opensab.app.ui.scan

import androidx.lifecycle.viewModelScope
import com.opensab.app.ble.BondedDevice
import com.opensab.app.ble.BondedVehicleSource
import com.opensab.app.ble.BondedVehicles
import com.opensab.app.service.SessionLauncher
import com.opensab.app.ui.base.BaseViewModel
import com.opensab.app.ui.common.connectionErrorOf
import com.opensab.app.ui.permissions.PermissionEntry
import com.opensab.app.ui.permissions.PermissionId
import com.opensab.app.ui.permissions.PermissionStatus
import com.opensab.app.ui.permissions.PermissionStatusReader
import com.opensab.sab.session.SabSessionState
import com.opensab.sab.session.SabSessions
import com.opensab.sab.session.SessionAttemptId
import com.opensab.sab.session.SessionOrigin
import com.opensab.sab.session.ble.BleScanner
import com.opensab.sab.session.ble.ScannedDevice
import com.opensab.sab.session.vehicle.ClusterDisplay
import com.opensab.sab.session.vehicle.KnownVehicle
import com.opensab.sab.session.vehicle.VehicleProfile
import com.opensab.sab.session.vehicle.VehicleRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/** Owns the discovery screen: BLE scanning and asking the service to pair and connect. */
@HiltViewModel
class VehicleScanViewModel @Inject constructor(
    private val bleScanner: BleScanner,
    private val vehicleRepository: VehicleRepository,
    private val sabSessions: SabSessions,
    /** The single door into a session: this screen never opens one itself. */
    private val sessionLauncher: SessionLauncher,
    private val permissionEntries: List<PermissionEntry>,
    private val permissionStatusReader: PermissionStatusReader,
    private val bondedVehicles: BondedVehicleSource = BondedVehicleSource { emptyList() }
) : BaseViewModel<VehicleScanUiState, VehicleScanUiIntent, VehicleScanUiEvent>(VehicleScanUiState()) {

    /** The one this screen asked for and is waiting on, or null. */
    private var attempt: SessionAttemptId? = null

    /** What the scan found and what the phone is paired with, before [list] takes out the repeated ones. */
    private var found = emptyList<ScannedDevice>()
    private var bonded = emptyList<BondedDevice>()

    /**
     * `statusOf` does not suspend, so this runs from `init` before there is a collector and the
     * first state the screen sees is already true.
     */
    private fun refreshPermissions() {
        val granted = permissionEntries
            .filter { it.id == PermissionId.BLUETOOTH }
            .all { permissionStatusReader.statusOf(it) == PermissionStatus.GRANTED }

        updateState { copy(blePermissionsGranted = granted) }
        bonded = if (granted) bondedVehicles.bonded() else emptyList()
        list()
    }

    /** Each motorcycle once: the ones on file, then the paired ones, then the ones found. */
    private fun list(known: List<KnownVehicle> = currentState.knownVehicles) {
        fun key(macAddress: String) = macAddress.uppercase()
        val listed = known.mapTo(mutableSetOf()) { key(it.macAddress) }
        val paired = BondedVehicles.motorcyclesIn(bonded, listed).filter { listed.add(key(it.macAddress)) }
        updateState {
            copy(
                knownVehicles = known,
                bondedDevices = paired.map { ScannedDevice(it.name.orEmpty(), it.macAddress, rssi = 0) },
                scannedDevices = found.filter { key(it.address) !in listed }
            )
        }
    }

    /**
     * Two guards, and neither is redundant. Without the permission the banner explains it and the
     * scanner is never called. The `catch` covers the permission revoked **between** that check and
     * this call, which arrives as a `SecurityException` out of `AndroidBleScanner`.
     *
     * `catch (SecurityException)` and not `runCatching`: the latter swallows `CancellationException`.
     */
    private fun startScan() {
        if (!currentState.blePermissionsGranted) {
            Timber.i("Scan not started: the Bluetooth permission is missing")
            return
        }

        updateState { copy(error = null) }
        try {
            bleScanner.startScan()
        } catch (e: SecurityException) {
            Timber.w(e, "The Bluetooth permission went away mid-scan")
            updateState { copy(error = ScanError.PermissionsMissing) }
            sendEvent(VehicleScanUiEvent.ShowError(ScanError.PermissionsMissing))
        }
    }

    init {
        refreshPermissions()

        // These three only paint the screen, so they idle while nothing is subscribed to uiState.
        viewModelScope.launch {
            bleScanner.isScanning.whileSubscribed().collect { scanning ->
                updateState { copy(isScanning = scanning) }
            }
        }

        viewModelScope.launch {
            bleScanner.discoveredDevices.whileSubscribed().collect { devices ->
                found = devices
                list()
            }
        }

        viewModelScope.launch {
            vehicleRepository.vehiclesFlow.whileSubscribed().collect { vehicles ->
                list(vehicles)
            }
        }

        // Settles this screen's own pending request ([attempt]): a start through SessionLauncher is
        // fire-and-forget, so this is the only place that learns how it went. Leaving for the
        // dashboard is the navigation's, which reads the same state. Saving the paired vehicle is
        // owned by `KnownVehicleParticipant`, not this screen.
        viewModelScope.launch {
            sabSessions.state.collect { state ->
                // What is left of a cancelled attempt can still arrive once the next one is asked for.
                if (attempt != null && state.attempt == attempt) {
                    when (state) {
                        is SabSessionState.Connected -> settle()
                        is SabSessionState.Connecting -> updateState { copy(connectionStep = state.step) }
                        is SabSessionState.Error -> failWith(connectionErrorOf(state.cause))
                        else -> Unit
                    }
                }
            }
        }

        // An automatic start of another motorcycle takes the place of the one asked for here.
        viewModelScope.launch {
            sabSessions.abandoned.collect { if (it == attempt) settle() }
        }
    }

    override suspend fun handleIntent(intent: VehicleScanUiIntent) {
        when (intent) {
            is VehicleScanUiIntent.StartScan -> {
                startScan()
            }
            is VehicleScanUiIntent.StopScan -> {
                bleScanner.stopScan()
            }
            is VehicleScanUiIntent.ConnectToDevice -> {
                connectOrAskCluster(intent.device)
            }
            is VehicleScanUiIntent.AnswerClusterDisplay -> {
                answerClusterDisplay(intent.clusterDisplay)
            }
            is VehicleScanUiIntent.DismissClusterQuestion -> {
                updateState { copy(askClusterFor = null) }
            }
            is VehicleScanUiIntent.CancelConnect -> {
                cancelConnect()
            }
            is VehicleScanUiIntent.RefreshPermissions -> {
                refreshPermissions()
            }
            is VehicleScanUiIntent.OpenPermissions -> {
                sendEvent(VehicleScanUiEvent.NavigateToPermissions)
            }
            is VehicleScanUiIntent.DismissError -> {
                updateState { copy(error = null) }
            }
        }
    }

    /**
     * Nothing over the link reports the cluster type, so a device with no stored identity asks the
     * rider first.
     *
     * `currentState.knownVehicles` alone is not enough: it mirrors the DataStore-backed
     * [VehicleRepository.vehiclesFlow], which can still be catching up. Without the
     * [VehicleRepository.getVehicle] fallback a motorcycle on file would be re-asked, and the answer
     * would overwrite its stored profile.
     */
    private suspend fun connectOrAskCluster(device: ScannedDevice) {
        val known = currentState.knownVehicles.any { it.macAddress == device.address } ||
            vehicleRepository.getVehicle(device.address) != null
        if (known) {
            connectToDevice(device)
        } else {
            updateState { copy(askClusterFor = device) }
        }
    }

    private suspend fun answerClusterDisplay(clusterDisplay: ClusterDisplay) {
        val device = currentState.askClusterFor ?: return
        vehicleRepository.saveProfile(device.address, VehicleProfile(clusterDisplay = clusterDisplay))
        updateState { copy(askClusterFor = null) }
        connectToDevice(device)
    }

    /**
     * `SessionLauncher.start` never suspends, so this never blocks the intent collector behind a
     * bond that can take seconds.
     */
    private fun connectToDevice(device: ScannedDevice) {
        bleScanner.stopScan()
        updateState { copy(pairingAddress = device.address, connectionStep = null, error = null) }
        val asked = SessionAttemptId.next()
        attempt = asked
        sessionLauncher.start(device.address, SessionOrigin.SCANNER, asked)
    }

    /** Only the attempt of this screen: by now the session can be of another motorcycle. */
    private fun cancelConnect() {
        sessionLauncher.stop(SessionOrigin.SCANNER, confirmedFor = attempt ?: return)
        settle()
    }

    /** The attempt is over for this screen, whatever still arrives from it. */
    private fun settle() {
        attempt = null
        updateState { copy(pairingAddress = null, connectionStep = null) }
    }

    /** Leaves [error] on the banner and pushes it once as a toast; the screen words both. */
    private fun failWith(error: ScanError) {
        settle()
        updateState { copy(error = error) }
        sendEvent(VehicleScanUiEvent.ShowError(error))
    }
}
