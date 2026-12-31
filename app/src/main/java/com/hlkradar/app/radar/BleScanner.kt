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
    /** How many Bluetooth devices the last scan saw (to tell "scan works" from "radar not seen"). */
    val seenCount = MutableStateFlow(0)
    private val radarUuid = ParcelUuid.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
    private val seen = HashSet<String>()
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
        val hasRadarService = record?.serviceUuids?.contains(radarUuid) == true
        val isRadar = hasRadarService || (name != null && (name.contains("HLK", true) || name.contains("2410") || name.contains("LD24", true)))
        main.post {
            if (seen.add(address)) seenCount.value = seen.size
            val old = found.value.find { it.address == address }
            // some phones only get the name in some packets: keep the best we have
            val bestName = name ?: old?.name?.takeIf { !it.startsWith("Unknown") } ?: if (bt != null) "BTHome sensor" else "Unknown device"
            val item = Found(address, bestName, result.rssi, isRadar || old?.isRadar == true, bt ?: old?.bthome)
            val list = found.value.filter { it.address != address } + item
            found.value = list.sortedWith(compareByDescending<Found> { it.isRadar }.thenByDescending { it.rssi })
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

    /** Android 11 and older return no scan results at all while Location is off. */
    fun locationNeededAndOff(): Boolean {
        if (android.os.Build.VERSION.SDK_INT >= 31) return false
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager ?: return false
        return !androidx.core.location.LocationManagerCompat.isLocationEnabled(lm)
    }

    private var lastStart = 0L

    fun startDiscovery() {
        val scanner = adapter?.bluetoothLeScanner
        if (!bluetoothEnabled || scanner == null) {
            messages.tryEmit("Turn on Bluetooth first")
            return
        }
        if (locationNeededAndOff()) {
            messages.tryEmit("Turn on Location (GPS) – Android 11 needs it to find Bluetooth devices")
        }
        if (scanning.value) return
        // Android blocks apps that start more than 5 scans in 30 s (silently: no results)
        val wait = 6_500L - (android.os.SystemClock.elapsedRealtime() - lastStart)
        if (wait > 0) {
            scanning.value = true
            main.postDelayed({ scanning.value = false; startDiscovery() }, wait)
            return
        }
        lastStart = android.os.SystemClock.elapsedRealtime()
        found.value = emptyList()
        seen.clear()
        seenCount.value = 0
        scanning.value = true
        try {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), discoveryCallback)
        } catch (e: Exception) {
            scanning.value = false
            messages.tryEmit("Could not start scan: ${e.message}")
            return
        }
        main.postDelayed({ stopDiscovery() }, 15_000)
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
