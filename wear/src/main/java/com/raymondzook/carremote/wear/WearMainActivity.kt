package com.raymondzook.carremote.wear

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.wear.ambient.AmbientModeSupport
import androidx.wear.tiles.TileService
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject
import kotlin.math.min

/** Small spinner/check view for command feedback on the watch. */
class WearRingView(ctx: android.content.Context) : View(ctx) {
    enum class Mode { IDLE, SPINNING, CHECK, CROSS }
    var mode: Mode = Mode.IDLE
        set(v) {
            field = v
            if (v == Mode.SPINNING) startSpin() else { spin?.cancel(); invalidate() }
        }
    private var angle = 0f
    private var spin: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private fun animEnabled(): Boolean = try {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    } catch (e: Exception) { true }
    private fun startSpin() {
        if (!animEnabled()) { invalidate(); return }
        spin?.cancel()
        spin = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 900; repeatCount = ValueAnimator.INFINITE
            addUpdateListener { angle = it.animatedValue as Float; invalidate() }
            start()
        }
    }
    override fun onDetachedFromWindow() { spin?.cancel(); super.onDetachedFromWindow() }
    override fun onDraw(c: Canvas) {
        val stroke = min(width, height) * 0.11f
        paint.strokeWidth = stroke
        val inset = stroke / 2 + 2
        val rect = RectF(inset, inset, width - inset, height - inset)
        when (mode) {
            Mode.IDLE -> { paint.color = 0xFF263645.toInt(); c.drawArc(rect, 0f, 360f, false, paint) }
            Mode.SPINNING -> {
                paint.color = 0xFF263645.toInt(); c.drawArc(rect, 0f, 360f, false, paint)
                paint.color = 0xFF4FC3F7.toInt(); c.drawArc(rect, angle, 115f, false, paint)
            }
            Mode.CHECK, Mode.CROSS -> {
                val ok = mode == Mode.CHECK
                paint.color = if (ok) 0xFF66BB6A.toInt() else 0xFFEF5350.toInt()
                c.drawArc(rect, 0f, 360f, false, paint)
                val cx = width / 2f; val cy = height / 2f; val r = min(width, height) * 0.2f
                if (ok) {
                    val p = Path()
                    p.moveTo(cx - r, cy); p.lineTo(cx - r * 0.25f, cy + r * 0.75f)
                    p.lineTo(cx + r, cy - r * 0.8f)
                    c.drawPath(p, paint)
                } else {
                    c.drawLine(cx - r * 0.7f, cy - r * 0.7f, cx + r * 0.7f, cy + r * 0.7f, paint)
                    c.drawLine(cx + r * 0.7f, cy - r * 0.7f, cx - r * 0.7f, cy + r * 0.7f, paint)
                }
            }
        }
    }
}

class WearMainActivity : androidx.fragment.app.FragmentActivity(), MessageClient.OnMessageReceivedListener,
    DataClient.OnDataChangedListener, AmbientModeSupport.AmbientCallbackProvider {

    private lateinit var root: LinearLayout
    private lateinit var scroll: ScrollView
    private var selectedVin: String? = null
    private var statusOverride: String? = null
    private var ringMode = WearRingView.Mode.IDLE
    private var ambient = false
    private val handler = Handler(Looper.getMainLooper())
    private var countdownView: TextView? = null

    private val ticker = object : Runnable {
        override fun run() {
            val v = current()
            if (v?.remoteStartActive == true && !ambient) {
                countdownView?.text = countdownText(v)
            }
            handler.postDelayed(this, 1000)
        }
    }

    override fun getAmbientCallback(): AmbientModeSupport.AmbientCallback =
        object : AmbientModeSupport.AmbientCallback() {
            override fun onEnterAmbient(ambientDetails: Bundle?) {
                ambient = true
                root.alpha = 0.55f // dim, static
                render()
            }
            override fun onUpdateAmbient() { render() }
            override fun onExitAmbient() {
                ambient = false
                root.alpha = 1f
                render()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AmbientModeSupport.attach(this)
        scroll = ScrollView(this).apply { isFocusable = true; isFocusableInTouchMode = true }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            // Inset for round displays.
            setPadding(36, 30, 36, 44)
        }
        scroll.addView(root)
        setContentView(scroll)
        render()
    }

    override fun onResume() {
        super.onResume()
        Wearable.getMessageClient(this).addListener(this)
        Wearable.getDataClient(this).addListener(this)
        handler.post(ticker)
        WearRelay.requestSync(this)
        render()
    }

    override fun onPause() {
        super.onPause()
        Wearable.getMessageClient(this).removeListener(this)
        Wearable.getDataClient(this).removeListener(this)
        handler.removeCallbacks(ticker)
    }

    // Rotary crown scrolling.
    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_SCROLL &&
            event.isFromSource(android.view.InputDevice.SOURCE_ROTARY_ENCODER)
        ) {
            val delta = -event.getAxisValue(MotionEvent.AXIS_SCROLL) * 60
            scroll.smoothScrollBy(0, delta.toInt())
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    override fun onMessageReceived(event: MessageEvent) {
        if (event.path != WearRelay.PATH_RESULT) return
        try {
            val o = JSONObject(String(event.data, Charsets.UTF_8))
            o.optJSONObject("sync")?.let { WearStore.save(this, it.toString()) }
            val ok = o.optBoolean("success")
            statusOverride = o.optString("message")
            ringMode = if (ok) WearRingView.Mode.CHECK else WearRingView.Mode.CROSS
            TileService.getUpdater(this).requestUpdate(CarTileService::class.java)
            runOnUiThread {
                render()
                if (!ok) shake(root)
                handler.postDelayed({
                    ringMode = WearRingView.Mode.IDLE
                    statusOverride = null
                    render()
                }, 6000)
            }
        } catch (e: Exception) { /* ignore malformed */ }
    }

    override fun onDataChanged(events: DataEventBuffer) {
        for (event in events) {
            if (event.type == DataEvent.TYPE_CHANGED &&
                event.dataItem.uri.path == WearRelay.PATH_STATE
            ) {
                val dataMap = DataMapItem.fromDataItem(event.dataItem).dataMap
                val json = dataMap.getString("json")
                if (json != null) {
                    WearStore.save(this, json)
                    TileService.getUpdater(this).requestUpdate(CarTileService::class.java)
                    runOnUiThread { render() }
                }
                // Ford server images arrive as Assets img_<vinLast6>.
                for (key in dataMap.keySet()) {
                    if (!key.startsWith("img_")) continue
                    val asset = dataMap.getAsset(key) ?: continue
                    val vinSuffix = key.removePrefix("img_")
                    Wearable.getDataClient(this).getFdForAsset(asset)
                        .addOnSuccessListener { fd ->
                            Thread {
                                try {
                                    val bytes = fd.inputStream.use { it.readBytes() }
                                    if (bytes.isNotEmpty()) {
                                        java.io.File(filesDir, "vehicle_$vinSuffix.png")
                                            .writeBytes(bytes)
                                        runOnUiThread { render() }
                                    }
                                } catch (e: Exception) { /* sketch fallback */ }
                            }.start()
                        }
                }
            }
        }
    }

    private fun current(): WearVehicle? {
        val vehicles = WearStore.vehicles(this)
        return vehicles.firstOrNull { it.vin == selectedVin }
            ?: vehicles.firstOrNull { it.canStart }
            ?: vehicles.firstOrNull()
    }

    private fun countdownText(v: WearVehicle): String =
        "Off in ${WFmt.countdown(v.shutoffRemainingMs())} · ${WFmt.clock(v.shutoffAt!!)}" +
            if (v.shutoffEstimated) " (est.)" else ""

    private fun shake(v: View) {
        v.animate().translationX(10f).setDuration(45).withEndAction {
            v.animate().translationX(-8f).setDuration(45).withEndAction {
                v.animate().translationX(0f).setDuration(55).start()
            }.start()
        }.start()
    }

    private fun text(s: String, size: Float, color: Int = 0xFFFFFFFF.toInt(), bold: Boolean = false) =
        TextView(this).apply {
            text = s; textSize = size; setTextColor(color)
            gravity = Gravity.CENTER
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 4, 0, 4)
        }

    private fun bigButton(label: String, color: Int, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label; textSize = 17f; minHeight = 62
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable().apply {
                cornerRadius = 31f; setColor((color and 0x00FFFFFF) or 0xB3000000.toInt()); setStroke(2, 0x5981D4FA)
            }
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, 6, 0, 6) }
            setOnClickListener { onClick() }
        }

    private fun render() {
        if (!::root.isInitialized) return
        root.removeAllViews()
        countdownView = null
        root.addView(text("Car Remote", 19f, bold = true))
        val vehicles = WearStore.vehicles(this)
        if (vehicles.isEmpty()) {
            root.addView(text(
                if (WearStore.signedIn(this))
                    "No cars synced yet.\nOpen Car Remote on the phone and refresh the garage."
                else
                    "Phone signed out or not synced.\nOpen Car Remote on the phone, sign in to Ford, then come back.",
                14f, 0xFF81D4FA.toInt()
            ))
            root.addView(bigButton("⟳ Sync", 0xFF37474F.toInt()) {
                statusOverride = "Syncing…"
                WearRelay.requestSync(this)
                render()
            })
            return
        }
        val v = current() ?: return
        selectedVin = v.vin

        // Car picker
        if (vehicles.size > 1 && !ambient) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER
            }
            for (car in vehicles) {
                row.addView(Button(this).apply {
                    text = car.label; textSize = 14f; minHeight = 48
                    setTextColor(0xFFFFFFFF.toInt())
                    background = GradientDrawable().apply {
                        cornerRadius = 24f
                        setColor(if (car.vin == v.vin) 0xB31E3A5A.toInt() else 0x80121E2E.toInt())
                        setStroke(2, 0x5981D4FA)
                    }
                    stateListAnimator = null
                    layoutParams = LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                    ).apply { setMargins(4, 6, 4, 6) }
                    setOnClickListener {
                        selectedVin = car.vin
                        statusOverride = null
                        ringMode = WearRingView.Mode.IDLE
                        render()
                    }
                })
            }
            root.addView(row)
        } else {
            root.addView(text(v.label, 20f, bold = true))
        }

        // Ford server image (synced from phone) > Raymond's silhouette
        // art (same as phone shortcuts, v3.9) > generated sketch art
        // (blue Escape / red Mustang) > traced vector fallback.
        root.addView(android.widget.ImageView(this).apply {
            val mustang = v.label.contains("Mustang", true) ||
                v.detail.contains("Mustang", true)
            val fordBmp = WearStore.vehicleBitmap(this@WearMainActivity, v.vin)
            val silhouetteId = resources.getIdentifier(
                if (mustang) "shortcut_mustang" else "shortcut_escape",
                "drawable", packageName
            )
            val artId = resources.getIdentifier(
                if (mustang) "car_mustang_art" else "car_escape_art",
                "drawable", packageName
            )
            when {
                fordBmp != null -> setImageBitmap(fordBmp)
                silhouetteId != 0 -> setImageResource(silhouetteId)
                artId != 0 -> setImageResource(artId)
                else -> setImageResource(
                    if (mustang) R.drawable.ic_car_mustang else R.drawable.ic_car_escape
                )
            }
            layoutParams = LinearLayout.LayoutParams(190, 79).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            contentDescription = v.label
        })

        val hideStopExtend = WearStore.hideStopExtend(this, v)
        val stateText = when {
            hideStopExtend -> "● Manually started"
            v.running && v.remoteStartActive -> "● Running · remote start"
            v.running -> "● Running"
            v.lockState == "LOCKED" -> "● Off · Locked"
            v.lockState == "UNLOCKED" -> "● Off · Unlocked"
            v.lockState == "PARTLY" -> "● Off · Partly locked"
            else -> "● Off"
        }
        root.addView(text(
            stateText, 16f,
            if (v.running) 0xFF66BB6A.toInt() else 0xFFB0BEC5.toInt(), bold = true
        ))
        if (v.remoteStartActive) {
            val cd = text(countdownText(v), 16f, 0xFFA5D6A7.toInt(), bold = true)
            countdownView = cd
            root.addView(cd)
        }
        root.addView(text(
            "Fuel ${v.fuelPct?.let { "${it.toInt()}%" } ?: "—"}" +
                (v.rangeMi?.let { " · ${it.toInt()} mi" } ?: "") +
                "\n${WFmt.age(v.fetchedAt)}",
            13f, 0xFF90A4AE.toInt()
        ))

        if (ambient) return // dim static state only in ambient

        val ring = WearRingView(this).apply {
            layoutParams = LinearLayout.LayoutParams(54, 54).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setMargins(0, 8, 0, 2)
            }
            mode = ringMode
            contentDescription = "Command progress"
        }
        root.addView(ring)
        statusOverride?.let {
            root.addView(text(it, 13f, 0xFFBBDEFB.toInt()))
        }

        // Capability gating: unsupported controls are not shown.
        if (v.canStart) {
            if (v.running && hideStopExtend) {
                root.addView(text(
                    "Manually started — Ford can't stop/extend it remotely.",
                    13f, 0xFF81D4FA.toInt()
                ))
            } else if (v.running) {
                root.addView(bigButton("+ Extend", 0xFF1565C0.toInt()) {
                    send(v, "extendRemoteStart")
                })
                root.addView(bigButton("■ Stop", 0xFF455A64.toInt()) {
                    send(v, "cancelRemoteStart")
                })
            } else {
                root.addView(bigButton("▶ Start ${v.label}", 0xFF2E7D32.toInt()) {
                    send(v, "remoteStart")
                })
            }
        } else {
            root.addView(text("Remote start not available for this car.", 13f, 0xFF81D4FA.toInt()))
        }
        if (v.canLock) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(Button(this).apply {
                text = "Lock"; textSize = 15f; minHeight = 54
                setTextColor(0xFFFFFFFF.toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 27f; setColor(0xFF283593.toInt())
                }
                stateListAnimator = null
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(0, 6, 5, 6) }
                setOnClickListener { send(v, "lock") }
            })
            row.addView(Button(this).apply {
                text = "Unlock"; textSize = 15f; minHeight = 54
                setTextColor(0xFFFFFFFF.toInt())
                background = GradientDrawable().apply {
                    cornerRadius = 27f; setColor(0xFF37474F.toInt())
                }
                stateListAnimator = null
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(5, 6, 0, 6) }
                setOnClickListener { send(v, "unlock") }
            })
            root.addView(row)
        }
        root.addView(bigButton("⟳ Refresh", 0xFF263238.toInt()) {
            statusOverride = "Syncing with phone…"
            WearRelay.requestSync(this)
            render()
        })
        v.lastResult?.let {
            root.addView(text("Last: $it", 11f, 0xFF78909C.toInt()))
        }
    }

    private fun send(v: WearVehicle, command: String) {
        ringMode = WearRingView.Mode.SPINNING
        statusOverride = "Sending to phone…"
        render()
        WearRelay.sendCommand(this, v.vin, command) { error ->
            runOnUiThread {
                ringMode = WearRingView.Mode.CROSS
                statusOverride = error
                render()
                shake(root)
            }
        }
    }
}
