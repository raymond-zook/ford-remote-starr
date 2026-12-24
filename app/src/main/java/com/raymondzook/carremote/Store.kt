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
            if (k.startsWith("state_") || k.startsWith("phase_") || k.startsWith("shutoff_")) e.remove(k)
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

    fun vehicleBitmap(ctx: Context, vin: String): android.graphics.Bitmap? = try {
        val f = vehicleImageFile(ctx, vin)
        if (f.exists() && f.length() > 0)
            android.graphics.BitmapFactory.decodeFile(f.absolutePath) else null
    } catch (e: Exception) { null }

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
        // Preserve a locally-estimated shutoff if telemetry gave none but a
        // remote start we confirmed is still counting down.
        var s = state
        if (s.shutoffAt == null && s.ignition != "OFF") {
            val est = prefs(ctx).getLong("shutoff_${s.vin}", 0)
            if (est > System.currentTimeMillis()) {
                s = s.copy(shutoffAt = est, shutoffEstimated = true)
            }
        }
        if (s.shutoffAt != null && !s.shutoffEstimated) {
            prefs(ctx).edit().putLong("shutoff_${s.vin}", s.shutoffAt).apply()
        }
        if (s.ignition == "OFF" && s.shutoffAt == null) {
            prefs(ctx).edit().remove("shutoff_${s.vin}").apply()
        }
        prefs(ctx).edit().putString("state_${s.vin}", s.toJson().toString()).apply()
    }

    fun state(ctx: Context, vin: String): CarState? {
        val raw = prefs(ctx).getString("state_$vin", null) ?: return null
        return try { CarState.fromJson(JSONObject(raw)) } catch (e: Exception) { null }
    }

    /** Record estimated shutoff after a confirmed start/extend (no timer from Ford). */
    fun setEstimatedShutoff(ctx: Context, vin: String, atMs: Long) {
        prefs(ctx).edit().putLong("shutoff_$vin", atMs).apply()
        state(ctx, vin)?.let {
            if (it.shutoffAt == null || it.shutoffEstimated) {
                prefs(ctx).edit().putString(
                    "state_$vin",
                    it.copy(shutoffAt = atMs, shutoffEstimated = true).toJson().toString()
                ).apply()
            }
        }
    }

    fun clearShutoff(ctx: Context, vin: String) {
        prefs(ctx).edit().remove("shutoff_$vin").apply()
        state(ctx, vin)?.let {
            prefs(ctx).edit().putString(
                "state_$vin", it.copy(shutoffAt = null, shutoffEstimated = false).toJson().toString()
            ).apply()
        }
    }

    /** Remote-start duration setting (minutes) to match car's SYNC setup: 5/10/15. */
    fun startDurationMin(ctx: Context): Int = prefs(ctx).getInt("start_duration_min", 15)
    fun setStartDurationMin(ctx: Context, min: Int) {
        prefs(ctx).edit().putInt("start_duration_min", min).apply()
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
