package com.hlkradar.app.remote

import org.json.JSONObject

enum class Role { NONE, STATION, VIEWER }

/** Remote settings (Phone A = station, Phone B = viewer). */
data class RemoteSettings(
    val role: Role = Role.NONE,
    val deviceName: String = android.os.Build.MODEL ?: "Phone",
    val relay: Int = 0, // 0 free relay (ntfy), 1 Firebase, 2 own server
    val ntfyUrl: String = "https://ntfy.sh",
    val firebaseUrl: String = "",
    val serverUrl: String = "",
    val turnUrl: String = "",
    val turnUser: String = "",
    val turnPass: String = "",
    // station
    val autoAnswer: Boolean = true,
    val allowAlarm: Boolean = true,
    val requirePin: Boolean = false,
    val pin: String = "",
    val autoPhotoRed: Boolean = true,
    val autoVideoRed: Boolean = false,
    val keepOnA: Boolean = true,
    val deleteAfterDays: Int = 30,
    val dedicated: Boolean = false,
    val privacyEnabled: Boolean = false,
    val privacyFrom: Int = 18 * 60,
    val privacyTo: Int = 22 * 60,
    // viewer
    val saveOnB: Boolean = true,
    val alsoSaveOnA: Boolean = true,
    val talkMode: Int = 0, // 0 hold to talk, 1 full call
    val autoFetchPhotos: Boolean = true,
    val stationPin: String = "",
) {
    fun toJson(): JSONObject = JSONObject()
        .put("role", role.name).put("dev", deviceName).put("relay", relay).put("ntfy", ntfyUrl)
        .put("fb", firebaseUrl).put("srv", serverUrl).put("turn", turnUrl).put("tu", turnUser).put("tp", turnPass)
        .put("aa", autoAnswer).put("al", allowAlarm).put("rp", requirePin).put("pin", pin)
        .put("ap", autoPhotoRed).put("av", autoVideoRed).put("ka", keepOnA).put("dd", deleteAfterDays)
        .put("ded", dedicated).put("pe", privacyEnabled).put("pf", privacyFrom).put("pt", privacyTo)
        .put("sb", saveOnB).put("sa", alsoSaveOnA).put("tm", talkMode).put("af", autoFetchPhotos).put("spin", stationPin)

    companion object {
        fun fromJson(o: JSONObject): RemoteSettings {
            val d = RemoteSettings()
            return RemoteSettings(
                role = runCatching { Role.valueOf(o.optString("role", "NONE")) }.getOrDefault(Role.NONE),
                deviceName = o.optString("dev", d.deviceName), relay = o.optInt("relay", 0),
                ntfyUrl = o.optString("ntfy", d.ntfyUrl), firebaseUrl = o.optString("fb", ""), serverUrl = o.optString("srv", ""),
                turnUrl = o.optString("turn", ""), turnUser = o.optString("tu", ""), turnPass = o.optString("tp", ""),
                autoAnswer = o.optBoolean("aa", true), allowAlarm = o.optBoolean("al", true), requirePin = o.optBoolean("rp", false),
                pin = o.optString("pin", ""), autoPhotoRed = o.optBoolean("ap", true), autoVideoRed = o.optBoolean("av", false),
                keepOnA = o.optBoolean("ka", true), deleteAfterDays = o.optInt("dd", 30), dedicated = o.optBoolean("ded", false),
                privacyEnabled = o.optBoolean("pe", false), privacyFrom = o.optInt("pf", 18 * 60), privacyTo = o.optInt("pt", 22 * 60),
                saveOnB = o.optBoolean("sb", true), alsoSaveOnA = o.optBoolean("sa", true), talkMode = o.optInt("tm", 0),
                autoFetchPhotos = o.optBoolean("af", true), stationPin = o.optString("spin", ""),
            )
        }
    }
}

/**
 * One pairing between a station and a viewer. Each viewer has its own key and
 * topic, so unlinking one viewer really cuts it off.
 */
data class Link(
    val id: String,
    val key: String, // base64 AES-256 key
    val peerName: String = "",
    val claimed: Boolean = false,
    val lastSeen: Long = 0L,
    val relay: Int = 0,
    val relayUrl: String = "",
) {
    val topic: String get() = Crypto.topicFor(key)

    fun toJson(): JSONObject = JSONObject().put("id", id).put("key", key).put("peer", peerName)
        .put("claimed", claimed).put("seen", lastSeen).put("relay", relay).put("url", relayUrl)

    companion object {
        fun fromJson(o: JSONObject) = Link(
            o.getString("id"), o.getString("key"), o.optString("peer", ""), o.optBoolean("claimed", false),
            o.optLong("seen", 0L), o.optInt("relay", 0), o.optString("url", ""),
        )
    }
}

/** What Phone B knows about Phone A, from status messages. */
data class StationStatus(
    val name: String = "",
    val received: Long = 0L,
    val battery: Int = -1,
    val charging: Boolean = false,
    val recording: Boolean = false,
    val alarm: Boolean = false,
    val sensors: List<RemoteSensor> = emptyList(),
) {
    val online: Boolean get() = System.currentTimeMillis() - received < 50_000L
}

data class RemoteSensor(
    val id: String,
    val name: String,
    val type: String,
    val zone: String,
    val distanceCm: Int,
    val text: String,
    val online: Boolean,
)

data class MediaItem(
    val name: String,
    val kind: String, // photo or video
    val ts: Long,
    val label: String,
    val size: Long,
    val onThisPhone: Boolean = true,
    val onPhoneA: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().put("name", name).put("kind", kind).put("ts", ts).put("label", label)
        .put("size", size).put("here", onThisPhone).put("a", onPhoneA)

    companion object {
        fun fromJson(o: JSONObject) = MediaItem(
            o.getString("name"), o.optString("kind", "photo"), o.optLong("ts"), o.optString("label", ""),
            o.optLong("size"), o.optBoolean("here", true), o.optBoolean("a", false),
        )
    }
}
