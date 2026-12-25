package com.raymondzook.carremote

import android.content.Context
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Phone side of the Wear OS relay. Tokens never leave the phone: the
 * watch sends {vin, command} on /carremote/command, the phone executes
 * via CommandService and replies on /carremote/result. Vehicle list +
 * capabilities + cached state are published as a DataItem on
 * /carremote/state (on change/refresh and on watch /carremote/sync).
 */
object WearSync {
    const val PATH_COMMAND = "/carremote/command"
    const val PATH_RESULT = "/carremote/result"
    const val PATH_STATE = "/carremote/state"
    const val PATH_SYNC = "/carremote/sync"
    private val io = Executors.newSingleThreadExecutor()

    fun stateJson(ctx: Context): String {
        val arr = JSONArray()
        for (v in Store.vehicles(ctx)) {
            arr.put(JSONObject().apply {
                put("vin", v.vin); put("label", v.label); put("detail", v.detail)
                put("canStart", v.canRemoteStart); put("canLock", v.canRemoteLock)
                Store.state(ctx, v.vin)?.let { put("state", it.toJson()) }
                Store.lastResult(ctx, v.vin)?.let { put("lastResult", it) }
            })
        }
        return JSONObject().apply {
            put("signedIn", Store.signedIn(ctx))
            // v3.7 manual-start Stop/Extend hide setting, so the
            // watch hides them too.
            put("hideManualStopExtend", Store.hideManualStopExtend(ctx))
            put("ts", System.currentTimeMillis())
            put("vehicles", arr)
        }.toString()
    }

    fun publish(ctx: Context) {
        val app = ctx.applicationContext
        io.execute {
            try {
                val req = PutDataMapRequest.create(PATH_STATE).apply {
                    dataMap.putString("json", stateJson(app))
                    dataMap.putLong("ts", System.currentTimeMillis())
                    // Ford server image per car as a Data Layer Asset
                    // (processed/downscaled PNG, light backdrop keyed
                    // out) so the watch shows Ford's image too.
                    for (v in Store.vehicles(app)) {
                        val bmp = Store.vehicleBitmap(app, v.vin, maxWidth = 360)
                            ?: continue
                        val out = java.io.ByteArrayOutputStream()
                        bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                        val bytes = out.toByteArray()
                        if (bytes.size < 90_000) {
                            dataMap.putAsset(
                                "img_${v.vin.takeLast(6)}",
                                com.google.android.gms.wearable.Asset.createFromBytes(bytes)
                            )
                        }
                    }
                }.asPutDataRequest().setUrgent()
                Wearable.getDataClient(app).putDataItem(req)
            } catch (e: Exception) { /* no watch paired — fine */ }
        }
    }

    fun replyResult(ctx: Context, nodeId: String, success: Boolean, message: String, state: CarState?) {
        val app = ctx.applicationContext
        io.execute {
            try {
                val payload = JSONObject().apply {
                    put("success", success); put("message", message)
                    state?.let { put("state", it.toJson()) }
                    put("sync", JSONObject(stateJson(app)))
                }.toString()
                Wearable.getMessageClient(app)
                    .sendMessage(nodeId, PATH_RESULT, payload.toByteArray(Charsets.UTF_8))
            } catch (e: Exception) { /* watch unreachable; phone notification already posted */ }
        }
        publish(ctx)
    }

    @Volatile private var syncFetchInFlight = false

    /**
     * Watch app opened and asked for fresh state: publish cache instantly,
     * then fetch every car fresh (3s debounce only, matching phone app-open
     * refresh; in-flight guard prevents duplicate requests).
     */
    fun handleSyncRequest(ctx: Context) {
        publish(ctx)
        if (!Store.signedIn(ctx) || syncFetchInFlight) return
        syncFetchInFlight = true
        io.execute {
            try {
                var fetched = false
                for (v in Store.vehicles(ctx)) {
                    val st = Store.state(ctx, v.vin)
                    if (st == null || System.currentTimeMillis() - st.fetchedAt > 3_000) {
                        try { FordApi.fetchState(ctx, v); fetched = true } catch (e: Exception) { }
                    }
                }
                if (fetched) Surfaces.refresh(ctx, publishWear = true)
            } finally {
                syncFetchInFlight = false
            }
        }
    }
}

class WearListenerService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        when (event.path) {
            WearSync.PATH_COMMAND -> {
                try {
                    val o = JSONObject(String(event.data, Charsets.UTF_8))
                    val vin = o.optString("vin")
                    val command = o.optString("command")
                    if (vin.isBlank() || command.isBlank()) {
                        WearSync.replyResult(this, event.sourceNodeId, false, "Bad command from watch.", null)
                        return
                    }
                    if (!Store.signedIn(this)) {
                        WearSync.replyResult(
                            this, event.sourceNodeId, false,
                            "Phone is signed out of Ford. Open Car Remote on the phone and sign in.", null
                        )
                        return
                    }
                    CommandService.start(
                        this, vin, command, source = "wear", replyNode = event.sourceNodeId
                    )
                } catch (e: Exception) {
                    WearSync.replyResult(this, event.sourceNodeId, false, "Could not read watch command.", null)
                }
            }
            WearSync.PATH_SYNC -> WearSync.handleSyncRequest(this)
        }
    }
}
