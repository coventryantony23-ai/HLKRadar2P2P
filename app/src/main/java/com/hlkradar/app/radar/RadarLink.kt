package com.hlkradar.app.radar

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

/**
 * Bluetooth LE link to ONE HLK-LD2410C. Several links can be open at once
 * (one per radar). Service FFF0, notify FFF1, write FFF2.
 * All state is touched on the main thread only.
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
class RadarLink(private val context: Context) {

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("0000fff0-0000-1000-8000-00805f9b34fb")
        val NOTIFY_UUID: UUID = UUID.fromString("0000fff1-0000-1000-8000-00805f9b34fb")
        val WRITE_UUID: UUID = UUID.fromString("0000fff2-0000-1000-8000-00805f9b34fb")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val MAX_RETRIES = 8
    }

    enum class Conn { DISCONNECTED, CONNECTING, CONNECTED, AUTH_FAILED }

    val connection = MutableStateFlow(Conn.DISCONNECTED)
    val frames = MutableSharedFlow<Any>(extraBufferCapacity = 128)
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    var deviceAddress: String? = null
        private set
    var onReady: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private var gatt: BluetoothGatt? = null
    private var writeChar: BluetoothGattCharacteristic? = null
    private val queue = ArrayDeque<ByteArray>()
    private var writing = false
    private var writeFailures = 0
    private val parser = Ld2410Parser()
    private var userDisconnect = false
    private var retries = 0

    private val adapter get() = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private fun log(m: String) = android.util.Log.i("HLKRadar", m)

    fun connect(address: String, auto: Boolean = false) {
        // never cancel an attempt that is already running for the same radar
        if (!auto && deviceAddress == address && (gatt != null || scanCb != null) &&
            (connection.value == Conn.CONNECTING || connection.value == Conn.CONNECTED)
        ) {
            log("connect $address: already ${connection.value}, ignored")
            return
        }
        closeGatt()
        userDisconnect = false
        if (!auto) retries = 0
        deviceAddress = address
        val device = try {
            adapter?.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            null
        }
        if (device == null || adapter?.isEnabled != true) {
            connection.value = Conn.DISCONNECTED
            if (!auto) messages.tryEmit("Bluetooth is off or not available")
            return
        }
        connection.value = Conn.CONNECTING
        servicesAsked = false
        refreshed = false
        // Ways to connect, changed on each retry. Some phones (e.g. ZTE / Unisoc, Android 11)
        // only connect right after they have just seen the radar's broadcast.
        //  0: scan, connect the moment the radar is seen      1: same, with auto-connect
        //  2: connect straight away by address (works on most phones)
        when (retries % 3) {
            0 -> scanThenConnect(address, false)
            1 -> scanThenConnect(address, true)
            else -> openGatt(device, false, "by address")
        }
    }

    private var scanCb: android.bluetooth.le.ScanCallback? = null

    private fun stopScanCb() {
        val cb = scanCb ?: return
        scanCb = null
        try { adapter?.bluetoothLeScanner?.stopScan(cb) } catch (_: Exception) {}
    }

    private fun scanThenConnect(address: String, autoConnect: Boolean) {
        val scanner = adapter?.bluetoothLeScanner
        val fallback = { openGatt(adapter!!.getRemoteDevice(address), autoConnect, "radar not seen by scan") }
        if (scanner == null) { fallback(); return }
        log("connect $address try ${retries + 1}: scanning for the radar first (autoConnect=$autoConnect)")
        val cb = object : android.bluetooth.le.ScanCallback() {
            override fun onScanResult(callbackType: Int, result: android.bluetooth.le.ScanResult) {
                main.post {
                    if (scanCb !== this || userDisconnect) return@post
                    stopScanCb()
                    log("radar seen (rssi ${result.rssi}), connecting now")
                    // a short pause after stopping the scan helps some Bluetooth chips
                    main.postDelayed({ if (!userDisconnect && gatt == null) openGatt(result.device, autoConnect, "after scan") }, 200)
                }
            }
            override fun onScanFailed(errorCode: Int) {
                main.post {
                    if (scanCb !== this) return@post
                    log("scan for radar failed: $errorCode")
                    scanCb = null
                    if (!userDisconnect) fallback()
                }
            }
        }
        scanCb = cb
        try {
            val filter = android.bluetooth.le.ScanFilter.Builder().setDeviceAddress(address).build()
            val settings = android.bluetooth.le.ScanSettings.Builder()
                .setScanMode(android.bluetooth.le.ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            scanner.startScan(listOf(filter), settings, cb)
        } catch (e: Exception) {
            log("scan for radar could not start: $e")
            scanCb = null
            fallback()
            return
        }
        main.postDelayed({
            if (scanCb === cb) {
                stopScanCb()
                if (!userDisconnect) fallback()
            }
        }, 12_000)
    }

    private fun openGatt(device: BluetoothDevice, autoConnect: Boolean, how: String) {
        if (userDisconnect) return
        log("connectGatt ${device.address} ($how) autoConnect=$autoConnect try ${retries + 1}")
        gatt = if (Build.VERSION.SDK_INT >= 26) {
            device.connectGatt(context, autoConnect, callback, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, main)
        } else {
            device.connectGatt(context, autoConnect, callback, BluetoothDevice.TRANSPORT_LE)
        }
        val g = gatt
        val address = device.address
        // some phones never report anything: give up on this attempt and try another way
        main.postDelayed({
            if (gatt === g && connection.value == Conn.CONNECTING && !userDisconnect) {
                log("no answer from the radar, trying another way")
                closeGatt()
                if (retries < MAX_RETRIES) { retries++; connect(address, auto = true) } else {
                    connection.value = Conn.DISCONNECTED
                    messages.tryEmit("Could not connect to the radar. Make sure no other phone is connected to it, then tap Connect.")
                }
            }
        }, if (autoConnect) 35_000 else 20_000)
    }

    private var servicesAsked = false
    private var refreshed = false

    private fun askServices(g: BluetoothGatt) {
        if (g != gatt || servicesAsked) return
        servicesAsked = true
        if (!g.discoverServices()) main.postDelayed({ if (g == gatt) g.discoverServices() }, 1_000)
    }

    /** Clears Android's cached list of services (helps when a phone remembers an old one). */
    private fun refreshCache(g: BluetoothGatt): Boolean = try {
        val m = g.javaClass.getMethod("refresh")
        m.invoke(g) as? Boolean ?: false
    } catch (_: Exception) {
        false
    }

    fun disconnect() {
        userDisconnect = true
        closeGatt()
        connection.value = Conn.DISCONNECTED
    }

    fun markAuthFailed() {
        userDisconnect = true
        closeGatt()
        connection.value = Conn.AUTH_FAILED
    }

    private fun closeGatt() {
        stopScanCb()
        gatt?.let {
            try {
                it.disconnect()
                it.close()
            } catch (_: Exception) {
            }
        }
        gatt = null
        writeChar = null
        queue.clear()
        writing = false
    }

    private fun ready() {
        log("radar ready")
        connection.value = Conn.CONNECTED
        retries = 0
        onReady?.invoke()
    }

    fun send(vararg packets: ByteArray) {
        main.post {
            packets.forEach { queue.addLast(it) }
            pump()
        }
    }

    private fun pump() {
        if (writing) return
        val g = gatt ?: return
        val c = writeChar ?: return
        val packet = queue.removeFirstOrNull() ?: return
        writing = true
        val type = if ((c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0)
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        else
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        val ok = if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, packet, type) == BluetoothStatusCodes.SUCCESS
        } else {
            c.writeType = type
            c.value = packet
            g.writeCharacteristic(c)
        }
        if (!ok) {
            writing = false
            writeFailures++
            if (writeFailures < 20) {
                queue.addFirst(packet)
                main.postDelayed({ pump() }, 100)
            } else {
                writeFailures = 0
                messages.tryEmit("Could not send command to radar")
            }
        } else {
            writeFailures = 0
        }
    }

    private fun writeDescriptor(g: BluetoothGatt, d: BluetoothGattDescriptor, value: ByteArray) {
        if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(d, value)
        } else {
            d.value = value
            g.writeDescriptor(d)
        }
    }

    private fun handleData(value: ByteArray) {
        main.post { parser.feed(value).forEach { frames.tryEmit(it) } }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            log("connection state=$newState status=$status")
            main.post {
                if (g != gatt) return@post
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    // wait a moment (older chips fail if asked straight away); if the MTU answer
                    // never comes, discover the services anyway
                    main.postDelayed({
                        if (g != gatt) return@postDelayed
                        if (!g.requestMtu(185)) askServices(g)
                        else main.postDelayed({ askServices(g) }, 2_000)
                    }, 600)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    closeGatt()
                    val address = deviceAddress
                    if (!userDisconnect && address != null && retries < MAX_RETRIES) {
                        retries++
                        connection.value = Conn.CONNECTING
                        main.postDelayed({
                            if (!userDisconnect && gatt == null) connect(address, auto = true)
                        }, 3_000)
                    } else {
                        connection.value = Conn.DISCONNECTED
                    }
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            log("mtu $mtu status=$status")
            main.post { askServices(g) }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            log("services status=$status: ${g.services.map { it.uuid.toString().substring(4, 8) }}")
            main.post {
                if (g != gatt) return@post
                val service = g.getService(SERVICE_UUID)
                val notify = service?.getCharacteristic(NOTIFY_UUID)
                val write = service?.getCharacteristic(WRITE_UUID)
                if ((notify == null || write == null) && !refreshed) {
                    // the phone may be showing an old cached service list: clear it and look again
                    refreshed = true
                    refreshCache(g)
                    main.postDelayed({ if (g == gatt) g.discoverServices() }, 800)
                    return@post
                }
                if (notify == null || write == null) {
                    messages.tryEmit("This device is not an HLK radar")
                    disconnect()
                    return@post
                }
                writeChar = write
                g.setCharacteristicNotification(notify, true)
                val cccd = notify.getDescriptor(CCCD_UUID)
                if (cccd != null) {
                    writeDescriptor(g, cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                    // some phones never confirm this write: carry on anyway
                    main.postDelayed({ if (g == gatt && connection.value != Conn.CONNECTED) ready() }, 2_000)
                } else {
                    ready()
                }
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            main.post { if (g == gatt && connection.value != Conn.CONNECTED) ready() }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            main.post {
                if (g != gatt) return@post
                writing = false
                main.postDelayed({ pump() }, 60)
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            if (characteristic.uuid == NOTIFY_UUID) handleData(value.copyOf())
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= 33) return
            val v = characteristic.value ?: return
            if (characteristic.uuid == NOTIFY_UUID) handleData(v.copyOf())
        }
    }
}
