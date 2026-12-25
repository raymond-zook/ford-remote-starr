package com.raymondzook.carremote

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class Vehicle(
    val vin: String,
    var label: String,
    val detail: String,
    val remoteStartCap: String,
    val remoteLockCap: String,
    val authStatus: String,
    // Ford garage payload (pyfordpass GarageVehicle/VehicleProfile):
    // top-level "color" (marketing colour name), profile.paintDescription,
    // profile.vehicleImage (URL of Ford's marketing image for this car).
    val colorName: String = "",
    val paintDescription: String = "",
    val imageUrl: String = ""
) {
    val canRemoteStart: Boolean get() = remoteStartCap.equals("Display", true) || remoteStartCap.equals("true", true)
    val canRemoteLock: Boolean get() = remoteLockCap.equals("Display", true) || remoteLockCap.equals("true", true)
}

object Store {
    private const val PREFS = "carremote"
    private const val KEY_ALIAS = "carremote_tokens"
    fun prefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(ct, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String?): String? {
        if (stored.isNullOrEmpty()) return null
        return try {
            val parts = stored.split(":", limit = 2)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE, key(),
                GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP))
            )
            String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }

    var cat: String?
        get() = null
        set(@Suppress("UNUSED_PARAMETER") v) {}

    fun getCat(ctx: Context): String? = decrypt(prefs(ctx).getString("cat", null))
    fun getCatRefresh(ctx: Context): String? = decrypt(prefs(ctx).getString("cat_refresh", null))
    fun saveTokens(ctx: Context, cat: String?, catRefresh: String?) {
        val e = prefs(ctx).edit()
        if (cat != null) e.putString("cat", encrypt(cat))
        if (catRefresh != null) e.putString("cat_refresh", encrypt(catRefresh))
        e.apply()
    }
    fun signedIn(ctx: Context): Boolean = getCatRefresh(ctx) != null
    fun signOut(ctx: Context) {
        val e = prefs(ctx).edit().remove("cat").remove("cat_refresh").remove("vehicles")
        for (k in prefs(ctx).all.keys) {
            if (k.startsWith("state_") || k.startsWith("phase_") ||
                k.startsWith("shutoff_") || k.startsWith("last_") ||
                k.startsWith("diag_") || k.startsWith("img_")
            ) e.remove(k)
        }
        e.apply()
    }

    fun saveVehicles(ctx: Context, vehicles: List<Vehicle>) {
        val arr = JSONArray()
        for (v in vehicles) {
            arr.put(JSONObject().apply {
                put("vin", v.vin); put("label", v.label); put("detail", v.detail)
                put("rs", v.remoteStartCap); put("rl", v.remoteLockCap); put("auth", v.authStatus)
                put("color", v.colorName); put("paint", v.paintDescription); put("img", v.imageUrl)
            })
        }
        prefs(ctx).edit().putString("vehicles", arr.toString()).apply()
    }

    fun vehicles(ctx: Context): List<Vehicle> {
        val raw = prefs(ctx).getString("vehicles", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Vehicle(
                    o.optString("vin"), o.optString("label"), o.optString("detail"),
                    o.optString("rs"), o.optString("rl"), o.optString("auth"),
                    o.optString("color"), o.optString("paint"), o.optString("img")
                )
            }.filter { it.vin.isNotBlank() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Cached Ford marketing image (profile.vehicleImage) per vehicle. */
    fun vehicleImageFile(ctx: Context, vin: String): java.io.File =
        java.io.File(ctx.filesDir, "vehicle_${vin.takeLast(6)}.img")

    // Processed Ford-image cache (downscaled, light background keyed out).
    private val bitmapCache = HashMap<String, Pair<Long, android.graphics.Bitmap>>()

    /**
     * Ford server image, ready for RemoteViews: decoded downscaled to
     * [maxWidth] (full-size Ford renders can exceed the RemoteViews
     * bitmap budget and silently fail to draw), with a near-white /
     * light-neutral background flood-filled to transparent from the
     * edges so the car sits directly on the liquid-glass widget body
     * instead of a harsh white rectangle. Already-transparent Ford
     * PNGs pass through untouched (flood fill only eats opaque
     * light pixels connected to the border; white bodywork enclosed
     * by the car's outline is preserved).
     */
    fun vehicleBitmap(
        ctx: Context, vin: String, maxWidth: Int = 480
    ): android.graphics.Bitmap? = try {
        val f = vehicleImageFile(ctx, vin)
        if (!f.exists() || f.length() == 0L) null else {
            val key = "$vin@$maxWidth"
            val cached = bitmapCache[key]
            if (cached != null && cached.first == f.lastModified()) cached.second else {
                val bounds = android.graphics.BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                android.graphics.BitmapFactory.decodeFile(f.absolutePath, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= maxWidth) sample *= 2
                val opts = android.graphics.BitmapFactory.Options().apply {
                    inSampleSize = sample
                }
                var bmp = android.graphics.BitmapFactory.decodeFile(f.absolutePath, opts)
                if (bmp != null && bmp.width > maxWidth) {
                    val h = (bmp.height * maxWidth / bmp.width).coerceAtLeast(1)
                    bmp = android.graphics.Bitmap.createScaledBitmap(bmp, maxWidth, h, true)
                }
                val processed = bmp?.let { keyOutLightBackground(it) }
                if (processed != null) bitmapCache[key] = f.lastModified() to processed
                processed
            }
        }
    } catch (e: Exception) { null }

    private fun keyOutLightBackground(src: android.graphics.Bitmap): android.graphics.Bitmap {
        val w = src.width; val h = src.height
        if (w == 0 || h == 0) return src
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        fun isLightBg(c: Int): Boolean {
            val a = android.graphics.Color.alpha(c)
            if (a < 16) return true
            val r = android.graphics.Color.red(c)
            val g = android.graphics.Color.green(c)
            val b = android.graphics.Color.blue(c)
            val max = maxOf(r, g, b); val min = minOf(r, g, b)
            // Near-white, low saturation (studio backdrop), not paint/glass.
            return min > 232 && max - min < 18
        }
        // Only key out if the border really is a light backdrop.
        var borderLight = 0; var borderTotal = 0
        for (x in 0 until w step 4) {
            borderTotal += 2
            if (isLightBg(px[x])) borderLight++
            if (isLightBg(px[(h - 1) * w + x])) borderLight++
        }
        if (borderTotal == 0 || borderLight * 2 < borderTotal) return src
        val seen = BooleanArray(w * h)
        val stack = ArrayDeque<Int>()
        fun seed(i: Int) { if (!seen[i] && isLightBg(px[i])) { seen[i] = true; stack.addLast(i) } }
        for (x in 0 until w) { seed(x); seed((h - 1) * w + x) }
        for (y in 0 until h) { seed(y * w); seed(y * w + w - 1) }
        while (stack.isNotEmpty()) {
            val i = stack.removeLast()
            px[i] = 0 // transparent
            val x = i % w; val y = i / w
            if (x > 0) seed(i - 1)
            if (x < w - 1) seed(i + 1)
            if (y > 0) seed(i - w)
            if (y < h - 1) seed(i + w)
        }
        return android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888)
    }

    /** Ford-image download bookkeeping: last attempt + source URL per VIN. */
    fun imageAttemptAt(ctx: Context, vin: String): Long =
        prefs(ctx).getLong("img_try_$vin", 0)
    fun imageSourceUrl(ctx: Context, vin: String): String? =
        prefs(ctx).getString("img_url_$vin", null)
    fun markImageAttempt(ctx: Context, vin: String, url: String) {
        prefs(ctx).edit()
            .putLong("img_try_$vin", System.currentTimeMillis())
            .putString("img_url_$vin", url).apply()
    }

    /** Last refresh diagnostic per vehicle (or "garage"): no tokens/VINs. */
    fun saveDiag(ctx: Context, key: String, text: String) {
        prefs(ctx).edit().putString("diag_$key", text).apply()
    }
    fun diag(ctx: Context, key: String): String? = prefs(ctx).getString("diag_$key", null)

    /** Human Ford-image status for the app detail line. */
    fun fordImageStatus(ctx: Context, v: Vehicle): String {
        val f = vehicleImageFile(ctx, v.vin)
        return when {
            f.exists() && f.length() > 0 -> "Ford image: downloaded"
            v.imageUrl.isBlank() -> "Ford image: unavailable from Ford — using icon"
            imageAttemptAt(ctx, v.vin) > 0 -> "Ford image: download failed — using icon (tap Refresh Ford images)"
            else -> "Ford image: downloading…"
        }
    }

    fun rename(ctx: Context, vin: String, label: String) {
        val list = vehicles(ctx).map { if (it.vin == vin) it.copy(label = label) else it }
        saveVehicles(ctx, list)
    }

    fun setLastResult(ctx: Context, vin: String, text: String) {
        prefs(ctx).edit().putString("last_$vin", text).apply()
    }
    fun lastResult(ctx: Context, vin: String): String? = prefs(ctx).getString("last_$vin", null)

    // ---- v2: cached car state (JSON per VIN + fetchedAt inside) ----
    fun saveState(ctx: Context, state: CarState) {
        // Remaining-time source order (v3.2):
        // 1) Ford's countdown (shutoffAt from parse) — always wins.
        // 2) Existing future estimate, only while Ford still reports
        //    the remote-start session active (or sends no signal) —
        //    never when Ford says inactive (external stop: fob/Ford
        //    app/timer expiry must clear Running + Now Bar), and
        //    never for manual ignition-on driving.
        // 3) First sight of an externally-started car with no Ford
        //    countdown: estimate firstSeen + duration setting,
        //    labeled estimated, so Extend/Stop + Now Bar work.
        var s = state
        val now = System.currentTimeMillis()
        val canStart = vehicles(ctx).firstOrNull { it.vin == s.vin }
            ?.canRemoteStart == true
        if (s.shutoffAt == null && canStart && s.remoteStart == true &&
            s.ignition != "ON"
        ) {
            val est = prefs(ctx).getLong("shutoff_${s.vin}", 0)
            val at = if (est > now) est
            else now + startDurationMin(ctx) * 60_000L
            s = s.copy(shutoffAt = at, shutoffEstimated = true)
            prefs(ctx).edit().putLong("shutoff_${s.vin}", at).apply()
        } else if (s.shutoffAt == null && s.remoteStart == null &&
            s.ignition != "ON" && s.ignition != "OFF"
        ) {
            // Partial snapshot (no ignition, no remote-start signal):
            // keep a still-counting estimate rather than flicker Off.
            val est = prefs(ctx).getLong("shutoff_${s.vin}", 0)
            if (est > now) s = s.copy(shutoffAt = est, shutoffEstimated = true)
        }
        if (s.shutoffAt != null && !s.shutoffEstimated) {
            prefs(ctx).edit().putLong("shutoff_${s.vin}", s.shutoffAt).apply()
        }
        if (s.remoteStart == false || (s.ignition == "ON" && s.remoteStart != true)) {
            // Session over (or driver took over): drop any estimate so
            // a later partial snapshot can't resurrect it.
            if (s.remoteStart == false) s = s.copy(shutoffAt = null, shutoffEstimated = false)
            prefs(ctx).edit().remove("shutoff_${s.vin}").apply()
        }
        prefs(ctx).edit().putString("state_${s.vin}", s.toJson().toString()).apply()
    }

    fun state(ctx: Context, vin: String): CarState? {
        val raw = prefs(ctx).getString("state_$vin", null) ?: return null
        return try { CarState.fromJson(JSONObject(raw)) } catch (e: Exception) { null }
    }

    /**
     * Record estimated shutoff after a confirmed start/extend. Always
     * replaces: caller only invokes this when Ford's timer is missing
     * or failed sanity validation (v3.1 — previously a bogus Ford
     * shutoff could not be overridden because it wasn't "estimated").
     */
    fun setEstimatedShutoff(ctx: Context, vin: String, atMs: Long) {
        prefs(ctx).edit().putLong("shutoff_$vin", atMs).apply()
        state(ctx, vin)?.let {
            prefs(ctx).edit().putString(
                "state_$vin",
                it.copy(shutoffAt = atMs, shutoffEstimated = true, remoteStart = true).toJson().toString()
            ).apply()
        }
    }

    fun clearShutoff(ctx: Context, vin: String) {
        prefs(ctx).edit().remove("shutoff_$vin").apply()
        state(ctx, vin)?.let {
            prefs(ctx).edit().putString(
                "state_$vin",
                it.copy(shutoffAt = null, shutoffEstimated = false, remoteStart = false)
                    .toJson().toString()
            ).apply()
        }
    }

    /** Remote-start duration setting (minutes) to match car's SYNC setup: 5/10/15. */
    fun startDurationMin(ctx: Context): Int = prefs(ctx).getInt("start_duration_min", 15)
    fun setStartDurationMin(ctx: Context, min: Int) {
        prefs(ctx).edit().putInt("start_duration_min", min).apply()
    }

    /**
     * v3.7: hide Stop/Extend when a car was manually started (ignition
     * on, no remote-start session) — Ford's cancelRemoteStart can't
     * stop a manual ignition, so those buttons can't work. Default ON.
     */
    fun hideManualStopExtend(ctx: Context): Boolean =
        prefs(ctx).getBoolean("hide_manual_stop_extend", true)
    fun setHideManualStopExtend(ctx: Context, hide: Boolean) {
        prefs(ctx).edit().putBoolean("hide_manual_stop_extend", hide).apply()
    }

    /** True when Stop/Extend should be hidden for this state right now. */
    fun hideStopExtend(ctx: Context, st: CarState?): Boolean =
        hideManualStopExtend(ctx) && st?.manuallyStarted == true

    /**
     * v3.9: hourly background refresh (both cars + widgets/QS/Wear/
     * Now Bar). Default ON. No more frequent background polling.
     */
    fun hourlyRefresh(ctx: Context): Boolean =
        prefs(ctx).getBoolean("hourly_refresh", true)
    fun setHourlyRefresh(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("hourly_refresh", on).apply()
    }

    // ---- v2: widget command feedback phase per VIN ----
    // phase: sending | waiting | success | failure ; msg short; ts epoch ms
    fun setWidgetPhase(ctx: Context, vin: String, phase: String, msg: String) {
        prefs(ctx).edit().putString(
            "phase_$vin",
            JSONObject().put("phase", phase).put("msg", msg)
                .put("ts", System.currentTimeMillis()).toString()
        ).apply()
    }
    fun widgetPhase(ctx: Context, vin: String): Triple<String, String, Long>? {
        val raw = prefs(ctx).getString("phase_$vin", null) ?: return null
        return try {
            val o = JSONObject(raw)
            Triple(o.optString("phase"), o.optString("msg"), o.optLong("ts"))
        } catch (e: Exception) { null }
    }
    fun clearWidgetPhase(ctx: Context, vin: String) {
        prefs(ctx).edit().remove("phase_$vin").apply()
    }

    // ---- per-widget car choice (single-car widgets, chosen on add) ----
    fun setWidgetVin(ctx: Context, widgetId: Int, vin: String) {
        prefs(ctx).edit().putString("widget_car_$widgetId", vin).apply()
    }
    fun widgetVin(ctx: Context, widgetId: Int): String? =
        prefs(ctx).getString("widget_car_$widgetId", null)
            ?: prefs(ctx).getString("quick_widget_$widgetId", null)
    fun clearWidgetVin(ctx: Context, widgetId: Int) {
        prefs(ctx).edit()
            .remove("widget_car_$widgetId").remove("quick_widget_$widgetId").apply()
    }
    fun setQuickWidgetVin(ctx: Context, widgetId: Int, vin: String) =
        setWidgetVin(ctx, widgetId, vin)
    fun quickWidgetVin(ctx: Context, widgetId: Int): String? = widgetVin(ctx, widgetId)

    fun defaultStartVehicle(ctx: Context): Vehicle? =
        vehicles(ctx).firstOrNull { it.canRemoteStart }
}
