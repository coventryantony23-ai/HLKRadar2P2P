package com.hlkradar.app.radar

/**
 * HLK-LD2410C serial protocol (the same frames are used over the BLE
 * FFF1 / FFF2 characteristics).
 *
 * Command frame : FD FC FB FA | len(2, LE) | cmd(2, LE) | value | 04 03 02 01
 * Report frame  : F4 F3 F2 F1 | len(2, LE) | type | AA | data... | 55 00 | F8 F7 F6 F5
 * ACK frame     : FD FC FB FA | len | (cmd | 0x0100) | status(2) | value | 04 03 02 01
 */
object Ld2410 {
    const val CMD_ENABLE_CONFIG = 0x00FF
    const val CMD_END_CONFIG = 0x00FE
    const val CMD_READ_PARAMS = 0x0061
    const val CMD_ENGINEERING_ON = 0x0062
    const val CMD_ENGINEERING_OFF = 0x0063
    const val CMD_READ_FIRMWARE = 0x00A0
    const val CMD_RESTART = 0x00A3
    const val CMD_BLUETOOTH = 0x00A4
    const val CMD_READ_MAC = 0x00A5
    const val CMD_BT_PERMISSION = 0x00A8
    const val CMD_SET_PASSWORD = 0x00A9

    const val DEFAULT_PASSWORD = "HiLink"
    const val GATE_METERS = 0.75f

    internal val CMD_HEAD = bytes(0xFD, 0xFC, 0xFB, 0xFA)
    internal val CMD_TAIL = bytes(0x04, 0x03, 0x02, 0x01)
    internal val DATA_HEAD = bytes(0xF4, 0xF3, 0xF2, 0xF1)

    private fun bytes(vararg v: Int): ByteArray = ByteArray(v.size) { v[it].toByte() }

    fun command(cmd: Int, value: ByteArray = ByteArray(0)): ByteArray {
        val len = 2 + value.size
        return CMD_HEAD +
            bytes(len and 0xFF, (len shr 8) and 0xFF, cmd and 0xFF, (cmd shr 8) and 0xFF) +
            value + CMD_TAIL
    }

    fun enableConfig() = command(CMD_ENABLE_CONFIG, bytes(0x01, 0x00))
    fun endConfig() = command(CMD_END_CONFIG)
    fun readFirmware() = command(CMD_READ_FIRMWARE)
    fun readParams() = command(CMD_READ_PARAMS)
    fun readMac() = command(CMD_READ_MAC, bytes(0x01, 0x00))
    fun restart() = command(CMD_RESTART)
    /** Engineering mode adds the energy of each 0.75 m gate to every report. */
    fun engineering(on: Boolean) = command(if (on) CMD_ENGINEERING_ON else CMD_ENGINEERING_OFF)
    fun setBluetooth(on: Boolean) = command(CMD_BLUETOOTH, if (on) bytes(0x01, 0x00) else bytes(0x00, 0x00))
    fun bluetoothPermission(password: String) = command(CMD_BT_PERMISSION, password.toByteArray(Charsets.US_ASCII))
    fun setPassword(password: String) = command(CMD_SET_PASSWORD, password.toByteArray(Charsets.US_ASCII))

    /** The module accepts exactly 6 printable ASCII characters. */
    fun isValidPassword(pw: String) = pw.length == 6 && pw.all { it.code in 0x21..0x7E }

    fun firmwareString(payload: ByteArray): String? {
        if (payload.size < 8) return null
        val majorLo = u8(payload, 2)
        val majorHi = u8(payload, 3)
        val minor = u8(payload, 4).toLong() or (u8(payload, 5).toLong() shl 8) or
            (u8(payload, 6).toLong() shl 16) or (u8(payload, 7).toLong() shl 24)
        return "V%d.%02X.%08X".format(majorHi, majorLo, minor)
    }

    fun macString(payload: ByteArray): String? {
        if (payload.size < 6) return null
        return (0 until 6).joinToString(":") { "%02X".format(u8(payload, it)) }
    }

    data class Params(
        val maxGate: Int,
        val maxMovingGate: Int,
        val maxStillGate: Int,
        val timeoutS: Int,
        val movingSens: List<Int> = emptyList(),
        val stillSens: List<Int> = emptyList(),
    )

    fun parseParams(payload: ByteArray): Params? {
        if (payload.size < 4 || u8(payload, 0) != 0xAA) return null
        val n = u8(payload, 1)
        val tIdx = 4 + 2 * (n + 1)
        val timeout = if (payload.size >= tIdx + 2) u16(payload, tIdx) else -1
        val moving = (0..n).mapNotNull { i -> (4 + i).takeIf { it < payload.size }?.let { u8(payload, it) } }
        val still = (0..n).mapNotNull { i -> (5 + n + i).takeIf { it < payload.size }?.let { u8(payload, it) } }
        return Params(n, u8(payload, 2), u8(payload, 3), timeout, moving, still)
    }

    internal fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    internal fun u16(b: ByteArray, i: Int) = u8(b, i) or (u8(b, i + 1) shl 8)
}

class RadarReport(
    val state: Int,
    val movingCm: Int,
    val movingEnergy: Int,
    val stillCm: Int,
    val stillEnergy: Int,
    val detectCm: Int,
    /** Energy per 0.75 m gate (engineering mode only). */
    val gateMoving: IntArray? = null,
    val gateStill: IntArray? = null,
) {
    val stateText: String
        get() = when (state) {
            0 -> "No target"
            1 -> "Moving target"
            2 -> "Still target"
            3 -> "Moving + still target"
            else -> "Unknown"
        }
}

class RadarAck(val command: Int, val success: Boolean, val payload: ByteArray)

/** Re-assembles frames from BLE notifications, which can be split or joined. */
class Ld2410Parser {
    private var buf = ByteArray(0)

    fun feed(data: ByteArray): List<Any> {
        buf += data
        val out = mutableListOf<Any>()
        while (true) {
            val start = findHeader()
            if (start < 0) {
                if (buf.size > 3) buf = buf.copyOfRange(buf.size - 3, buf.size)
                break
            }
            if (start > 0) buf = buf.copyOfRange(start, buf.size)
            if (buf.size < 6) break
            val len = Ld2410.u16(buf, 4)
            if (len > 512) {
                buf = buf.copyOfRange(1, buf.size)
                continue
            }
            val total = 6 + len + 4
            if (buf.size < total) break
            val isCommand = buf[0] == 0xFD.toByte()
            val body = buf.copyOfRange(6, 6 + len)
            buf = buf.copyOfRange(total, buf.size)
            val frame = if (isCommand) parseAck(body) else parseReport(body)
            if (frame != null) out.add(frame)
        }
        if (buf.size > 4096) buf = ByteArray(0)
        return out
    }

    private fun findHeader(): Int {
        for (i in 0..buf.size - 4) {
            if (matches(i, Ld2410.CMD_HEAD) || matches(i, Ld2410.DATA_HEAD)) return i
        }
        return -1
    }

    private fun matches(at: Int, head: ByteArray): Boolean {
        for (j in head.indices) if (buf[at + j] != head[j]) return false
        return true
    }

    private fun parseReport(body: ByteArray): RadarReport? {
        if (body.size < 11 || Ld2410.u8(body, 1) != 0xAA) return null
        var gm: IntArray? = null
        var gs: IntArray? = null
        // engineering frame: type 0x01, then max moving gate N, max still gate M, N+1 moving and M+1 still energies
        if (Ld2410.u8(body, 0) == 0x01 && body.size >= 13) {
            val n = Ld2410.u8(body, 11)
            val m = Ld2410.u8(body, 12)
            if (n <= 15 && m <= 15 && body.size >= 13 + (n + 1) + (m + 1)) {
                gm = IntArray(n + 1) { Ld2410.u8(body, 13 + it) }
                gs = IntArray(m + 1) { Ld2410.u8(body, 14 + n + it) }
            }
        }
        return RadarReport(
            state = Ld2410.u8(body, 2),
            movingCm = Ld2410.u16(body, 3),
            movingEnergy = Ld2410.u8(body, 5),
            stillCm = Ld2410.u16(body, 6),
            stillEnergy = Ld2410.u8(body, 8),
            detectCm = Ld2410.u16(body, 9),
            gateMoving = gm,
            gateStill = gs,
        )
    }

    private fun parseAck(body: ByteArray): RadarAck? {
        if (body.size < 4) return null
        val cmd = Ld2410.u16(body, 0) and 0xFF
        val status = Ld2410.u16(body, 2)
        return RadarAck(cmd, status == 0, body.copyOfRange(4, body.size))
    }
}
