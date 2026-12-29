package com.hlkradar.app.radar

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.hlkradar.app.remote.Link
import com.hlkradar.app.remote.RemoteSettings
import com.hlkradar.app.rules.Rule
import com.hlkradar.app.sensors.SensorInfo
import org.json.JSONArray
import org.json.JSONObject

data class AlertSettings(
    val master: Boolean = true,
    val roseEnabled: Boolean = true,
    val roseMaxM: Float = 3.0f,
    val roseTone: Int = 0, // 0 slow beep, 1 single beep, 2 chime
    val redEnabled: Boolean = true,
    val redMaxM: Float = 0.75f,
    val redTone: Int = 0, // 0 fast beep, 1 continuous, 2 siren
    val volume: Int = 80,
    val vibrate: Boolean = false,
    val movingOnly: Boolean = false,
    val output: Int = 0, // 0 auto, 1 phone speaker, 2 headphones
    val fallbackToSpeaker: Boolean = true,
) {
    fun toJson(): JSONObject = JSONObject().put("m", master).put("re", roseEnabled).put("rm", roseMaxM.toDouble())
        .put("rt", roseTone).put("de", redEnabled).put("dm", redMaxM.toDouble()).put("dt", redTone).put("v", volume)
        .put("vib", vibrate).put("mo", movingOnly).put("out", output).put("fb", fallbackToSpeaker)

    companion object {
        fun fromJson(o: JSONObject) = AlertSettings(
            o.optBoolean("m", true), o.optBoolean("re", true), o.optDouble("rm", 3.0).toFloat(), o.optInt("rt", 0),
            o.optBoolean("de", true), o.optDouble("dm", 0.75).toFloat(), o.optInt("dt", 0), o.optInt("v", 80),
            o.optBoolean("vib", false), o.optBoolean("mo", false), o.optInt("out", 0), o.optBoolean("fb", true),
        )
    }
}

data class RecordSettings(
    val enabled: Boolean = false,
    val mode: Int = 0, // 0 always (24 h), 1 daily schedule, 2 timer
    val startMin: Int = 22 * 60,
    val endMin: Int = 6 * 60,
    val timerEnd: Long = 0L,
    val retentionDays: Int = 30,
    /** HLK radar energy is saved 24/7 for a year, separate from the detection schedule. */
    val energyAlways: Boolean = true,
)

data class GraphColors(
    val red: Int = 0xFFDC2626.toInt(),
    val rose: Int = 0xFFDB2777.toInt(),
    val far: Int = 0xFF71717A.toInt(),
)

data class MotionSettings(
    val areaL: Float = 0.1f, val areaT: Float = 0.1f, val areaR: Float = 0.9f, val areaB: Float = 0.9f,
    val redL: Float = 0.35f, val redT: Float = 0.45f, val redR: Float = 0.65f, val redB: Float = 0.9f,
    val sensitivity: Int = 55,
    val ignoreSmall: Boolean = true,
    val frontCamera: Boolean = false,
)

/** Settings in normal prefs; passwords and pairing keys in encrypted prefs. */
class Store(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("hlk_radar", Context.MODE_PRIVATE)

    private val secure: SharedPreferences = try {
        val key = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context, "hlk_radar_secure", key,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (e: Exception) {
        context.getSharedPreferences("hlk_radar_secure_fallback", Context.MODE_PRIVATE)
    }

    // ----- sensors -----

    fun loadSensors(): List<SensorInfo> {
        val arr = runCatching { JSONArray(prefs.getString("sensors", "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { runCatching { SensorInfo.fromJson(arr.getJSONObject(it)) }.getOrNull() }
    }

    fun saveSensors(list: List<SensorInfo>) {
        prefs.edit().putString("sensors", JSONArray(list.map { it.toJson() }).toString()).apply()
    }

    // ----- alerts: one shared set, plus optional per-radar sets -----

    fun loadAlerts(key: String): AlertSettings? =
        prefs.getString("alerts_$key", null)?.let { runCatching { AlertSettings.fromJson(JSONObject(it)) }.getOrNull() }

    fun saveAlerts(key: String, a: AlertSettings?) {
        if (a == null) prefs.edit().remove("alerts_$key").apply()
        else prefs.edit().putString("alerts_$key", a.toJson().toString()).apply()
    }

    // ----- rules -----

    fun loadRules(): List<Rule> {
        val arr = runCatching { JSONArray(prefs.getString("rules", "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { runCatching { Rule.fromJson(arr.getJSONObject(it)) }.getOrNull() }
    }

    fun saveRules(list: List<Rule>) {
        prefs.edit().putString("rules", JSONArray(list.map { it.toJson() }).toString()).apply()
    }

    // ----- remote -----

    fun loadRemote(): RemoteSettings =
        secure.getString("remote", null)?.let { runCatching { RemoteSettings.fromJson(JSONObject(it)) }.getOrNull() } ?: RemoteSettings()

    fun saveRemote(r: RemoteSettings) {
        secure.edit().putString("remote", r.toJson().toString()).apply()
    }

    fun loadLinks(): List<Link> {
        val arr = runCatching { JSONArray(secure.getString("links", "[]")) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull { runCatching { Link.fromJson(arr.getJSONObject(it)) }.getOrNull() }
    }

    fun saveLinks(list: List<Link>) {
        secure.edit().putString("links", JSONArray(list.map { it.toJson() }).toString()).apply()
    }

    var deviceId: String
        get() = prefs.getString("device_id", null) ?: java.util.UUID.randomUUID().toString().replace("-", "").take(16).also { deviceId = it }
        set(v) = prefs.edit().putString("device_id", v).apply()

    // ----- recording & graph -----

    fun loadRecord(): RecordSettings = RecordSettings(
        enabled = prefs.getBoolean("r_enabled", false),
        mode = prefs.getInt("r_mode", 0),
        startMin = prefs.getInt("r_start", 22 * 60),
        endMin = prefs.getInt("r_end", 6 * 60),
        timerEnd = prefs.getLong("r_timer_end", 0L),
        retentionDays = prefs.getInt("r_keep_days", 30),
        energyAlways = prefs.getBoolean("r_energy_always", true),
    )

    fun saveRecord(r: RecordSettings) {
        prefs.edit().putBoolean("r_enabled", r.enabled).putInt("r_mode", r.mode).putInt("r_start", r.startMin)
            .putInt("r_end", r.endMin).putLong("r_timer_end", r.timerEnd).putInt("r_keep_days", r.retentionDays)
            .putBoolean("r_energy_always", r.energyAlways).apply()
    }

    fun loadColors(): GraphColors {
        val d = GraphColors()
        return GraphColors(prefs.getInt("g_red", d.red), prefs.getInt("g_rose", d.rose), prefs.getInt("g_far", d.far))
    }

    fun saveColors(c: GraphColors) {
        prefs.edit().putInt("g_red", c.red).putInt("g_rose", c.rose).putInt("g_far", c.far).apply()
    }

    fun loadMotion(): MotionSettings {
        val s = prefs.getString("motion", null) ?: return MotionSettings()
        return runCatching {
            val o = JSONObject(s)
            fun f(k: String, d: Float) = o.optDouble(k, d.toDouble()).toFloat()
            val d = MotionSettings()
            MotionSettings(
                f("al", d.areaL), f("at", d.areaT), f("ar", d.areaR), f("ab", d.areaB),
                f("rl", d.redL), f("rt", d.redT), f("rr", d.redR), f("rb", d.redB),
                o.optInt("sens", 55), o.optBoolean("small", true), o.optBoolean("front", false),
            )
        }.getOrDefault(MotionSettings())
    }

    fun saveMotion(m: MotionSettings) {
        val o = JSONObject().put("al", m.areaL.toDouble()).put("at", m.areaT.toDouble()).put("ar", m.areaR.toDouble())
            .put("ab", m.areaB.toDouble()).put("rl", m.redL.toDouble()).put("rt", m.redT.toDouble())
            .put("rr", m.redR.toDouble()).put("rb", m.redB.toDouble()).put("sens", m.sensitivity)
            .put("small", m.ignoreSmall).put("front", m.frontCamera)
        prefs.edit().putString("motion", o.toString()).apply()
    }

    // ----- radar extras -----

    var rememberPassword: Boolean
        get() = prefs.getBoolean("remember_pw", true)
        set(v) = prefs.edit().putBoolean("remember_pw", v).apply()

    fun password(address: String): String? = secure.getString("pw_$address", null)

    fun setPassword(address: String, pw: String?) {
        if (pw == null) secure.edit().remove("pw_$address").apply()
        else secure.edit().putString("pw_$address", pw).apply()
    }

    fun bluetoothOff(address: String) = prefs.getBoolean("btoff_$address", false)
    fun setBluetoothOff(address: String, off: Boolean) = prefs.edit().putBoolean("btoff_$address", off).apply()

    var onboarded: Boolean
        get() = prefs.getBoolean("onboarded", false)
        set(v) = prefs.edit().putBoolean("onboarded", v).apply()
}
