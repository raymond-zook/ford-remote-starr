package com.raymondzook.carremote

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

/**
 * Parsed vehicle state from the Autonomic telemetry snapshot.
 * Field names/units verified against marq24/ha-fordpass (Dec 24, 2026):
 * metrics are {"value":..., "updateTime":...} or arrays with
 * vehicleDoor/vehicleWheel. Distances km, tire pressure kPa, temps °C —
 * converted here to mi/psi/°F for display. Missing = null = shown as "—".
 * remoteStartCountdownTimer.value is seconds remaining (ha-fordpass
 * computes expiry as metric updateTime + value; so do we).
 */
data class CarState(
    val vin: String,
    val fetchedAt: Long,
    val ignition: String? = null,          // ON / OFF / START / ...
    val shutoffAt: Long? = null,           // epoch ms, from countdown timer
    val shutoffEstimated: Boolean = false, // true if estimated locally
    val lockState: String? = null,         // LOCKED / UNLOCKED / PARTLY
    val doorsAjar: List<String> = emptyList(),
    val hoodAjar: Boolean? = null,
    val windowsOpen: Int? = null,
    val fuelPct: Double? = null,
    val rangeMi: Double? = null,
    val odoMi: Double? = null,
    val battVolts: Double? = null,
    val battPct: Double? = null,
    val tiresPsi: Map<String, Double> = emptyMap(), // FL FR RL RR
    val ambientF: Double? = null,
    val oilPct: Double? = null,
    val alarm: String? = null,
    val parkingBrake: String? = null
) {
    val running: Boolean get() = ignition == "ON" || ignition == "START" || remoteStartActive
    val remoteStartActive: Boolean
        get() = shutoffAt != null && shutoffAt > System.currentTimeMillis()
    fun shutoffRemainingMs(now: Long = System.currentTimeMillis()): Long =
        if (shutoffAt == null) 0 else maxOf(0, shutoffAt - now)

    fun toJson(): JSONObject = JSONObject().apply {
        put("vin", vin); put("fetchedAt", fetchedAt)
        ignition?.let { put("ignition", it) }
        shutoffAt?.let { put("shutoffAt", it) }
        put("shutoffEstimated", shutoffEstimated)
        lockState?.let { put("lockState", it) }
        put("doorsAjar", JSONArray(doorsAjar))
        hoodAjar?.let { put("hoodAjar", it) }
        windowsOpen?.let { put("windowsOpen", it) }
        fuelPct?.let { put("fuelPct", it) }
        rangeMi?.let { put("rangeMi", it) }
        odoMi?.let { put("odoMi", it) }
        battVolts?.let { put("battVolts", it) }
        battPct?.let { put("battPct", it) }
        put("tiresPsi", JSONObject(tiresPsi as Map<*, *>))
        ambientF?.let { put("ambientF", it) }
        oilPct?.let { put("oilPct", it) }
        alarm?.let { put("alarm", it) }
        parkingBrake?.let { put("parkingBrake", it) }
    }

    companion object {
        fun fromJson(o: JSONObject): CarState {
            fun d(k: String): Double? = if (o.has(k) && !o.isNull(k)) o.optDouble(k).takeIf { !it.isNaN() } else null
            val tires = mutableMapOf<String, Double>()
            o.optJSONObject("tiresPsi")?.let { t ->
                val ks = t.keys(); while (ks.hasNext()) { val k = ks.next(); tires[k] = t.optDouble(k) }
            }
            val doors = mutableListOf<String>()
            o.optJSONArray("doorsAjar")?.let { a -> for (i in 0 until a.length()) doors.add(a.optString(i)) }
            return CarState(
                vin = o.optString("vin"),
                fetchedAt = o.optLong("fetchedAt"),
                ignition = o.optString("ignition").ifBlank { null },
                shutoffAt = if (o.has("shutoffAt")) o.optLong("shutoffAt").takeIf { it > 0 } else null,
                shutoffEstimated = o.optBoolean("shutoffEstimated"),
                lockState = o.optString("lockState").ifBlank { null },
                doorsAjar = doors,
                hoodAjar = if (o.has("hoodAjar")) o.optBoolean("hoodAjar") else null,
                windowsOpen = if (o.has("windowsOpen")) o.optInt("windowsOpen") else null,
                fuelPct = d("fuelPct"), rangeMi = d("rangeMi"), odoMi = d("odoMi"),
                battVolts = d("battVolts"), battPct = d("battPct"),
                tiresPsi = tires, ambientF = d("ambientF"), oilPct = d("oilPct"),
                alarm = o.optString("alarm").ifBlank { null },
                parkingBrake = o.optString("parkingBrake").ifBlank { null }
            )
        }

        /** Parse a telemetry :query snapshot body. Never throws. */
        fun parse(vin: String, body: String, fetchedAt: Long = System.currentTimeMillis()): CarState? {
            return try {
                val root = JSONObject(body)
                val metrics = root.optJSONObject("metrics") ?: root
                val custom = root.optJSONObject("customMetrics")
                fun metric(name: String): Any? =
                    metrics.opt(name) ?: custom?.opt(name) ?: root.opt(name)
                fun valueOf(name: String): Any? {
                    val m = metric(name) ?: return null
                    return if (m is JSONObject && m.has("value")) m.opt("value") else m
                }
                fun num(name: String): Double? = when (val v = valueOf(name)) {
                    is Number -> v.toDouble()
                    is String -> v.toDoubleOrNull()
                    is JSONObject -> v.optDouble("value").takeIf { !it.isNaN() }
                    else -> null
                }
                fun str(name: String): String? = when (val v = valueOf(name)) {
                    is String -> v.uppercase().ifBlank { null }
                    else -> null
                }
                fun arr(name: String): List<JSONObject> {
                    val m = metric(name) ?: return emptyList()
                    return when (m) {
                        is JSONArray -> (0 until m.length()).mapNotNull { m.optJSONObject(it) }
                        is JSONObject -> listOf(m)
                        else -> emptyList()
                    }
                }
                fun entryVal(e: JSONObject): String = e.optString("value").uppercase()

                // Lock: ALL_DOORS entry wins; else aggregate known doors.
                var lock: String? = null
                val lockEntries = arr("doorLockStatus")
                val allDoors = lockEntries.firstOrNull {
                    it.optString("vehicleDoor").uppercase() == "ALL_DOORS"
                }
                if (allDoors != null) {
                    lock = when (entryVal(allDoors)) {
                        "LOCKED", "DOUBLE_LOCKED" -> "LOCKED"
                        "UNLOCKED" -> "UNLOCKED"
                        else -> null
                    }
                } else if (lockEntries.isNotEmpty()) {
                    val vals = lockEntries.map { entryVal(it) }
                        .filter { it in listOf("LOCKED", "DOUBLE_LOCKED", "UNLOCKED") }
                    if (vals.isNotEmpty()) {
                        val locked = vals.count { it != "UNLOCKED" }
                        lock = when {
                            locked == vals.size -> "LOCKED"
                            locked == 0 -> "UNLOCKED"
                            else -> "PARTLY"
                        }
                    }
                }

                val doorsAjar = arr("doorStatus")
                    .filter { entryVal(it) in listOf("AJAR", "OPEN") }
                    .map { prettyDoor(it.optString("vehicleDoor")) }
                    .filter { it.isNotBlank() }
                val hood = str("hoodStatus")?.let { it in listOf("AJAR", "OPEN") }

                var windowsOpen: Int? = null
                val winEntries = arr("windowStatus")
                if (winEntries.isNotEmpty()) {
                    windowsOpen = winEntries.count { e ->
                        val v = e.opt("value")
                        when (v) {
                            is JSONObject -> {
                                val dr = v.optJSONObject("doubleRange")
                                (dr?.optDouble("upperBound", 0.0) ?: 0.0) > 0.0
                            }
                            is Number -> v.toDouble() > 0
                            is String -> v.uppercase() in listOf("OPEN", "AJAR")
                            else -> false
                        }
                    }
                }

                // 12V battery: prefer primary_battery entry if array.
                var battV = num("batteryVoltage")
                if (battV == null) {
                    val entries = arr("batteryVoltage")
                    val primary = entries.firstOrNull {
                        it.optString("vehicleBattery").contains("primary", true)
                    } ?: entries.firstOrNull()
                    battV = primary?.optDouble("value")?.takeIf { !it.isNaN() }
                }

                val tires = mutableMapOf<String, Double>()
                for (e in arr("tirePressure")) {
                    val wheel = when (e.optString("vehicleWheel").uppercase()) {
                        "FRONT_LEFT", "LEFT_FRONT", "FL" -> "FL"
                        "FRONT_RIGHT", "RIGHT_FRONT", "FR" -> "FR"
                        "REAR_LEFT", "LEFT_REAR", "RL" -> "RL"
                        "REAR_RIGHT", "RIGHT_REAR", "RR" -> "RR"
                        else -> null
                    } ?: continue
                    val kpa = e.optDouble("value").takeIf { !it.isNaN() } ?: continue
                    tires[wheel] = kpa * 0.1450377
                }

                // Remote-start shutoff: countdown seconds + metric updateTime.
                // v3.1 validation — a stale countdown must never become a
                // fresh timer (Raymond: live notification said 8 min with
                // a 15-min setting; that was a previous run's leftover
                // 480s resurrected by the old "if past, now+countdown"
                // fallback):
                //  - ignition not ON/START => countdown is leftover, ignore
                //  - countdown sane range only (max ~30 min with extend)
                //  - remaining = countdown minus snapshot age; if the
                //    metric is old and already expired, discard, don't
                //    resurrect. Future updateTime clamps to fetch time.
                var shutoff: Long? = null
                val countdown = num("remoteStartCountdownTimer")
                val ignitionNow = str("ignitionStatus")
                if (countdown != null && countdown > 0 && countdown <= 1860 &&
                    (ignitionNow == "ON" || ignitionNow == "START")
                ) {
                    val mObj = metric("remoteStartCountdownTimer") as? JSONObject
                    var base = parseIso(mObj?.optString("updateTime")) ?: fetchedAt
                    if (base > fetchedAt + 60_000) base = fetchedAt
                    val candidate = base + (countdown * 1000).toLong()
                    if (candidate > fetchedAt) shutoff = candidate
                }

                CarState(
                    vin = vin, fetchedAt = fetchedAt,
                    ignition = str("ignitionStatus"),
                    shutoffAt = shutoff,
                    lockState = lock,
                    doorsAjar = doorsAjar,
                    hoodAjar = hood,
                    windowsOpen = windowsOpen,
                    fuelPct = num("fuelLevel"),
                    rangeMi = num("fuelRange")?.times(0.621371),
                    odoMi = num("odometer")?.times(0.621371),
                    battVolts = battV,
                    battPct = num("batteryStateOfCharge"),
                    tiresPsi = tires,
                    ambientF = num("ambientTemp")?.let { it * 9 / 5 + 32 },
                    oilPct = num("oilLife") ?: num("oilLifeRemaining"),
                    alarm = str("alarmStatus"),
                    parkingBrake = str("parkingBrakeStatus")
                )
            } catch (e: Exception) {
                null
            }
        }

        private fun prettyDoor(raw: String): String = when (raw.uppercase()) {
            "FRONT_LEFT", "DRIVER_FRONT" -> "driver door"
            "FRONT_RIGHT", "PASSENGER_FRONT" -> "passenger door"
            "REAR_LEFT" -> "rear-left door"
            "REAR_RIGHT" -> "rear-right door"
            "TAILGATE", "TRUNK", "LIFTGATE" -> "tailgate/trunk"
            "ALL_DOORS" -> ""
            else -> raw.lowercase().replace('_', ' ')
        }

        fun parseIso(s: String?): Long? {
            if (s.isNullOrBlank()) return null
            val patterns = listOf(
                "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX",
                "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'"
            )
            for (p in patterns) {
                try {
                    val f = SimpleDateFormat(p, Locale.US)
                    if (p.endsWith("'Z'")) f.timeZone = TimeZone.getTimeZone("UTC")
                    return f.parse(s)?.time
                } catch (e: Exception) { /* try next */ }
            }
            return null
        }
    }
}

object Fmt {
    fun age(fetchedAt: Long, now: Long = System.currentTimeMillis()): String {
        if (fetchedAt <= 0) return "never updated"
        val s = (now - fetchedAt) / 1000
        return when {
            s < 45 -> "updated just now"
            s < 3600 -> "updated ${s / 60}m ago"
            s < 86400 -> "updated ${s / 3600}h ago"
            else -> "updated ${s / 86400}d ago"
        }
    }
    fun countdown(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val m = total / 60; val s = total % 60
        return "%d:%02d".format(m, s)
    }
    fun clock(epochMs: Long): String =
        SimpleDateFormat("h:mm a", Locale.US).format(Date(epochMs))
    fun num(v: Double?, digits: Int = 0): String =
        if (v == null) "—" else if (digits == 0) v.roundToInt().toString()
        else "%.${digits}f".format(v)
    fun grouped(v: Double?): String =
        if (v == null) "—" else "%,d".format(v.roundToInt())
}
