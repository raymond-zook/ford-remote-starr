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
 * Wear tile: one-tap Start (or Extend while running) for the default
 * remote-start-capable car, with live state/countdown text from the
 * phone-synced cache. Tap launches TileActionActivity on the watch,
 * which messages the phone via the same relay as the watch app.
 * If no car supports remote start, the tile shows state and opens
 * the watch app instead — no start is offered.
 */
class CarTileService : TileService() {

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest
    ): ListenableFuture<TileBuilders.Tile> {
        val vehicle = WearStore.defaultStartVehicle(this)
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
                    else "No remote-start car\n${anyVehicle.label}: " +
                        if (anyVehicle.running) "running" else "off",
                    14f, 0xFFB0BEC5.toInt()
                )
            )
            column.addContent(button("Open app", 0xFF37474F.toInt(), null, null))
        } else {
            val running = vehicle.running
            // Manually started + hide setting (synced from phone):
            // no Extend button — Ford can't extend a manual ignition.
            val hideStopExtend = WearStore.hideStopExtend(this, vehicle)
            column.addContent(
                LayoutElementBuilders.Image.Builder()
                    .setResourceId(
                        if (vehicle.label.contains("Mustang", true) ||
                            vehicle.detail.contains("Mustang", true)
                        ) "mustang" else "escape"
                    )
                    .setWidth(dp(118f))
                    .setHeight(dp(50f))
                    .setContentScaleMode(
                        LayoutElementBuilders.CONTENT_SCALE_MODE_FIT
                    )
                    .build()
            )
            column.addContent(text(vehicle.label, 20f, 0xFFECEFF1.toInt(), bold = true))
            column.addContent(
                text(
                    when {
                        hideStopExtend -> "Manually started"
                        vehicle.remoteStartActive ->
                            "Running · off in ${WFmt.countdown(vehicle.shutoffRemainingMs())}"
                        running -> "Running"
                        vehicle.lockState == "LOCKED" -> "Off · Locked"
                        vehicle.lockState == "UNLOCKED" -> "Off · Unlocked"
                        else -> "Off"
                    } + (vehicle.fuelPct?.let { " · fuel ${it.toInt()}%" } ?: ""),
                    14f,
                    if (running) 0xFFA5D6A7.toInt() else 0xFFB0BEC5.toInt()
                )
            )
            column.addContent(
                if (hideStopExtend) button("Open app", 0xFF37474F.toInt(), null, null)
                else button(
                    if (running) "+ Extend" else "▶ Start ${vehicle.label}",
                    if (running) 0xFF1565C0.toInt() else 0xFF2E7D32.toInt(),
                    vehicle.vin,
                    if (running) "extendRemoteStart" else "remoteStart"
                )
            )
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
        label: String, color: Int, vin: String?, command: String?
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
            .setId("tile_action")
            .setOnClick(
                ActionBuilders.LaunchAction.Builder()
                    .setAndroidActivity(activity.build())
                    .build()
            )
            .build()
        return LayoutElementBuilders.Box.Builder()
            .setWidth(dp(150f))
            .setHeight(dp(52f))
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
                                    .setRadius(dp(26f))
                                    .build()
                            )
                            .build()
                    )
                    .build()
            )
            .addContent(text(label, 16f, 0xFFFFFFFF.toInt(), bold = true))
            .build()
    }

    companion object {
        private const val RESOURCES_VERSION = "2"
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

        Wearable.getMessageClient(this).addListener(this)
        WearRelay.sendCommand(this, vin, command) { error ->
            runOnUiThread {
                ring.mode = WearRingView.Mode.CROSS
                status.text = error
            }
        }
        // Don't hang forever if the phone never replies.
        handler.postDelayed({
            if (ring.mode == WearRingView.Mode.SPINNING) {
                ring.mode = WearRingView.Mode.CROSS
                status.text = "No reply from phone yet. Check the phone notification / Ford app."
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
        else -> command
    }
}
