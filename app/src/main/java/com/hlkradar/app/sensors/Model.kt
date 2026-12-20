package com.hlkradar.app.sensors

import org.json.JSONObject

enum class Zone { NONE, FAR, ROSE, RED }

enum class SensorType(val label: String, val hint: String) {
    RADAR("HLK radar", "LD2410C · distance zones"),
    MOTION("Motion (PIR)", "Movement yes / no"),
    DOOR("Door / window", "Open / closed contact"),
    CLIMATE("Temperature", "Temp & humidity"),
    CAMERA("Camera motion", "This phone's camera"),
    BTHOME("Other Bluetooth", "Any BTHome device"),
}

/** A sensor the user added. */
data class SensorInfo(
    val id: String,
    val type: SensorType,
    val name: String,
    val room: String = "",
    val address: String? = null, // Bluetooth address (radar, BTHome)
    val treatAs: Int = 2, // non-radar sensors when triggered: 0 info only, 1 rose, 2 red
    val beep: Boolean = true,
    val record: Boolean = true,
    val sendToRemote: Boolean = true,
    val photoOnTrigger: Boolean = false,
) {
    val isBluetoothConnection get() = type == SensorType.RADAR
    val usesBtHome get() = type == SensorType.MOTION || type == SensorType.DOOR || type == SensorType.CLIMATE || type == SensorType.BTHOME

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("type", type.name).put("name", name).put("room", room)
        .put("address", address ?: "").put("treatAs", treatAs).put("beep", beep).put("record", record)
        .put("send", sendToRemote).put("photo", photoOnTrigger)

    companion object {
        fun fromJson(o: JSONObject) = SensorInfo(
            id = o.getString("id"),
            type = runCatching { SensorType.valueOf(o.getString("type")) }.getOrDefault(SensorType.BTHOME),
            name = o.optString("name", "Sensor"),
            room = o.optString("room", ""),
            address = o.optString("address", "").ifBlank { null },
            treatAs = o.optInt("treatAs", 2),
            beep = o.optBoolean("beep", true),
            record = o.optBoolean("record", true),
            sendToRemote = o.optBoolean("send", true),
            photoOnTrigger = o.optBoolean("photo", false),
        )
    }
}

/** Live state of one sensor. */
data class SensorState(
    val online: Boolean = false,
    val zone: Zone = Zone.NONE,
    val active: Boolean = false, // target / open / motion
    val distanceCm: Int? = null,
    val text: String = "",
    val battery: Int? = null,
    val temperature: Float? = null,
    val humidity: Float? = null,
    val updated: Long = 0L,
    val activeSince: Long = 0L,
)

fun zoneLabel(z: Zone) = when (z) {
    Zone.RED -> "VERY NEAR"
    Zone.ROSE -> "IN RANGE"
    Zone.FAR -> "FAR"
    Zone.NONE -> "NO TARGET"
}
