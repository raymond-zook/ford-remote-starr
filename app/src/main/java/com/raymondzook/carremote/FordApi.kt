package com.raymondzook.carremote

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Ford cloud unofficial API client.
 * Protocol per open-source implementations marq24/ha-fordpass and
 * tatsh/pyfordpass (see README for sources):
 *  1. Azure AD B2C authorize (PKCE) -> code on fordapp://userauthorized
 *  2. B2C token exchange -> access_token
 *  3. POST api.foundational.ford.com/api/token/v2/cat-with-b2c-access-token
 *     {idpToken} -> CAT access_token + refresh_token
 *  4. CAT refresh: POST .../cat-with-refresh-token {refresh_token}
 *  5. TMC bearer: RFC8693 exchange at accounts.autonomic.ai/v1/auth/oidc/token
 *     subject_token = CAT refresh token
 *  6. Commands: POST api.autonomic.ai/v1/command/vehicles/{vin}/commands
 *     {properties:{},tags:{},type:remoteStart|cancelRemoteStart|lock|unlock,wakeUp:true}
 *  7. Garage: GET api.vehicle.ford.com/api/fpcpl-user-garage-service/v1/user/garage
 *  8. Command confirmation: poll telemetry :query for command state.
 */
object FordApi {
    private const val APP_ID = "BFE8C5ED-D687-4C19-A5DD-F92CDFC4503A"
    private const val CLIENT_ID = "09852200-05fd-41f6-8c21-d36d3497dc64"
    private const val TENANT = "4566605f-43a7-400a-946e-89cc9fdb0bd7"
    private const val POLICY = "B2C_1A_SignInSignUp_en-US"
    private const val REDIRECT = "fordapp://userauthorized"
    // Ford app 6.20.0+ / ha-fordpass 2026.12.6 fingerprint.
    private const val UA = "okhttp/5.3.2"

    class ApiException(
        message: String,
        val code: Int? = null,
        val endpoint: String? = null,
        val bodySnippet: String? = null
    ) : Exception(message)

    /** First ~120 chars of an error body, sanitized for diagnostics. */
    fun snippet(body: String, vin: String? = null): String {
        var t = body.replace(Regex("[\r\n\t]+"), " ").trim()
        if (!vin.isNullOrBlank()) t = t.replace(vin, "VIN", ignoreCase = true)
        t = t.replace(Regex("[A-Za-z0-9_-]{24,}"), "…")
        return t.take(120)
    }

    /** Plain-language refresh failure (never a raw HTTP dump). */
    fun friendly(e: Exception): String {
        val ex = e as? ApiException
        return when {
            ex?.code == 401 || ex?.code == 403 ->
                "Ford sign-in expired — sign in again. Showing last known state."
            ex?.code != null && ex.code in 500..599 ->
                "Ford server error (${ex.code}) — showing last known state."
            ex != null -> ex.message ?: "Refresh failed — showing last known state."
            else -> "Network problem — showing last known state."
        }
    }

    private fun diag(ctx: Context, key: String, endpoint: String, result: String) {
        val time = java.text.SimpleDateFormat("h:mm a", java.util.Locale.US)
            .format(java.util.Date())
        Store.saveDiag(ctx, key, "Last refresh: $result · $endpoint · $time")
    }

    /**
     * Retry transient Ford gateway failures (502/503/504) and network
     * errors up to 3 times, backoff 1s/3s/7s + jitter. Only for
     * read/idempotent calls — never for commands (duplicate risk).
     */
    fun httpRetry(
        method: String, url: String,
        headers: Map<String, String> = emptyMap(), body: String? = null
    ): HttpResult {
        val delays = longArrayOf(1000, 3000, 7000)
        var last: Exception? = null
        for (attempt in 0..3) {
            try {
                val res = http(method, url, headers, body)
                if (res.code !in listOf(502, 503, 504) || attempt == 3) return res
            } catch (e: Exception) {
                last = e
                if (attempt == 3) throw e
            }
            Thread.sleep(delays[attempt] + (0..400).random())
        }
        throw last ?: ApiException("Network problem.")
    }

    data class HttpResult(val code: Int, val body: String)

    fun http(
        method: String, url: String,
        headers: Map<String, String> = emptyMap(), body: String? = null
    ): HttpResult {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 20000
        conn.readTimeout = 30000
        conn.instanceFollowRedirects = false
        // Upstream defaultHeadersDec2026 (ha-fordpass 2026.12.6).
        conn.setRequestProperty("user-agent", UA)
        conn.setRequestProperty("accept-encoding", "gzip")
        conn.setRequestProperty("connection", "keep-alive")
        for ((k, v) in headers) conn.setRequestProperty(k, v)
        if (body != null) {
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = conn.responseCode
        val raw = if (code in 200..299) conn.inputStream else conn.errorStream
        // We set Accept-Encoding ourselves, so decompress gzip ourselves.
        val stream = if (raw != null &&
            conn.contentEncoding?.contains("gzip", true) == true
        ) java.util.zip.GZIPInputStream(raw) else raw
        val text = stream?.let {
            BufferedReader(InputStreamReader(it, Charsets.UTF_8)).readText()
        } ?: ""
        conn.disconnect()
        return HttpResult(code, text)
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    fun newCodeVerifier(): String {
        val bytes = ByteArray(48)
        SecureRandom().nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    fun authorizeUrl(codeVerifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(codeVerifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        val params = listOf(
            "redirect_uri" to REDIRECT,
            "response_type" to "code",
            "scope" to "$CLIENT_ID openid",
            "max_age" to "3600",
            "code_challenge" to challenge,
            "code_challenge_method" to "S256",
            "client_id" to CLIENT_ID,
            "language_code" to "en-US",
            "ford_application_id" to APP_ID,
            "country_code" to "USA"
        ).joinToString("&") { "${it.first}=${enc(it.second)}" }
        return "https://login.ford.com/$TENANT/$POLICY/oauth2/v2.0/authorize?$params"
    }

    /** Exchange auth code -> B2C token -> CAT pair; store encrypted. */
    fun completeLogin(ctx: Context, code: String, codeVerifier: String) {
        val form = listOf(
            "grant_type" to "authorization_code",
            "code" to code,
            "redirect_uri" to REDIRECT,
            "client_id" to CLIENT_ID,
            "code_verifier" to codeVerifier,
            "scope" to "$CLIENT_ID openid"
        ).joinToString("&") { "${it.first}=${URLEncoder.encode(it.second, "UTF-8")}" }
        val tok = http(
            "POST",
            "https://login.ford.com/$TENANT/$POLICY/oauth2/v2.0/token",
            mapOf("content-type" to "application/x-www-form-urlencoded"), form
        )
        if (tok.code !in 200..299) throw ApiException("Ford sign-in token exchange failed (HTTP ${tok.code}). Try signing in again.")
        val b2c = JSONObject(tok.body).optString("access_token")
        if (b2c.isBlank()) throw ApiException("Ford sign-in returned no token. Try again.")
        val cat = http(
            "POST",
            "https://api.foundational.ford.com/api/token/v2/cat-with-b2c-access-token",
            mapOf("application-id" to APP_ID, "content-type" to "application/json"),
            JSONObject().put("idpToken", b2c).toString()
        )
        if (cat.code !in 200..299) throw ApiException("Ford session setup failed (HTTP ${cat.code}). Try signing in again.")
        val obj = JSONObject(cat.body)
        val access = obj.optString("access_token")
        val refresh = obj.optString("refresh_token")
        if (access.isBlank() || refresh.isBlank()) throw ApiException("Ford session setup returned incomplete tokens.")
        Store.saveTokens(ctx, access, refresh)
    }

    private fun jwtExp(token: String): Long {
        return try {
            val parts = token.split(".")
            if (parts.size < 2) return 0
            var payload = parts[1].replace('-', '+').replace('_', '/')
            while (payload.length % 4 != 0) payload += "="
            JSONObject(String(Base64.decode(payload, Base64.DEFAULT), Charsets.UTF_8)).optLong("exp", 0)
        } catch (e: Exception) {
            0
        }
    }

    private val tokenLock = Any()

    /** Ensure a fresh CAT; refresh if expiring within 2 minutes. Returns CAT.
     *  Synchronized: concurrent refreshes must not race CAT rotation. */
    fun ensureCat(ctx: Context, force: Boolean = false): String = synchronized(tokenLock) {
        ensureCatLocked(ctx, force)
    }

    private fun ensureCatLocked(ctx: Context, force: Boolean): String {
        val refresh = Store.getCatRefresh(ctx)
            ?: throw ApiException("Not signed in. Open Car Remote and sign in to Ford.")
        val cat = Store.getCat(ctx)
        val now = System.currentTimeMillis() / 1000
        if (!force && cat != null && jwtExp(cat) > now + 120) return cat
        val res = httpRetry(
            "POST",
            "https://api.foundational.ford.com/api/token/v2/cat-with-refresh-token",
            mapOf("application-id" to APP_ID, "content-type" to "application/json"),
            JSONObject().put("refresh_token", refresh).toString()
        )
        if (res.code !in 200..299) {
            throw ApiException("Ford session expired (HTTP ${res.code}). Open Car Remote and sign in again.", res.code, "token")
        }
        val obj = JSONObject(res.body)
        val access = obj.optString("access_token")
        val newRefresh = obj.optString("refresh_token")
        if (access.isBlank()) throw ApiException("Ford session refresh returned no token. Sign in again.")
        Store.saveTokens(ctx, access, newRefresh.ifBlank { null })
        return access
    }

    /** Mint a short-lived TMC bearer from the CAT refresh token.
     *  Synchronized so parallel car refreshes mint one token, not N. */
    fun tmcBearer(ctx: Context): String = synchronized(tokenLock) {
        tmcBearerLocked(ctx)
    }

    private fun tmcBearerLocked(ctx: Context): String {
        ensureCat(ctx)
        val refresh = Store.getCatRefresh(ctx)
            ?: throw ApiException("Not signed in. Open Car Remote and sign in to Ford.")
        val form = listOf(
            "client_id" to "fordpass-prod",
            "grant_type" to "urn:ietf:params:oauth:grant-type:token-exchange",
            "subject_issuer" to "fordpass",
            "subject_token" to refresh,
            "subject_token_type" to "urn:ietf:params:oauth:token-type:jwt"
        ).joinToString("&") { "${it.first}=${URLEncoder.encode(it.second, "UTF-8")}" }
        val res = httpRetry(
            "POST", "https://accounts.autonomic.ai/v1/auth/oidc/token",
            mapOf("content-type" to "application/x-www-form-urlencoded"), form
        )
        if (res.code !in 200..299) throw ApiException("Ford command authorization failed (HTTP ${res.code}). Sign in again if this repeats.", res.code, "auth")
        val token = JSONObject(res.body).optString("access_token")
        if (token.isBlank()) throw ApiException("Ford command authorization returned no token.")
        return token
    }

    fun fetchGarage(ctx: Context, forceImages: Boolean = false): List<Vehicle> {
        var cat = ensureCat(ctx)
        fun call(token: String) = httpRetry(
            "GET",
            "https://api.vehicle.ford.com/api/fpcpl-user-garage-service/v1/user/garage",
            mapOf(
                "auth-token" to token,
                "application-id" to APP_ID,
                "countryCode" to "USA",
                "locale" to "en-US",
                "content-type" to "application/json"
            )
        )
        var res = call(cat)
        if (res.code == 401) { // stale CAT: refresh once, retry once
            cat = ensureCat(ctx, force = true)
            res = call(cat)
        }
        if (res.code !in 200..299) {
            diag(ctx, "garage", "garage", "HTTP ${res.code} ${snippet(res.body)}")
            throw ApiException(
                "Could not load your Ford garage (HTTP ${res.code}).",
                res.code, "garage", snippet(res.body)
            )
        }
        diag(ctx, "garage", "garage", "ok")
        val existing = Store.vehicles(ctx).associateBy { it.vin }
        val vehicles = mutableListOf<Vehicle>()
        val root = try { JSONObject(res.body) } catch (e: Exception) { null }
        val arr: JSONArray? = when {
            root == null -> try { JSONArray(res.body) } catch (e: Exception) { null }
            root.has("vehicles") -> root.optJSONArray("vehicles")
            root.has("garage") -> root.optJSONArray("garage")
            else -> null
        }
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val vin = o.optString("vin").uppercase()
                if (vin.isBlank()) continue
                val profile = o.optJSONObject("profile")
                val year = profile?.optString("year") ?: o.optString("year")
                val model = profile?.optString("model") ?: o.optString("model")
                val make = profile?.optString("make") ?: "Ford"
                val nick = o.optString("nickName")
                val caps = o.optJSONObject("capabilities")
                val detail = listOf(year, make, model).filter { !it.isNullOrBlank() }.joinToString(" ")
                val defaultLabel = when {
                    model.contains("Escape", true) -> "Escape"
                    model.contains("Mustang", true) -> "Mustang"
                    nick.isNotBlank() -> nick
                    model.isNotBlank() -> model
                    else -> "Vehicle ${vin.takeLast(4)}"
                }
                val colorName = o.optString("color")
                val paint = profile?.optString("paintDescription") ?: ""
                val imageUrl = resolveImageUrl(
                    listOf(
                        profile?.optString("vehicleImage"), o.optString("vehicleImage"),
                        profile?.optString("vehicleImageUrl"), o.optString("vehicleImageUrl"),
                        profile?.optString("image"), o.optString("image"),
                        profile?.optString("imageUrl"), o.optString("imageUrl")
                    ).firstOrNull { !it.isNullOrBlank() } ?: ""
                )
                val detailFull = listOf(detail, paint.ifBlank { colorName })
                    .filter { it.isNotBlank() }.joinToString(" · ")
                vehicles.add(
                    Vehicle(
                        vin = vin,
                        label = existing[vin]?.label ?: defaultLabel,
                        detail = detailFull.ifBlank { detail.ifBlank { vin } },
                        remoteStartCap = caps?.optString("remoteStart") ?: "",
                        remoteLockCap = caps?.optString("remoteLock") ?: "",
                        authStatus = o.optString("userAuthStatus"),
                        colorName = colorName,
                        paintDescription = paint,
                        imageUrl = imageUrl
                    )
                )
            }
        }
        if (vehicles.isEmpty()) throw ApiException("Ford garage returned no vehicles for this account.")
        Store.saveVehicles(ctx, vehicles)
        // Ford's own vehicle image (profile.vehicleImage) is the primary
        // art on widgets/watch; cache it now (sign-in / garage refresh).
        ensureVehicleImages(ctx, vehicles, force = forceImages)
        return vehicles
    }

    /** Ford image URLs are usually absolute; resolve relative ones. */
    private fun resolveImageUrl(raw: String): String {
        val u = raw.trim()
        return when {
            u.isBlank() || u.startsWith("http://") || u.startsWith("https://") -> u
            u.startsWith("//") -> "https:$u"
            u.startsWith("/") -> "https://api.vehicle.ford.com$u"
            else -> "https://$u"
        }
    }

    private val imageIo = java.util.concurrent.Executors.newSingleThreadExecutor()
    @Volatile private var imageFetchInFlight = false

    /**
     * Download/cache Ford's vehicle image per car when missing, stale
     * (>7 days), or the source URL changed. Failed attempts retry at
     * most every 6h. Blocking — call off the main thread, or use
     * [ensureVehicleImagesAsync]. Returns true if any image changed.
     * Never throws; fallback art covers failures.
     */
    fun ensureVehicleImages(ctx: Context, vehicles: List<Vehicle>, force: Boolean = false): Boolean {
        var changed = false
        val now = System.currentTimeMillis()
        for (v in vehicles) {
            if (!v.imageUrl.startsWith("http")) continue
            val file = Store.vehicleImageFile(ctx, v.vin)
            val have = file.exists() && file.length() > 0
            val urlChanged = Store.imageSourceUrl(ctx, v.vin) != v.imageUrl
            val stale = have && now - file.lastModified() > 7 * 24 * 3600_000L
            if (have && !urlChanged && !stale) continue
            if (!force && !have && !urlChanged &&
                now - Store.imageAttemptAt(ctx, v.vin) < 6 * 3600_000L
            ) continue
            Store.markImageAttempt(ctx, v.vin, v.imageUrl)
            try {
                val conn = URL(v.imageUrl).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000; conn.readTimeout = 20000
                conn.instanceFollowRedirects = true
                conn.setRequestProperty("user-agent", UA)
                conn.setRequestProperty("accept", "image/*")
                // Ford/Autonomic image hosts may 403 without auth.
                val host = URL(v.imageUrl).host.lowercase()
                if (host.endsWith("ford.com") || host.endsWith("autonomic.ai")) {
                    try { conn.setRequestProperty("auth-token", ensureCat(ctx)) }
                    catch (e: Exception) { /* public CDN may not need it */ }
                    conn.setRequestProperty("application-id", APP_ID)
                }
                if (conn.responseCode in 200..299) {
                    val bytes = conn.inputStream.use { it.readBytes() }
                    // Validate it really decodes as an image before caching.
                    val bounds = android.graphics.BitmapFactory.Options().apply {
                        inJustDecodeBounds = true
                    }
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    if (bytes.isNotEmpty() && bytes.size < 4_000_000 && bounds.outWidth > 0) {
                        val tmp = java.io.File(file.parentFile, file.name + ".tmp")
                        tmp.writeBytes(bytes)
                        if (tmp.renameTo(file)) changed = true else tmp.delete()
                    }
                }
                conn.disconnect()
            } catch (e: Exception) { /* sketch/vector fallback */ }
        }
        return changed
    }

    /**
     * Fire-and-forget image check for app-open / widget-update paths:
     * throttled inside [ensureVehicleImages], single-flight, and on a
     * fresh download redraws widgets + republishes to the watch.
     * Widget rendering itself never waits on the network.
     */
    fun ensureVehicleImagesAsync(ctx: Context) {
        val app = ctx.applicationContext
        val vehicles = Store.vehicles(app)
        if (vehicles.none { it.imageUrl.startsWith("http") } || imageFetchInFlight) return
        imageFetchInFlight = true
        imageIo.execute {
            try {
                if (ensureVehicleImages(app, vehicles)) {
                    Widgets.updateAll(app)
                    try { WearSync.publish(app) } catch (e: Exception) { }
                }
            } finally {
                imageFetchInFlight = false
            }
        }
    }

    /** Manual "Refresh Ford images": re-fetch garage + force image download. */
    fun refreshFordImages(ctx: Context): List<Vehicle> {
        val vehicles = fetchGarage(ctx, forceImages = true)
        Widgets.updateAll(ctx)
        try { WearSync.publish(ctx) } catch (e: Exception) { }
        return vehicles
    }

    // Exact body ha-fordpass 2026.12.6 / Ford app send. NOTE upstream
    // itself documents this POST returning 502 "A TMC service returned
    // an invalid response" for some vehicles (bridge comment 2026-04-09)
    // and normally uses the websocket instead; hence the fallback chain.
    private const val SNAPSHOT_BODY =
        "{\"includeMetrics\":[\"metrics\",\"customMetrics\",\"configurations\",\"states\",\"events\",\"commands\",\"messages\"]}"

    // Single-flight per car: refresh-on-open, manual refresh, widget and
    // watch triggers coalesce into ONE in-flight Ford request per VIN.
    private val stateInFlight =
        java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.CompletableFuture<CarState>>()

    /** One telemetry snapshot; parses + caches state. No polling. */
    fun fetchState(ctx: Context, vehicle: Vehicle): CarState {
        val mine = java.util.concurrent.CompletableFuture<CarState>()
        val existing = stateInFlight.putIfAbsent(vehicle.vin, mine)
        if (existing != null) {
            // Another trigger is already refreshing this car: share it.
            try {
                return existing.get(120, java.util.concurrent.TimeUnit.SECONDS)
            } catch (e: java.util.concurrent.ExecutionException) {
                throw (e.cause as? Exception) ?: e
            }
        }
        try {
            val state = fetchStateCoalesced(ctx, vehicle)
            mine.complete(state)
            return state
        } catch (e: Exception) {
            mine.completeExceptionally(e)
            throw e
        } finally {
            stateInFlight.remove(vehicle.vin, mine)
        }
    }

    private fun fetchStateCoalesced(ctx: Context, vehicle: Vehicle): CarState {
        try {
            var bearer = tmcBearer(ctx)
            val state = try {
                fetchStateWithBearer(ctx, vehicle, bearer)
            } catch (e: ApiException) {
                if (e.code != 401) throw e
                bearer = tmcBearer(ctx) // fresh TMC once, then retry
                fetchStateWithBearer(ctx, vehicle, bearer)
            } ?: throw ApiException("Ford returned no state for ${vehicle.label}.")
            diag(ctx, vehicle.vin, "telemetry", "ok")
            return state
        } catch (e: ApiException) {
            diag(
                ctx, vehicle.vin, e.endpoint ?: "telemetry",
                (e.code?.let { "HTTP $it" } ?: "error") +
                    (e.bodySnippet?.let { " $it" } ?: "")
            )
            throw e
        } catch (e: Exception) {
            diag(ctx, vehicle.vin, "telemetry", "network error")
            throw e
        }
    }

    private fun telemetryHeaders(bearer: String) = mapOf(
        "authorization" to "Bearer $bearer",
        "content-type" to "application/json"
        // No Application-Id / Accept: Autonomic endpoints don't use them
        // upstream; extra headers are a non-app fingerprint.
    )

    fun fetchStateWithBearer(ctx: Context, vehicle: Vehicle, bearer: String): CarState? {
        val body = telemetryBody(vehicle, bearer)
        val state = CarState.parse(vehicle.vin, body)
        if (state != null) Store.saveState(ctx, state)
        return state
    }

    /**
     * One fresh telemetry snapshot body, with the 502 fallback chain.
     * Used by refresh AND by command-confirmation polling (v3.1: the
     * poll previously POSTed :query only, so when Ford 502'd that
     * endpoint the command worked but confirmation never arrived,
     * even though refresh succeeded via the legacy GET fallback).
     * Always a fresh request — never coalesced with the refresh
     * single-flight, which could return pre-command state.
     */
    fun telemetryBody(vehicle: Vehicle, bearer: String): String {
        val url =
            "https://api.autonomic.ai/v1beta/telemetry/sources/fordpass/vehicles/${vehicle.vin}:query"
        var res = httpRetry("POST", url, telemetryHeaders(bearer), SNAPSHOT_BODY)
        if (res.code in listOf(502, 503, 504)) {
            // Fallback chain, once each:
            // 1) inventory pre-check the Ford app makes around its
            //    telemetry connection (may prime TMC authorization),
            //    then retry the :query POST once;
            // 2) legacy GET /v1 telemetry with lrdt (pre-6.20 app path,
            //    still documented upstream as the classic way).
            inventoryCheck(vehicle, bearer)
            val retry = http("POST", url, telemetryHeaders(bearer), SNAPSHOT_BODY)
            if (retry.code in 200..299) {
                res = retry
            } else {
                val legacy = http(
                    "GET",
                    "https://api.autonomic.ai/v1/telemetry/sources/fordpass/vehicles/" +
                        "${vehicle.vin}?lrdt=01-01-1970%2000:00:00",
                    telemetryHeaders(bearer)
                )
                if (legacy.code in 200..299) {
                    res = legacy
                } else {
                    throw ApiException(
                        "Could not read ${vehicle.label} state (HTTP ${res.code}).",
                        res.code, "telemetry",
                        snippet(res.body, vehicle.vin) +
                            " | fallback GET HTTP ${legacy.code} " +
                            snippet(legacy.body, vehicle.vin).take(60)
                    )
                }
            }
        }
        if (res.code !in 200..299) {
            throw ApiException(
                "Could not read ${vehicle.label} state (HTTP ${res.code}).",
                res.code, "telemetry", snippet(res.body, vehicle.vin)
            )
        }
        return res.body
    }

    /** Best-effort GET /v1/inventory/vehicles:getByVin (app sequence). */
    private fun inventoryCheck(vehicle: Vehicle, bearer: String) {
        try {
            http(
                "GET",
                "https://api.autonomic.ai/v1/inventory/vehicles:getByVin" +
                    "?vin=${vehicle.vin}&includeRelations=groups",
                mapOf("authorization" to "Bearer $bearer")
            )
        } catch (e: Exception) { /* priming only; ignore result */ }
    }

    data class CommandOutcome(val success: Boolean, val message: String)

    /**
     * Send a command and poll telemetry for confirmation up to ~90s.
     * command: remoteStart | cancelRemoteStart | lock | unlock
     */
    fun sendCommand(
        ctx: Context, vehicle: Vehicle, command: String,
        onPhase: (String) -> Unit = {}
    ): CommandOutcome {
        // Extend is the same wire command as start (ha-fordpass
        // extend_remote_start() literally calls vehicle.remote_start();
        // pyfordpass documents the identical body) — Ford's server
        // distinguishes start vs extend from current vehicle state.
        val wire = if (command == "extendRemoteStart") "remoteStart" else command
        onPhase("sending")
        val bearer = tmcBearer(ctx)
        val body = JSONObject().apply {
            put("properties", JSONObject())
            put("tags", JSONObject())
            put("type", wire)
            put("wakeUp", true)
        }.toString()
        val res = http(
            "POST",
            "https://api.autonomic.ai/v1/command/vehicles/${vehicle.vin}/commands",
            mapOf("authorization" to "Bearer $bearer", "content-type" to "application/json"),
            body
        )
        if (res.code !in 200..205) {
            return finish(ctx, vehicle, bearer, CommandOutcome(false, fordError(res, vehicle, command)))
        }
        val commandId = try {
            val o = JSONObject(res.body)
            listOf("id", "commandId", "correlationId").firstNotNullOfOrNull {
                o.optString(it).ifBlank { null }
            }
        } catch (e: Exception) {
            null
        }
        // Poll telemetry for confirmation (ha-fordpass waits on the
        // websocket equivalent; REST snapshot here). v3.1: each poll is
        // a FRESH telemetryBody() call — full 502 fallback chain, never
        // coalesced with a refresh single-flight (pre-command state).
        // Confirmation signals, any one suffices: command SUCCESS,
        // ignition ON (start), shutoff pushed out (extend), ignition
        // OFF (stop), lock state matching (lock/unlock). Ford often
        // omits the command-state field on the legacy path, so vehicle
        // state itself is proof.
        val stateKey = wire + "Command"
        val pre = Store.state(ctx, vehicle.vin)
        onPhase("waiting")
        val deadline = System.currentTimeMillis() + 90_000
        var sawPending = false
        var pollBearer = bearer
        var refreshedBearer = false
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(5000)
            try {
                val body = telemetryBody(vehicle, pollBearer)
                val st = CarState.parse(vehicle.vin, body)
                if (st != null) Store.saveState(ctx, st)
                val toState = findCommandState(body, stateKey, commandId)
                when {
                    toState == null -> { /* state not present yet */ }
                    toState in listOf("SUCCESS", "COMMAND_SUCCEEDED_ON_DEVICE") ->
                        return finish(ctx, vehicle, pollBearer, CommandOutcome(true, successText(vehicle, command)))
                    toState in listOf("COMMAND_FAILED_ON_DEVICE", "FAILURE") ->
                        return finish(ctx, vehicle, pollBearer, CommandOutcome(false, "${vehicle.label} rejected the ${verb(command)} command. Check the Ford app for details."))
                    toState == "EXPIRED" ->
                        return finish(ctx, vehicle, pollBearer, CommandOutcome(false, "${verb(command).replaceFirstChar { it.uppercase() }} command for ${vehicle.label} expired — car may be out of coverage or asleep."))
                    else -> sawPending = true
                }
                val confirmed = when (command) {
                    // Remote start proof: live countdown / active
                    // remoteStartStatus (ignition usually stays OFF
                    // during remote start — v3.2), or ignition on.
                    "remoteStart" ->
                        st?.remoteStart == true || st?.remoteStartActive == true ||
                            st?.ignition == "ON" || st?.ignition == "START" ||
                            ignitionOn(body)
                    "extendRemoteStart" ->
                        (st?.shutoffAt != null && pre?.shutoffAt != null &&
                            st.shutoffAt > pre.shutoffAt + 60_000) ||
                            (pre?.shutoffAt == null && st?.remoteStartActive == true)
                    // Stop proof needs Ford's explicit inactive signal
                    // (countdown 0 / status off): ignition OFF alone
                    // is also true WHILE remote-started, so it would
                    // false-confirm on the first poll.
                    "cancelRemoteStart" ->
                        pre?.running == true && st?.remoteStart == false
                    "lock" -> st?.lockState == "LOCKED"
                    "unlock" -> st?.lockState == "UNLOCKED"
                    else -> false
                }
                if (confirmed) {
                    return finish(ctx, vehicle, pollBearer, CommandOutcome(true, successText(vehicle, command)))
                }
            } catch (e: ApiException) {
                if (e.code == 401 && !refreshedBearer) {
                    refreshedBearer = true
                    try { pollBearer = tmcBearer(ctx) } catch (x: Exception) { }
                }
                // keep polling until deadline
            } catch (e: Exception) {
                // keep polling until deadline
            }
        }
        val outcome = if (sawPending) {
            CommandOutcome(false, "Command sent to ${vehicle.label} but not confirmed within 90 seconds. Check the car / Ford app.")
        } else {
            CommandOutcome(false, "Command sent to ${vehicle.label} but Ford gave no confirmation. Check the car / Ford app before retrying.")
        }
        return finish(ctx, vehicle, bearer, outcome)
    }

    /** One final snapshot after a command so state/shutoff are fresh. */
    private fun finish(ctx: Context, vehicle: Vehicle, bearer: String, outcome: CommandOutcome): CommandOutcome {
        try { fetchStateWithBearer(ctx, vehicle, bearer) } catch (e: Exception) { /* keep outcome */ }
        return outcome
    }

    fun verb(command: String): String = when (command) {
        "remoteStart" -> "start"
        "extendRemoteStart" -> "extend"
        "cancelRemoteStart" -> "stop"
        "lock" -> "lock"
        "unlock" -> "unlock"
        else -> command
    }

    private fun successText(v: Vehicle, command: String): String = when (command) {
        "remoteStart" -> "${v.label} started."
        "extendRemoteStart" -> "${v.label} run time extended."
        "cancelRemoteStart" -> "${v.label} stopped."
        "lock" -> "${v.label} locked."
        "unlock" -> "${v.label} unlocked."
        else -> "${v.label}: ${verb(command)} succeeded."
    }

    private fun fordError(res: HttpResult, v: Vehicle, command: String): String {
        val hint = when (res.code) {
            401, 403 -> "Authorization refused — sign in again, or this account may not be authorized for ${v.label}."
            404 -> "Ford doesn't recognize ${v.label} for remote commands — it may not be activated or equipped."
            429 -> "Ford is rate-limiting requests. Wait a few minutes before retrying."
            else -> "Ford returned HTTP ${res.code}."
        }
        return "Could not ${verb(command)} ${v.label}. $hint"
    }

    /** Recursively search JSON text for the command state's toState. */
    private fun findCommandState(json: String, stateKey: String, commandId: String?): String? {
        return try {
            val root = JSONObject(json)
            findIn(root, stateKey, commandId)
        } catch (e: Exception) {
            null
        }
    }

    private fun findIn(node: Any?, stateKey: String, commandId: String?): String? {
        when (node) {
            is JSONObject -> {
                val cmd = node.optJSONObject(stateKey)
                if (cmd != null) {
                    val idOk = commandId == null ||
                        cmd.optString("commandId").isBlank() ||
                        cmd.optString("commandId") == commandId
                    if (idOk) {
                        val value = cmd.optJSONObject("value")
                        val toState = value?.optString("toState")?.uppercase()
                        if (!toState.isNullOrBlank()) return toState
                    }
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val r = findIn(node.opt(keys.next()), stateKey, commandId)
                    if (r != null) return r
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    val r = findIn(node.opt(i), stateKey, commandId)
                    if (r != null) return r
                }
            }
        }
        return null
    }

    private fun ignitionOn(json: String): Boolean {
        return try {
            val root = JSONObject(json)
            var found = false
            fun walk(node: Any?) {
                if (found) return
                when (node) {
                    is JSONObject -> {
                        val ig = node.opt("ignitionStatus")
                        val v = when (ig) {
                            is JSONObject -> ig.optString("value")
                            is String -> ig
                            else -> ""
                        }.uppercase()
                        if (v == "ON" || v == "START") { found = true; return }
                        val keys = node.keys()
                        while (keys.hasNext()) walk(node.opt(keys.next()))
                    }
                    is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i))
                }
            }
            walk(root)
            found
        } catch (e: Exception) {
            false
        }
    }

    fun parseRedirectCode(url: String): String? {
        if (!url.startsWith(REDIRECT)) return null
        return Uri.parse(url).getQueryParameter("code")
    }
}
