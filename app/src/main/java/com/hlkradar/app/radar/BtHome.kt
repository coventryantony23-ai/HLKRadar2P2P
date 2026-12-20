package com.hlkradar.app.radar

/**
 * Parser for BTHome v2 advertisements (service data UUID 0xFCD2), the open format
 * used by many Bluetooth door, motion and climate sensors (e.g. Shelly BLU,
 * thermometers with BTHome firmware). Encrypted packets are recognised but not read.
 */
object BtHome {
    const val SERVICE_UUID = "0000fcd2-0000-1000-8000-00805f9b34fb"

    data class Reading(
        val encrypted: Boolean = false,
        val battery: Int? = null,
        val temperature: Float? = null,
        val humidity: Float? = null,
        val motion: Boolean? = null,
        val open: Boolean? = null,
        val button: Int? = null,
        val illuminance: Float? = null,
    )

    // object id -> byte length (fixed-size objects only)
    private val LENGTHS: Map<Int, Int> = buildMap {
        listOf(0x00, 0x01, 0x09, 0x0F, 0x10, 0x11, 0x15, 0x16, 0x17, 0x18, 0x19, 0x1A, 0x1B, 0x1C, 0x1D, 0x1E,
            0x1F, 0x20, 0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28, 0x29, 0x2A, 0x2B, 0x2C, 0x2D, 0x2E, 0x2F,
            0x3A, 0x46, 0x57, 0x58, 0x59, 0x60).forEach { put(it, 1) }
        listOf(0x02, 0x03, 0x06, 0x07, 0x08, 0x0C, 0x0D, 0x0E, 0x12, 0x13, 0x14, 0x3C, 0x3D, 0x3F, 0x40, 0x41,
            0x43, 0x44, 0x45, 0x47, 0x48, 0x49, 0x4A, 0x51, 0x52, 0x56, 0x5A, 0x5D, 0x5E, 0x5F, 0x61, 0xF0).forEach { put(it, 2) }
        listOf(0x04, 0x05, 0x0A, 0x0B, 0x42, 0x4B, 0xF2).forEach { put(it, 3) }
        listOf(0x3E, 0x4C, 0x4D, 0x4E, 0x4F, 0x50, 0x55, 0x5B, 0x5C, 0xF1).forEach { put(it, 4) }
    }

    fun parse(data: ByteArray?): Reading? {
        if (data == null || data.isEmpty()) return null
        val info = data[0].toInt() and 0xFF
        val version = (info shr 5) and 0x07
        if (version != 2) return null
        if ((info and 0x01) != 0) return Reading(encrypted = true)
        var r = Reading()
        var i = 1
        while (i < data.size) {
            val id = data[i].toInt() and 0xFF
            i++
            if (id == 0x53 || id == 0x54) { // text / raw: length-prefixed
                if (i >= data.size) break
                val len = data[i].toInt() and 0xFF
                i += 1 + len
                continue
            }
            val len = LENGTHS[id] ?: break
            if (i + len > data.size) break
            val u = unsigned(data, i, len)
            r = when (id) {
                0x01 -> r.copy(battery = u.toInt())
                0x02 -> r.copy(temperature = signed16(u) * 0.01f)
                0x45 -> r.copy(temperature = signed16(u) * 0.1f)
                0x57 -> r.copy(temperature = u.toByte().toFloat())
                0x03 -> r.copy(humidity = u * 0.01f)
                0x2E -> r.copy(humidity = u.toFloat())
                0x05 -> r.copy(illuminance = u * 0.01f)
                0x21, 0x22, 0x23, 0x25 -> r.copy(motion = u != 0L)
                0x11, 0x1A, 0x1B, 0x2D -> r.copy(open = u != 0L)
                0x3A -> r.copy(button = u.toInt())
                else -> r
            }
            i += len
        }
        return r
    }

    private fun unsigned(d: ByteArray, at: Int, len: Int): Long {
        var v = 0L
        for (k in 0 until len) v = v or ((d[at + k].toLong() and 0xFF) shl (8 * k))
        return v
    }

    private fun signed16(v: Long): Int = v.toInt().toShort().toInt()
}
