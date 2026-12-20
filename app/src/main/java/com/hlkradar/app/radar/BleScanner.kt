package com.hlkradar.app.radar

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Two kinds of scanning:
 *  - discovery: a 12 s scan when the user adds a sensor (radars + BTHome devices)
 *  - passive:   a filtered, low-power scan that keeps reading BTHome sensors
 */
@SuppressLint("MissingPermission")
class BleScanner(private val context: Context) {

    data class Found(
        val address: String,
        val name: String,
        val rssi: Int,
        val isRadar: Boolean,
        val bthome: BtHome.Reading?,
    )

    val found = MutableStateFlow<List<Found>>(emptyList())
    val scanning = MutableStateFlow(false)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** Called for every BTHome advertisement (address, rssi, reading). */
    var onBtHome: ((String, Int, BtHome.Reading) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private val bthomeUuid = ParcelUuid.fromString(BtHome.SERVICE_UUID)
    private var passiveOn = false

    private val adapter get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    val bluetoothEnabled: Boolean get() = adapter?.isEnabled == true

    private fun handle(result: ScanResult, discovery: Boolean) {
        val record = result.scanRecord
        val bt = BtHome.parse(record?.getServiceData(bthomeUuid))
        val address = result.device.address
        if (bt != null) main.post { onBtHome?.invoke(address, result.rssi, bt) }
        if (!discovery) return
        val name = record?.deviceName ?: try {
            result.device.name
        } catch (_: SecurityException) {
            null
        }
        val isRadar = name != null && (name.contains("HLK", true) || name.contains("2410"))
        if (name == null && bt == null) return
        val item = Found(address, name ?: "BTHome sensor", result.rssi, isRadar, bt)
        main.post {
            val list = found.value.filter { it.address != item.address } + item
            found.value = list.sortedByDescending { it.rssi }
        }
    }

    private val discoveryCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = handle(result, true)
        override fun onScanFailed(errorCode: Int) {
            main.post {
                scanning.value = false
                messages.tryEmit("Scan failed (code $errorCode)")
            }
        }
    }

    private val passiveCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = handle(result, false)
        override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach { handle(it, false) }
    }

    fun startDiscovery() {
        val scanner = adapter?.bluetoothLeScanner
        if (!bluetoothEnabled || scanner == null) {
            messages.tryEmit("Turn on Bluetooth first")
            return
        }
        stopDiscovery()
        found.value = emptyList()
        scanning.value = true
        try {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), discoveryCallback)
        } catch (e: Exception) {
            scanning.value = false
            messages.tryEmit("Could not start scan: ${e.message}")
            return
        }
        main.postDelayed({ stopDiscovery() }, 12_000)
    }

    fun stopDiscovery() {
        if (!scanning.value) return
        scanning.value = false
        try {
            adapter?.bluetoothLeScanner?.stopScan(discoveryCallback)
        } catch (_: Exception) {
        }
    }

    /** Keeps BTHome sensors updated. Filtered, so Android allows it with the screen off. */
    fun setPassive(on: Boolean) {
        if (on == passiveOn) return
        val scanner = adapter?.bluetoothLeScanner ?: return
        try {
            if (on) {
                val filter = ScanFilter.Builder().setServiceData(bthomeUuid, ByteArray(0)).build()
                val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_POWER).build()
                scanner.startScan(listOf(filter), settings, passiveCallback)
            } else {
                scanner.stopScan(passiveCallback)
            }
            passiveOn = on
        } catch (_: Exception) {
        }
    }

    /** Restarts the passive scan (Android may stop long scans on its own). */
    fun refreshPassive() {
        if (!passiveOn) return
        setPassive(false)
        setPassive(true)
    }
}
