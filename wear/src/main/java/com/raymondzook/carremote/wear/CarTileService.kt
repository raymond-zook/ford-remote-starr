package com.raymondzook.carremote.wear

import android.app.Activity
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.concurrent.futures.CallbackToFutureAdapter
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.DimensionBuilders.wrap
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import androidx.wear.protolayout.TimelineBuilders
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.common.util.concurrent.ListenableFuture
import org.json.JSONObject

/**
 * Wear tile (v4.0 shortcuts grid — the closest third-party surface
 * to Samsung's system-only watch quick panel, which has no API):
 * one-tap Start/Extend, Stop (only while remote-started), Lock and
 * Unlock for the default remote-start-capable car (else the first
 * lockable car, lock/unlock only), with silhouette art and live
 * state/countdown from the phone-synced cache. Capability gating is
 * identical to the watch app: no Start/Stop/Extend without
 * remoteStart, no Lock/Unlock without remoteLock, and Stop/Extend
 * hidden for a manually started car when that setting is on.
 * Taps launch TileActionActivity, which messages the phone via the
 * same relay as the watch app and shows sending/result.
 */
class CarTileService : TileService() {

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest
    ): ListenableFuture<TileBuilders.Tile> {
        val vehicle = WearStore.defaultStartVehicle(this)
            ?: WearStore.vehicles(this).firstOrNull { it.canLock }
        val anyVehicle = WearStore.vehicles(this).firstOrNull()
        val layout = buildLayout(vehicle, anyVehicle)
        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(layout))
            .setFreshnessIntervalMillis(60_000)
            .build()
        return CallbackToFutureAdapter.getFuture { completer ->
            completer.set(tile)
            "car-tile"
        }
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest
    ): ListenableFuture<ResourceBuilders.Resources> {
        // v3.9: Raymond's silhouette art, same as the phone shortcuts.
        fun image(resId: Int) = ResourceBuilders.ImageResource.Builder()
            .setAndroidResourceByResId(
                ResourceBuilders.AndroidImageResourceByResId.Builder()
                    .setResourceId(resId).build()
            ).build()
        val resources = ResourceBuilders.Resources.Builder()
            .setVersion(RESOURCES_VERSION)
            .addIdToImageMapping("escape", image(R.drawable.shortcut_escape))
            .addIdToImageMapping("mustang", image(R.drawable.shortcut_mustang))
            .build()
        return CallbackToFutureAdapter.getFuture { completer ->
            completer.set(resources)
            "car-tile-resources"
        }
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) =
        LayoutElementBuilders.Text.Builder()
            .setText(s)
            .setMaxLines(2)
            .setFontStyle(
                LayoutElementBuilders.FontStyle.Builder()
                    .setSize(sp(size))
                    .setColor(argb(color))
                    .setWeight(
                        if (bold) LayoutElementBuilders.FONT_WEIGHT_BOLD
                        else LayoutElementBuilders.FONT_WEIGHT_NORMAL
                    )
                    .build()
            )
            .build()

    private fun buildLayout(
        vehicle: WearVehicle?, anyVehicle: WearVehicle?
    ): LayoutElementBuilders.LayoutElement {
        val column = LayoutElementBuilders.Column.Builder()
            .setWidth(expand())
            .setHeight(wrap())
            .setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER)

        if (vehicle == null) {
            column.addContent(text("Car Remote", 18f, 0xFFECEFF1.toInt(), bold = true))
            column.addContent(
                text(
                    if (anyVehicle == null) "Open the phone app to sync"
                    else "${anyVehicle.label}: " +
                        if (anyVehicle.running) "running" else "off",
                    14f, 0xFFB0BEC5.toInt()
                )
            )
            column.addContent(button("Open app", 0xFF37474F.toInt(), null, null, wide = true))
        } else {
            val running = vehicle.running
            // Manually started + hide setting (synced from phone):
            // no Stop/Extend — Ford can't touch a manual ignition.
            val hideStopExtend = WearStore.hideStopExtend(this, vehicle)
            column.addContent(
                LayoutElementBuilders.Image.Builder()
                    .setResourceId(
                        if (vehicle.label.contains("Mustang", true) ||
                            vehicle.detail.contains("Mustang", true)
                        ) "mustang" else "escape"
                    )
                    .setWidth(dp(82f))
                    .setHeight(dp(35f))
                    .setContentScaleMode(
                        LayoutElementBuilders.CONTENT_SCALE_MODE_FIT
                    )
                    .build()
            )
            column.addContent(text(vehicle.label, 17f, 0xFFECEFF1.toInt(), bold = true))
            column.addContent(
                text(
                    when {
                        hideStopExtend -> "Manually started"
                        vehicle.remoteStartActive ->
                            "Running · off in ${WFmt.countdown(vehicle.shutoffRemainingMs())}"
                        running -> "Running"
                        vehicle.lockState == "LOCKED" -> "Off · Locked"
                        vehicle.lockState == "UNLOCKED" -> "Off · Unlocked"
                        vehicle.lockState == "PARTLY" -> "Off · Partly locked"
                        else -> "Off"
                    } + (vehicle.fuelPct?.let { " · fuel ${it.toInt()}%" } ?: ""),
                    12f,
                    if (running) 0xFFA5D6A7.toInt() else 0xFFB0BEC5.toInt()
                )
            )
            // Shortcuts grid (v4.0), capability-gated like the
            // watch app. Stop only while remote-started; Extend
            // shows while running unless the manually-started hide
            // setting suppresses it.
            val cells = mutableListOf<LayoutElementBuilders.LayoutElement>()
            if (vehicle.canStart && !hideStopExtend) {
                if (running) {
                    cells += button(
                        "+ Extend", 0xFF1565C0.toInt(),
                        vehicle.vin, "extendRemoteStart"
                    )
                    if (vehicle.remoteStartActive) {
                        cells += button(
                            "■ Stop", 0xFF455A64.toInt(),
                            vehicle.vin, "cancelRemoteStart"
                        )
                    }
                } else {
                    cells += button(
                        "▶ Start", 0xFF2E7D32.toInt(),
                        vehicle.vin, "remoteStart"
                    )
                }
            }
            if (vehicle.canLock) {
                cells += button("Lock", 0xFF283593.toInt(), vehicle.vin, "lock")
                cells += button("Unlock", 0xFF37474F.toInt(), vehicle.vin, "unlock")
            }
            if (cells.isEmpty()) {
                cells += button("Open app", 0xFF37474F.toInt(), null, null, wide = true)
            }
            // Two per row; a lone trailing cell stays half-width so
            // the grid doesn't jump around between states.
            for (rowCells in cells.chunked(2)) {
                val row = LayoutElementBuilders.Row.Builder()
                    .setWidth(wrap())
                    .setHeight(wrap())
                rowCells.forEachIndexed { i, cell ->
                    if (i > 0) {
                        row.addContent(
                            LayoutElementBuilders.Spacer.Builder()
                                .setWidth(dp(6f)).setHeight(dp(1f)).build()
                        )
                    }
                    row.addContent(cell)
                }
                column.addContent(row.build())
                column.addContent(
                    LayoutElementBuilders.Spacer.Builder()
                        .setWidth(dp(1f)).setHeight(dp(5f)).build()
                )
            }
            column.addContent(text(WFmt.age(vehicle.fetchedAt), 11f, 0xFF78909C.toInt()))
        }

        return LayoutElementBuilders.Box.Builder()
            .setWidth(expand())
            .setHeight(expand())
            .setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(argb(0xFF0D1620.toInt()))
                            .build()
                    )
                    .build()
            )
            .addContent(column.build())
            .build()
    }

    private fun button(
        label: String, color: Int, vin: String?, command: String?,
        wide: Boolean = false
    ): LayoutElementBuilders.LayoutElement {
        val activity = ActionBuilders.AndroidActivity.Builder()
            .setPackageName(packageName)
            .setClassName(TileActionActivity::class.java.name)
        if (vin != null && command != null) {
            activity.addKeyToExtraMapping(
                "vin", ActionBuilders.AndroidStringExtra.Builder().setValue(vin).build()
            )
            activity.addKeyToExtraMapping(
                "command", ActionBuilders.AndroidStringExtra.Builder().setValue(command).build()
            )
        }
        val clickable = ModifiersBuilders.Clickable.Builder()
            .setId("tile_${command ?: "open"}")
            .setOnClick(
                ActionBuilders.LaunchAction.Builder()
                    .setAndroidActivity(activity.build())
                    .build()
            )
            .build()
        return LayoutElementBuilders.Box.Builder()
            .setWidth(dp(if (wide) 150f else 88f))
            .setHeight(dp(if (wide) 52f else 42f))
            .setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(LayoutElementBuilders.VERTICAL_ALIGN_CENTER)
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setClickable(clickable)
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(argb(color))
                            .setCorner(
                                ModifiersBuilders.Corner.Builder()
                                    .setRadius(dp(if (wide) 26f else 22f))
                                    .build()
                            )
                            .build()
                    )
                    .build()
            )
            .addContent(
                text(label, if (wide) 16f else 14f, 0xFFFFFFFF.toInt(), bold = true)
            )
            .build()
    }

    companion object {
        private const val RESOURCES_VERSION = "3"
    }
}

/**
 * Launched by tile tap: sends the command to the phone via the relay
 * and shows sending/result. With no command extras it just opens the
 * watch app UI.
 */
class TileActionActivity : Activity(), MessageClient.OnMessageReceivedListener {
    private lateinit var status: TextView
    private lateinit var ring: WearRingView
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val vin = intent?.getStringExtra("vin")
        val command = intent?.getStringExtra("command")
        if (vin.isNullOrBlank() || command.isNullOrBlank()) {
            startActivity(
                android.content.Intent(this, WearMainActivity::class.java)
            )
            finish()
            return
        }
        val vehicle = WearStore.vehicles(this).firstOrNull { it.vin == vin }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(36, 30, 36, 40)
        }
        ring = WearRingView(this).apply {
            layoutParams = LinearLayout.LayoutParams(64, 64).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            mode = WearRingView.Mode.SPINNING
            contentDescription = "Sending command"
        }
        root.addView(ring)
        status = TextView(this).apply {
            text = "Sending ${verb(command)} to ${vehicle?.label ?: "car"} via phone…"
            textSize = 15f
            setTextColor(0xFFECEFF1.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 14, 0, 14)
        }
        root.addView(status)
        root.addView(Button(this).apply {
            text = "Done"; textSize = 15f; minHeight = 52
            setTypeface(typeface, Typeface.BOLD)
            setOnClickListener { finish() }
        })
        setContentView(root)

        WearHaptics.tap(this)
        Wearable.getMessageClient(this).addListener(this)
        WearRelay.sendCommand(this, vin, command) { error ->
            runOnUiThread {
                ring.mode = WearRingView.Mode.CROSS
                status.text = error
                WearHaptics.failure(this)
            }
        }
        // Don't hang forever if the phone never replies.
        handler.postDelayed({
            if (ring.mode == WearRingView.Mode.SPINNING) {
                ring.mode = WearRingView.Mode.CROSS
                status.text = "No reply from phone yet. Check the phone notification / Ford app."
                WearHaptics.failure(this)
            }
        }, 100_000)
    }

    override fun onDestroy() {
        Wearable.getMessageClient(this).removeListener(this)
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != WearRelay.PATH_RESULT) return
        try {
            val o = JSONObject(String(event.data, Charsets.UTF_8))
            o.optJSONObject("sync")?.let { WearStore.save(this, it.toString()) }
            val ok = o.optBoolean("success")
            TileService.getUpdater(this).requestUpdate(CarTileService::class.java)
            if (ok) WearHaptics.success(this) else WearHaptics.failure(this)
            runOnUiThread {
                ring.mode = if (ok) WearRingView.Mode.CHECK else WearRingView.Mode.CROSS
                status.text = o.optString("message")
            }
        } catch (e: Exception) { /* ignore */ }
    }

    private fun verb(command: String): String = when (command) {
        "remoteStart" -> "start"
        "extendRemoteStart" -> "extend"
        "cancelRemoteStart" -> "stop"
        "lock" -> "lock"
        "unlock" -> "unlock"
        else -> command
    }
}
