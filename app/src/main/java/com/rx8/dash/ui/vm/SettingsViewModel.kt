package com.rx8.dash.ui.vm

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.rx8.dash.bt.BluetoothDevices
import com.rx8.dash.AppGraph
import com.rx8.dash.data.AppSettings
import com.rx8.dash.data.BackupManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AdapterDevice(val name: String, val address: String, val isBle: Boolean)

class SettingsViewModel(private val app: Application, private val graph: AppGraph) : ViewModel() {

    private val backup = BackupManager(app, graph.db)

    private val _devices = MutableStateFlow<List<AdapterDevice>>(emptyList())
    val devices: StateFlow<List<AdapterDevice>> = _devices.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _bluetoothEnabled = MutableStateFlow(BluetoothDevices(app).isEnabled())
    val bluetoothEnabled: StateFlow<Boolean> = _bluetoothEnabled.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private var scanCallback: ScanCallback? = null
    private var scanTimeout: Job? = null

    fun update(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch {
            runCatchingUi { graph.settings.update(transform) }.onFailure { _message.value = it.userMessage() }
        }
    }

    fun hasConnectPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(app, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun hasScanPermission(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(app, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
        }

    /** Lists paired Classic adapters and scans for nearby BLE adapters that do not pair in system settings. */
    @SuppressLint("MissingPermission")
    fun refreshDevices() {
        stopScan()
        if (!hasConnectPermission() || !hasScanPermission()) {
            _devices.value = emptyList()
            _message.value = "Grant Bluetooth scan/connect permission to find OBD adapters."
            return
        }
        viewModelScope.launch {
            val paired = withContext(Dispatchers.IO) {
                try {
                    val manager = app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                    val adapter = manager?.adapter
                    adapter?.bondedDevices
                        ?.map { d -> AdapterDevice(d.name ?: "Unnamed device", d.address, isBle = false) }
                        ?.sortedBy { it.name.lowercase() }
                        ?: emptyList()
                } catch (e: SecurityException) {
                    emptyList()
                }
            }
            _devices.value = paired
            startBleScan()
        }
    }

    fun stopDeviceScan() = stopScan()

    fun reportBluetoothEnableFailure(message: String) {
        _message.value = message
    }

    @SuppressLint("MissingPermission")
    private fun startBleScan() {
        try {
            val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            _bluetoothEnabled.value = adapter != null && adapter.isEnabled
            if (!_bluetoothEnabled.value) {
                _message.value = "Turn Bluetooth on to scan for OBD adapters."
                return
            }
            val scanner = adapter?.bluetoothLeScanner
            if (scanner == null) {
                _message.value = "BLE scanning is unavailable on this device."
                return
            }
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    val device = result.device
                    val name = result.scanRecord?.deviceName?.takeIf { it.isNotBlank() }
                        ?: runCatching { device.name }.getOrNull()?.takeIf { it.isNotBlank() }
                        ?: device.address
                    val found = AdapterDevice(name, device.address, isBle = true)
                    _devices.value = (_devices.value.filterNot { it.address == found.address } + found)
                        .sortedWith(compareByDescending<AdapterDevice> { BluetoothDevices.looksLikeObd(it.name) }
                            .thenBy { it.name.lowercase() })
                }

                override fun onScanFailed(errorCode: Int) {
                    _scanning.value = false
                    scanCallback = null
                    scanTimeout?.cancel()
                    scanTimeout = null
                    _message.value = "Bluetooth scan failed (error $errorCode)."
                }
            }
            scanner.startScan(
                null,
                ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
                callback,
            )
            scanCallback = callback
            _scanning.value = true
            scanTimeout = viewModelScope.launch {
                delay(BLE_SCAN_DURATION_MS)
                stopScan()
            }
        } catch (e: SecurityException) {
            _bluetoothEnabled.value = false
            _message.value = "Bluetooth scan permission was denied."
        } catch (e: RuntimeException) {
            _message.value = "Could not scan for Bluetooth adapters: ${e.message ?: "Bluetooth error"}"
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        val callback = scanCallback ?: return
        scanCallback = null
        scanTimeout?.cancel()
        scanTimeout = null
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        try {
            adapter?.bluetoothLeScanner?.stopScan(callback)
        } catch (e: SecurityException) {
            _message.value = "Bluetooth scan permission was revoked."
        } finally {
            _scanning.value = false
        }
    }

    override fun onCleared() {
        stopScan()
        super.onCleared()
    }

    fun exportBackup(uri: Uri) {
        _busy.value = true
        viewModelScope.launch {
            runCatchingUi { backup.exportJson(uri) }
                .onSuccess { _message.value = "Backup exported" }
                .onFailure { _message.value = "Export failed: " + it.userMessage() }
            _busy.value = false
        }
    }

    fun importBackup(uri: Uri) {
        _busy.value = true
        viewModelScope.launch {
            runCatchingUi { backup.importJson(uri) }
                .onSuccess { r ->
                    _message.value = "Imported ${r.trips} trips, ${r.samples} samples, ${r.maintenance} service items, ${r.fillUps} fill-ups"
                }
                .onFailure { _message.value = "Import failed (nothing changed): " + it.userMessage() }
            _busy.value = false
        }
    }

    fun clearMessage() {
        _message.value = null
    }

    companion object {
        private const val BLE_SCAN_DURATION_MS = 12_000L

        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer { SettingsViewModel(app(), graph()) }
        }
    }
}
