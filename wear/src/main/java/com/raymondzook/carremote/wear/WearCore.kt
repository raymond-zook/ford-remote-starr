package com.raymondzook.carremote.wear

import android.content.Context
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Watch-side model. State/capabilities are synced from the phone over
 * the Wearable Data Layer (/carremote/state); commands go back as
 * /carremote/command messages and the phone executes them (tokens
 * never leave the phone).
 */
data class WearVehicle(
    val vin: String,
    val label: String,
    val detail: String,
    val canStart: Boolean,
    val canLock: Boolean,
    val ignition: String?,
    val remoteStart: Boolean?,
    val shutoffAt: Long?,
    val shutoffEstimated: Boolean,
    val lockState: String?,
    val fuelPct: Double?,
    val rangeMi: Double?,
    val fetchedAt: Long,
    val lastResult: String?
) {
    val running: Boolean
        get() = ignition == "ON" || ignition == "START" || remoteStartActive ||
            remoteStart == true
    val remoteStartActive: Boolean
        get() = shutoffAt != null && shutoffAt > System.currentTimeMillis() &&
            remoteStart != false
    /** Ignition on with no remote-start session (v3.7, mirrors phone). */
    val manuallyStarted: Boolean
        get() = (ignition == "ON" || ignition == "START") &&
            remoteStart != true && !remoteStartActive
    fun shutoffRemainingMs(): Long =
        if (shutoffAt == null) 0 else maxOf(0, shutoffAt - System.currentTimeMillis())
}

object WearStore {
    private const val PREFS = "wearcache"

    fun save(ctx: Context, json: String) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString("state_json", json).apply()
    }

    fun raw(ctx: Context): String? =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("state_json", null)

    fun signedIn(ctx: Context): Boolean = try {
        raw(ctx)?.let { JSONObject(it).optBoolean("signedIn") } ?: false
    } catch (e: Exception) { false }

    /** v3.7 setting synced from phone; default ON like the phone. */
    fun hideManualStopExtend(ctx: Context): Boolean = try {
        raw(ctx)?.let { JSONObject(it).optBoolean("hideManualStopExtend", true) } ?: true
    } catch (e: Exception) { true }

    fun hideStopExtend(ctx: Context, v: WearVehicle?): Boolean =
        hideManualStopExtend(ctx) && v?.manuallyStarted == true

    fun vehicles(ctx: Context): List<WearVehicle> {
        val raw = raw(ctx) ?: return emptyList()
        return try {
            val arr = JSONObject(raw).optJSONArray("vehicles") ?: return emptyList()
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val st = o.optJSONObject("state")
                fun d(k: String): Double? =
                    if (st != null && st.has(k)) st.optDouble(k).takeIf { !it.isNaN() } else null
                WearVehicle(
                    vin = o.optString("vin"),
                    label = o.optString("label"),
                    detail = o.optString("detail"),
                    canStart = o.optBoolean("canStart"),
                    canLock = o.optBoolean("canLock"),
                    ignition = st?.optString("ignition")?.ifBlank { null },
                    remoteStart = if (st != null && st.has("remoteStart"))
                        st.optBoolean("remoteStart") else null,
                    shutoffAt = if (st != null && st.has("shutoffAt"))
                        st.optLong("shutoffAt").takeIf { it > 0 } else null,
                    shutoffEstimated = st?.optBoolean("shutoffEstimated") ?: false,
                    lockState = st?.optString("lockState")?.ifBlank { null },
                    fuelPct = d("fuelPct"),
                    rangeMi = d("rangeMi"),
                    fetchedAt = st?.optLong("fetchedAt") ?: 0,
                    lastResult = o.optString("lastResult").ifBlank { null }
                )
            }.filter { it.vin.isNotBlank() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun defaultStartVehicle(ctx: Context): WearVehicle? =
        vehicles(ctx).firstOrNull { it.canStart }

    /** Ford server image synced from the phone (Data Layer Asset). */
    fun vehicleImageFile(ctx: Context, vin: String): java.io.File =
        java.io.File(ctx.filesDir, "vehicle_${vin.takeLast(6)}.png")

    fun vehicleBitmap(ctx: Context, vin: String): android.graphics.Bitmap? = try {
        val f = vehicleImageFile(ctx, vin)
        if (f.exists() && f.length() > 0)
            android.graphics.BitmapFactory.decodeFile(f.absolutePath) else null
    } catch (e: Exception) { null }
}

object WearRelay {
    const val PATH_COMMAND = "/carremote/command"
    const val PATH_RESULT = "/carremote/result"
    const val PATH_STATE = "/carremote/state"
    const val PATH_SYNC = "/carremote/sync"

    /** Send to the first connected phone node; callback gets error text or null. */
    fun send(ctx: Context, path: String, payload: String, onError: (String) -> Unit) {
        Wearable.getNodeClient(ctx).connectedNodes
            .addOnSuccessListener { nodes ->
                val node = nodes.firstOrNull()
                if (node == null) {
                    onError("Phone not reachable. Keep the phone nearby with Bluetooth on.")
                    return@addOnSuccessListener
                }
                Wearable.getMessageClient(ctx)
                    .sendMessage(node.id, path, payload.toByteArray(Charsets.UTF_8))
                    .addOnFailureListener {
                        onError("Could not reach phone: ${it.message ?: "send failed"}")
                    }
            }
            .addOnFailureListener {
                onError("Phone not reachable: ${it.message ?: "no connected node"}")
            }
    }

    fun sendCommand(ctx: Context, vin: String, command: String, onError: (String) -> Unit) {
        val payload = JSONObject().put("vin", vin).put("command", command).toString()
        send(ctx, PATH_COMMAND, payload, onError)
    }

    fun requestSync(ctx: Context) {
        send(ctx, PATH_SYNC, "{}", onError = { /* cache still shown */ })
    }
}

/**
 * Short vibration feedback for watch command taps/results (v4.0).
 * Respects the system haptic-feedback setting; needs VIBRATE only.
 * Tap = one short tick, success = two short ticks, failure = one
 * longer buzz, so the result is feelable without looking.
 */
object WearHaptics {
    private fun enabled(ctx: Context): Boolean = try {
        android.provider.Settings.System.getInt(
            ctx.contentResolver,
            android.provider.Settings.System.HAPTIC_FEEDBACK_ENABLED, 1
        ) != 0
    } catch (e: Exception) { true }

    private fun buzz(ctx: Context, pattern: LongArray) {
        if (!enabled(ctx)) return
        try {
            val vibrator = if (android.os.Build.VERSION.SDK_INT >= 31) {
                (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE)
                    as? android.os.VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                ctx.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
            } ?: return
            if (!vibrator.hasVibrator()) return
            vibrator.vibrate(
                android.os.VibrationEffect.createWaveform(pattern, -1)
            )
        } catch (e: Exception) { /* haptics are best-effort */ }
    }

    fun tap(ctx: Context) = buzz(ctx, longArrayOf(0, 30))
    fun success(ctx: Context) = buzz(ctx, longArrayOf(0, 35, 70, 35))
    fun failure(ctx: Context) = buzz(ctx, longArrayOf(0, 140))
}

object WFmt {
    fun countdown(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(total / 60, total % 60)
    }
    fun clock(epochMs: Long): String =
        SimpleDateFormat("h:mm a", Locale.US).format(Date(epochMs))
    fun age(fetchedAt: Long): String {
        if (fetchedAt <= 0) return "never updated"
        val s = (System.currentTimeMillis() - fetchedAt) / 1000
        return when {
            s < 45 -> "updated just now"
            s < 3600 -> "updated ${s / 60}m ago"
            s < 86400 -> "updated ${s / 3600}h ago"
            else -> "updated ${s / 86400}d ago"
        }
    }
}
