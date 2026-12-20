package com.hlkradar.app.sensors

import android.content.Context
import com.hlkradar.app.radar.Ld2410
import com.hlkradar.app.radar.RadarAck
import com.hlkradar.app.radar.RadarLink
import com.hlkradar.app.radar.RadarReport
import com.hlkradar.app.radar.Store
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * One HLK-LD2410C: its Bluetooth link, password unlock, module info and commands.
 * Several can run at once.
 */
class RadarSensor(
    context: Context,
    private val store: Store,
    private val scope: CoroutineScope,
    var info: SensorInfo,
    private val message: (String) -> Unit,
) {
    val id get() = info.id
    val address get() = info.address ?: ""
    val link = RadarLink(context)
    val connection = link.connection

    val report = MutableStateFlow<RadarReport?>(null)
    val firmware = MutableStateFlow<String?>(null)
    val mac = MutableStateFlow<String?>(null)
    val maxDistanceM = MutableStateFlow(6f)
    val timeoutS = MutableStateFlow<Int?>(null)
    val usingDefaultPassword = MutableStateFlow(false)
    val lastReport = MutableStateFlow(0L)

    private var sessionPassword: String? = null
    private var pendingPassword = Ld2410.DEFAULT_PASSWORD
    private var pendingNewPassword: String? = null
    private var authJob: Job? = null
    private var authed = false
    var wantConnection = false
        private set

    init {
        link.onReady = { onReady() }
        scope.launch { link.frames.collect { onFrame(it) } }
        scope.launch { link.messages.collect { message("${info.name}: $it") } }
        scope.launch {
            connection.collect { if (it != RadarLink.Conn.CONNECTED) report.value = null }
        }
        scope.launch {
            // keep trying while the user wants this radar connected (overnight recording)
            while (true) {
                delay(30_000)
                if (wantConnection && connection.value == RadarLink.Conn.DISCONNECTED && address.isNotBlank() && !store.bluetoothOff(address)) {
                    link.connect(address, auto = true)
                }
            }
        }
    }

    fun connect() {
        if (address.isBlank()) return
        wantConnection = true
        firmware.value = null
        mac.value = null
        link.connect(address)
    }

    fun disconnect() {
        wantConnection = false
        link.disconnect()
    }

    fun tryPassword(pw: String) {
        if (!Ld2410.isValidPassword(pw)) {
            message("Password must be exactly 6 characters")
            return
        }
        sessionPassword = pw
        connect()
    }

    fun currentPassword(): String? = sessionPassword

    private fun passwordFor(): String = sessionPassword ?: store.password(address) ?: Ld2410.DEFAULT_PASSWORD

    private fun onReady() {
        authed = false
        pendingPassword = passwordFor()
        link.send(Ld2410.bluetoothPermission(pendingPassword))
        authJob?.cancel()
        authJob = scope.launch {
            delay(3_000)
            if (!authed && connection.value == RadarLink.Conn.CONNECTED) afterAuth()
        }
    }

    private fun afterAuth() {
        if (authed) return
        authed = true
        authJob?.cancel()
        sessionPassword = pendingPassword
        if (store.rememberPassword) store.setPassword(address, pendingPassword)
        store.setBluetoothOff(address, false)
        usingDefaultPassword.value = pendingPassword == Ld2410.DEFAULT_PASSWORD
        link.send(Ld2410.enableConfig(), Ld2410.readFirmware(), Ld2410.readMac(), Ld2410.readParams(), Ld2410.endConfig())
    }

    private fun onFrame(f: Any) {
        when (f) {
            is RadarReport -> {
                report.value = f
                lastReport.value = System.currentTimeMillis()
            }
            is RadarAck -> onAck(f)
        }
    }

    private fun onAck(a: RadarAck) {
        when (a.command) {
            Ld2410.CMD_BT_PERMISSION -> if (a.success) {
                afterAuth()
            } else {
                authJob?.cancel()
                sessionPassword = null
                wantConnection = false
                link.markAuthFailed()
                message("${info.name}: wrong Bluetooth password")
            }
            Ld2410.CMD_READ_FIRMWARE -> if (a.success) firmware.value = Ld2410.firmwareString(a.payload)
            Ld2410.CMD_READ_MAC -> if (a.success) mac.value = Ld2410.macString(a.payload)
            Ld2410.CMD_READ_PARAMS -> if (a.success) {
                Ld2410.parseParams(a.payload)?.let { p ->
                    if (p.maxMovingGate > 0) maxDistanceM.value = p.maxMovingGate * Ld2410.GATE_METERS
                    if (p.timeoutS >= 0) timeoutS.value = p.timeoutS
                }
            }
            Ld2410.CMD_SET_PASSWORD -> {
                val newPw = pendingNewPassword
                pendingNewPassword = null
                if (a.success && newPw != null) {
                    sessionPassword = newPw
                    store.setPassword(address, if (store.rememberPassword) newPw else null)
                    usingDefaultPassword.value = newPw == Ld2410.DEFAULT_PASSWORD
                    message("Password changed. ${info.name} is restarting…")
                } else if (!a.success) {
                    message("Radar refused the new password")
                }
            }
            Ld2410.CMD_BLUETOOTH -> if (a.success) message("Bluetooth turns off after restart")
        }
    }

    fun changePassword(current: String, newPw: String, confirm: String): Boolean {
        val known = sessionPassword
        when {
            connection.value != RadarLink.Conn.CONNECTED -> message("Connect to the radar first")
            known != null && current != known -> message("Current password is wrong")
            !Ld2410.isValidPassword(newPw) -> message("New password must be exactly 6 letters, numbers or symbols")
            newPw != confirm -> message("New passwords don't match")
            else -> {
                pendingNewPassword = newPw
                link.send(Ld2410.enableConfig(), Ld2410.setPassword(newPw), Ld2410.endConfig(), Ld2410.enableConfig(), Ld2410.restart())
                return true
            }
        }
        return false
    }

    fun setRememberPassword(on: Boolean) {
        store.rememberPassword = on
        store.setPassword(address, if (on) sessionPassword else null)
    }

    fun turnBluetoothOff(confirmPw: String): Boolean {
        val known = sessionPassword
        if (connection.value != RadarLink.Conn.CONNECTED) {
            message("Connect to the radar first")
            return false
        }
        if (known != null && confirmPw != known) {
            message("Password is wrong")
            return false
        }
        link.send(Ld2410.enableConfig(), Ld2410.setBluetooth(false), Ld2410.endConfig(), Ld2410.enableConfig(), Ld2410.restart())
        store.setBluetoothOff(address, true)
        scope.launch {
            delay(2_000)
            disconnect()
            message("Bluetooth is off. Use a wired serial connection to turn it back on.")
        }
        return true
    }

    fun restartModule() {
        if (connection.value != RadarLink.Conn.CONNECTED) return
        link.send(Ld2410.enableConfig(), Ld2410.restart())
        message("Restarting ${info.name}…")
    }
}
