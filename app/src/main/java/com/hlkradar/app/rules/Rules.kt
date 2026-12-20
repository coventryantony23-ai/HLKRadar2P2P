package com.hlkradar.app.rules

import com.hlkradar.app.sensors.SensorInfo
import com.hlkradar.app.sensors.SensorState
import com.hlkradar.app.sensors.SensorType
import com.hlkradar.app.sensors.Zone
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/** "When <sensor> is <state> [for N s]" */
data class Condition(
    val sensorId: String,
    val state: String, // red, rose, target, active, temp_above, temp_below, hum_above, hum_below
    val value: Float = 0f,
    val forSeconds: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject().put("s", sensorId).put("st", state).put("v", value.toDouble()).put("for", forSeconds)

    companion object {
        fun fromJson(o: JSONObject) = Condition(o.getString("s"), o.getString("st"), o.optDouble("v", 0.0).toFloat(), o.optInt("for", 0))
    }
}

enum class RuleAction(val label: String) { BEEP("Beep"), ALARM("Alarm"), PHOTO("Photo"), VIDEO("Video"), ALERT("Alert Phone B") }

data class Rule(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val first: Condition,
    val second: Condition? = null,
    val withinSeconds: Int = 30,
    val timeEnabled: Boolean = false,
    val fromMin: Int = 22 * 60,
    val toMin: Int = 6 * 60,
    val actions: Set<RuleAction> = setOf(RuleAction.ALERT),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("on", enabled).put("c1", first.toJson())
        .put("c2", second?.toJson() ?: JSONObject.NULL).put("within", withinSeconds)
        .put("time", timeEnabled).put("from", fromMin).put("to", toMin)
        .put("act", JSONArray(actions.map { it.name }))

    companion object {
        fun fromJson(o: JSONObject): Rule {
            val acts = o.optJSONArray("act")
            val set = mutableSetOf<RuleAction>()
            if (acts != null) for (i in 0 until acts.length()) runCatching { set.add(RuleAction.valueOf(acts.getString(i))) }
            val c2 = o.optJSONObject("c2")
            return Rule(
                id = o.getString("id"), name = o.optString("name", "Rule"), enabled = o.optBoolean("on", true),
                first = Condition.fromJson(o.getJSONObject("c1")), second = c2?.let { Condition.fromJson(it) },
                withinSeconds = o.optInt("within", 30), timeEnabled = o.optBoolean("time", false),
                fromMin = o.optInt("from", 22 * 60), toMin = o.optInt("to", 6 * 60), actions = set,
            )
        }
    }
}

/** States a condition can test, per sensor type: (code, label). */
fun statesFor(type: SensorType): List<Pair<String, String>> = when (type) {
    SensorType.RADAR -> listOf("red" to "is very near (red)", "rose" to "is in range (rose) or nearer", "target" to "sees anyone")
    SensorType.DOOR -> listOf("active" to "opens")
    SensorType.MOTION -> listOf("active" to "detects motion")
    SensorType.CAMERA -> listOf("red" to "sees motion in the red box", "active" to "sees any motion")
    SensorType.CLIMATE, SensorType.BTHOME -> listOf(
        "temp_above" to "temperature above", "temp_below" to "temperature below",
        "hum_above" to "humidity above", "hum_below" to "humidity below", "active" to "is triggered",
    )
}

fun describe(c: Condition, sensors: List<SensorInfo>): String {
    val s = sensors.find { it.id == c.sensorId }
    val label = s?.let { statesFor(it.type).find { p -> p.first == c.state }?.second } ?: c.state
    val num = if (c.state.startsWith("temp")) " %.1f °C".format(c.value) else if (c.state.startsWith("hum")) " %.0f%%".format(c.value) else ""
    val dur = if (c.forSeconds > 0) " for ${c.forSeconds} s" else ""
    return "${s?.name ?: "Removed sensor"} $label$num$dur"
}

/**
 * Evaluates rules once a second. A rule fires when it becomes true,
 * then waits at least a minute before it can fire again.
 */
class RuleEngine {
    private val trueSince = HashMap<String, Long>() // condition key -> since
    private val lastTrue = HashMap<String, Long>()
    private val wasTrue = HashMap<String, Boolean>()
    private val lastFired = HashMap<String, Long>()

    private fun key(c: Condition) = "${c.sensorId}|${c.state}|${c.value}"

    private fun raw(c: Condition, s: SensorState?): Boolean {
        if (s == null || !s.online) return false
        return when (c.state) {
            "red" -> s.zone == Zone.RED
            "rose" -> s.zone == Zone.RED || s.zone == Zone.ROSE
            "target", "active" -> s.active
            "temp_above" -> (s.temperature ?: return false) > c.value
            "temp_below" -> (s.temperature ?: return false) < c.value
            "hum_above" -> (s.humidity ?: return false) > c.value
            "hum_below" -> (s.humidity ?: return false) < c.value
            else -> false
        }
    }

    /** Returns the rules that fire now. */
    fun evaluate(rules: List<Rule>, states: Map<String, SensorState>, now: Long): List<Rule> {
        val conds = rules.flatMap { listOfNotNull(it.first, it.second) }.distinctBy { key(it) }
        conds.forEach { c ->
            val k = key(c)
            if (raw(c, states[c.sensorId])) {
                trueSince.putIfAbsent(k, now)
                lastTrue[k] = now
            } else {
                trueSince.remove(k)
            }
        }
        val fired = ArrayList<Rule>()
        rules.forEach { r ->
            val c1 = r.first
            val since = trueSince[key(c1)]
            var ok = since != null && now - since >= c1.forSeconds * 1000L
            if (ok && r.second != null) {
                val t2 = lastTrue[key(r.second)]
                ok = t2 != null && now - t2 <= r.withinSeconds * 1000L
            }
            if (ok && r.timeEnabled) ok = inWindow(now, r.fromMin, r.toMin)
            val prev = wasTrue[r.id] ?: false
            wasTrue[r.id] = ok
            if (r.enabled && ok && !prev && now - (lastFired[r.id] ?: 0L) > 60_000L) {
                lastFired[r.id] = now
                fired.add(r)
            }
        }
        return fired
    }

    companion object {
        fun inWindow(now: Long, from: Int, to: Int): Boolean {
            val cal = Calendar.getInstance().apply { timeInMillis = now }
            val m = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
            return when {
                from == to -> true
                from < to -> m in from until to
                else -> m >= from || m < to
            }
        }
    }
}
