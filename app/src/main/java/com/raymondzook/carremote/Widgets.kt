package com.raymondzook.carremote

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.TextView
import java.util.concurrent.Executors

/**
 * Four home-screen widgets. RemoteViews can't run real animations, so
 * feedback is: immediate "Sending…" state on tap, then scheduled
 * RemoteViews updates every ~700ms with a rotating-arc bitmap frame
 * while the command is in flight, green check / red failure state,
 * settling back after ~4s. updatePeriodMillis=0: widgets never fetch
 * Ford on a timer (account-lock risk) — they redraw from cache on app
 * state changes, command results, the 30s countdown tick while a car
 * is remote-started, and manual ⟳ taps (throttled).
 */
object Widgets {
    private val handler = Handler(Looper.getMainLooper())
    private var frame = 0
    private var animating = false

    fun updateAll(ctx: Context) {
        val app = ctx.applicationContext
        val mgr = AppWidgetManager.getInstance(app)
        for (cls in listOf(
            EscapeWidget::class.java, MustangWidget::class.java,
            GarageWidget::class.java, QuickStartWidget::class.java
        )) {
            val ids = mgr.getAppWidgetIds(ComponentName(app, cls))
            for (id in ids) {
                try { mgr.updateAppWidget(id, build(app, cls, id)) } catch (e: Exception) { }
            }
        }
    }

    fun animateFeedback(ctx: Context) {
        if (animating) return
        animating = true
        val app = ctx.applicationContext
        handler.post(object : Runnable {
            override fun run() {
                val anyInFlight = Store.vehicles(app).any {
                    val p = Store.widgetPhase(app, it.vin)?.first
                    p == "sending" || p == "waiting"
                }
                if (!anyInFlight) { animating = false; return }
                frame++
                updateAll(app)
                handler.postDelayed(this, 700)
            }
        })
    }

    fun schedulePhaseClear(ctx: Context, vin: String) {
        val app = ctx.applicationContext
        handler.postDelayed({
            val p = Store.widgetPhase(app, vin)
            if (p != null && (p.first == "success" || p.first == "failure") &&
                System.currentTimeMillis() - p.third >= 3500
            ) {
                Store.clearWidgetPhase(app, vin)
                updateAll(app)
            }
        }, 4200)
    }

    fun vehicleFor(ctx: Context, label: String, index: Int): Vehicle? {
        val vehicles = Store.vehicles(ctx)
        return vehicles.firstOrNull { it.label.contains(label, true) || it.detail.contains(label, true) }
            ?: vehicles.getOrNull(index)
    }

    fun build(ctx: Context, cls: Class<*>, widgetId: Int): RemoteViews = when (cls) {
        EscapeWidget::class.java -> carWidget(ctx, vehicleFor(ctx, "Escape", 0), true)
        MustangWidget::class.java -> carWidget(ctx, vehicleFor(ctx, "Mustang", 1), false)
        GarageWidget::class.java -> garageWidget(ctx)
        else -> quickWidget(ctx, widgetId)
    }

    // ---------- shared bits ----------
    private fun action(ctx: Context, vin: String, command: String, req: Int): PendingIntent {
        val intent = Intent(ctx, WidgetActionReceiver::class.java).apply {
            action = "com.raymondzook.carremote.WIDGET_ACTION"
            putExtra("vin", vin); putExtra("command", command)
        }
        return PendingIntent.getBroadcast(
            ctx, req, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun openApp(ctx: Context, req: Int): PendingIntent =
        PendingIntent.getActivity(
            ctx, req,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun pill(rv: RemoteViews, id: Int, vehicle: Vehicle?, st: CarState?) {
        val phase = vehicle?.let { Store.widgetPhase(rvContext, it.vin) }
        val (text, bg) = when {
            vehicle == null -> "Sign in" to R.drawable.bg_pill_warn
            phase?.first == "sending" || phase?.first == "waiting" ->
                "◌ Sending…" to R.drawable.bg_pill_sending
            phase?.first == "success" -> "✓ Done" to R.drawable.bg_pill_running
            phase?.first == "failure" -> "✗ Failed" to R.drawable.bg_pill_fail
            st?.running == true -> "● Running" to R.drawable.bg_pill_running
            st?.lockState == "LOCKED" -> "● Off · Locked" to R.drawable.bg_pill_off
            st?.lockState == "UNLOCKED" -> "● Off · Unlocked" to R.drawable.bg_pill_warn
            st?.lockState == "PARTLY" -> "● Off · Partly locked" to R.drawable.bg_pill_warn
            else -> "● Off" to R.drawable.bg_pill_off
        }
        rv.setTextViewText(id, text)
        rv.setInt(id, "setBackgroundResource", bg)
    }

    // Context stashed for pill() phase lookup during build.
    private lateinit var rvContext: Context

    private fun feedback(rv: RemoteViews, spinnerId: Int, textId: Int, vehicle: Vehicle?) {
        val phase = vehicle?.let { Store.widgetPhase(rvContext, it.vin) }
        when (phase?.first) {
            "sending", "waiting" -> {
                rv.setViewVisibility(spinnerId, View.VISIBLE)
                rv.setImageViewBitmap(spinnerId, spinnerBitmap(frame * 45f))
                rv.setTextViewText(textId, phase.second)
            }
            "success" -> {
                rv.setViewVisibility(spinnerId, View.VISIBLE)
                rv.setImageViewBitmap(spinnerId, resultBitmap(true))
                rv.setTextViewText(textId, phase.second)
            }
            "failure" -> {
                rv.setViewVisibility(spinnerId, View.VISIBLE)
                rv.setImageViewBitmap(spinnerId, resultBitmap(false))
                rv.setTextViewText(textId, phase.second)
            }
            else -> {
                rv.setViewVisibility(spinnerId, View.GONE)
                rv.setTextViewText(textId, "")
            }
        }
    }

    fun spinnerBitmap(angle: Float): Bitmap {
        val bmp = Bitmap.createBitmap(66, 66, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 9f; strokeCap = Paint.Cap.ROUND
        }
        p.color = 0xFF37474F.toInt()
        c.drawArc(RectF(8f, 8f, 58f, 58f), 0f, 360f, false, p)
        p.color = 0xFF4FC3F7.toInt()
        c.drawArc(RectF(8f, 8f, 58f, 58f), angle, 115f, false, p)
        return bmp
    }

    fun resultBitmap(ok: Boolean): Bitmap {
        val bmp = Bitmap.createBitmap(66, 66, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = if (ok) 0xFF2E7D32.toInt() else 0xFFC62828.toInt()
        c.drawCircle(33f, 33f, 30f, p)
        p.color = 0xFFFFFFFF.toInt()
        p.style = Paint.Style.STROKE; p.strokeWidth = 8f; p.strokeCap = Paint.Cap.ROUND
        if (ok) {
            c.drawLine(18f, 34f, 29f, 45f, p)
            c.drawLine(29f, 45f, 49f, 22f, p)
        } else {
            c.drawLine(22f, 22f, 44f, 44f, p)
            c.drawLine(44f, 22f, 22f, 44f, p)
        }
        return bmp
    }

    private fun stateLine(st: CarState?): String {
        if (st == null) return "No state yet — tap ⟳"
        val parts = mutableListOf<String>()
        parts += when (st.lockState) {
            "LOCKED" -> "Locked"; "UNLOCKED" -> "Unlocked"
            "PARTLY" -> "Partly locked"; else -> "Lock —"
        }
        st.odoMi?.let { parts += "${Fmt.grouped(it)} mi" }
        st.ambientF?.let { parts += "${Fmt.num(it)}°F" }
        if (st.doorsAjar.isNotEmpty()) parts += "⚠ ${st.doorsAjar.joinToString(", ")} ajar"
        if (st.hoodAjar == true) parts += "⚠ hood ajar"
        if ((st.windowsOpen ?: 0) > 0) parts += "⚠ window open"
        return parts.joinToString(" · ")
    }

    // ---------- per-car control widget ----------
    private fun carWidget(ctx: Context, vehicle: Vehicle?, escape: Boolean): RemoteViews {
        rvContext = ctx
        val rv = RemoteViews(ctx.packageName, R.layout.widget_car)
        rv.setInt(
            R.id.w_root, "setBackgroundResource",
            if (escape) R.drawable.bg_widget_escape else R.drawable.bg_widget_mustang
        )
        rv.setImageViewResource(
            R.id.w_car_img,
            if (escape) R.drawable.ic_car_escape else R.drawable.ic_car_mustang
        )
        val st = vehicle?.let { Store.state(ctx, it.vin) }
        rv.setTextViewText(R.id.w_name, vehicle?.label ?: if (escape) "Escape" else "Mustang")
        pill(rv, R.id.w_pill, vehicle, st)
        rv.setTextViewText(
            R.id.w_state,
            if (vehicle == null) "Open Car Remote and sign in" else stateLine(st)
        )
        if (st?.remoteStartActive == true) {
            rv.setViewVisibility(R.id.w_countdown, View.VISIBLE)
            rv.setTextViewText(
                R.id.w_countdown,
                "Turns off in ${Fmt.countdown(st.shutoffRemainingMs())} · off at ${Fmt.clock(st.shutoffAt!!)}" +
                    if (st.shutoffEstimated) " (estimated)" else ""
            )
        } else rv.setViewVisibility(R.id.w_countdown, View.GONE)
        rv.setTextViewText(
            R.id.w_fuel,
            "Fuel ${Fmt.num(st?.fuelPct)}%" +
                (st?.rangeMi?.let { " · ${Fmt.num(it)} mi" } ?: "")
        )
        rv.setProgressBar(R.id.w_fuel_bar, 100, (st?.fuelPct ?: 0.0).toInt().coerceIn(0, 100), false)
        feedback(rv, R.id.w_spinner, R.id.w_feedback, vehicle)
        rv.setTextViewText(R.id.w_age, st?.let { Fmt.age(it.fetchedAt) } ?: "")

        val vin = vehicle?.vin ?: ""
        val base = if (escape) 1000 else 2000
        rv.setOnClickPendingIntent(R.id.w_root, openApp(ctx, base))
        rv.setOnClickPendingIntent(R.id.w_refresh, action(ctx, vin, "refresh", base + 1))
        // Capability gating: unsupported actions are not shown at all.
        val canStart = vehicle?.canRemoteStart == true
        val canLock = vehicle?.canRemoteLock == true
        val running = st?.running == true
        rv.setViewVisibility(R.id.w_row_start, if (canStart) View.VISIBLE else View.GONE)
        rv.setViewVisibility(R.id.w_start, if (canStart && !running) View.VISIBLE else View.GONE)
        rv.setViewVisibility(R.id.w_extend, if (canStart && running) View.VISIBLE else View.GONE)
        rv.setViewVisibility(R.id.w_stop, if (canStart && running) View.VISIBLE else View.GONE)
        rv.setViewVisibility(R.id.w_row_lock, if (canLock) View.VISIBLE else View.GONE)
        if (canStart) {
            rv.setOnClickPendingIntent(R.id.w_start, action(ctx, vin, "remoteStart", base + 2))
            rv.setOnClickPendingIntent(R.id.w_extend, action(ctx, vin, "extendRemoteStart", base + 3))
            rv.setOnClickPendingIntent(R.id.w_stop, action(ctx, vin, "cancelRemoteStart", base + 4))
        }
        if (canLock) {
            rv.setOnClickPendingIntent(R.id.w_lock, action(ctx, vin, "lock", base + 5))
            rv.setOnClickPendingIntent(R.id.w_unlock, action(ctx, vin, "unlock", base + 6))
        }
        val note = when {
            vehicle == null -> null
            !canStart && !canLock -> "No remote features reported by Ford for this car."
            !canStart -> "Remote start not available for this car."
            !canLock -> "Remote lock not available for this car."
            else -> null
        }
        rv.setViewVisibility(R.id.w_note, if (note == null) View.GONE else View.VISIBLE)
        if (note != null) rv.setTextViewText(R.id.w_note, note)
        return rv
    }

    // ---------- garage overview ----------
    private fun garageWidget(ctx: Context): RemoteViews {
        rvContext = ctx
        val rv = RemoteViews(ctx.packageName, R.layout.widget_garage)
        val cars = listOf(vehicleFor(ctx, "Escape", 0), vehicleFor(ctx, "Mustang", 1))
        val ids = listOf(
            intArrayOf(R.id.g1_body, R.id.g1_img, R.id.g1_name, R.id.g1_state, R.id.g1_pill, R.id.g1_action),
            intArrayOf(R.id.g2_body, R.id.g2_img, R.id.g2_name, R.id.g2_state, R.id.g2_pill, R.id.g2_action)
        )
        var oldest: Long? = null
        cars.forEachIndexed { i, vehicle ->
            val st = vehicle?.let { Store.state(ctx, it.vin) }
            if (st != null) oldest = minOf(oldest ?: st.fetchedAt, st.fetchedAt)
            val body = ids[i][0]; val img = ids[i][1]; val name = ids[i][2]
            val state = ids[i][3]; val pillId = ids[i][4]; val act = ids[i][5]
            rv.setImageViewResource(img, if (i == 0) R.drawable.ic_car_escape else R.drawable.ic_car_mustang)
            rv.setTextViewText(name, vehicle?.label ?: if (i == 0) "Escape" else "Mustang")
            rv.setTextViewText(
                state,
                if (vehicle == null) "Sign in to load" else
                    "Fuel ${Fmt.num(st?.fuelPct)}%" +
                        (st?.rangeMi?.let { " · ${Fmt.num(it)} mi" } ?: "") +
                        (if (st?.remoteStartActive == true)
                            " · off in ${Fmt.countdown(st.shutoffRemainingMs())}" else "")
            )
            pill(rv, pillId, vehicle, st)
            rv.setOnClickPendingIntent(body, openApp(ctx, 3000 + i))
            val canStart = vehicle?.canRemoteStart == true
            val canLock = vehicle?.canRemoteLock == true
            when {
                canStart -> {
                    rv.setViewVisibility(act, View.VISIBLE)
                    val running = st?.running == true
                    rv.setTextViewText(act, if (running) "■ Stop" else "▶ Start")
                    rv.setInt(
                        act, "setBackgroundResource",
                        if (running) R.drawable.bg_btn_stop else R.drawable.bg_btn_start
                    )
                    rv.setOnClickPendingIntent(
                        act,
                        action(ctx, vehicle!!.vin, if (running) "cancelRemoteStart" else "remoteStart", 3010 + i)
                    )
                }
                canLock -> {
                    rv.setViewVisibility(act, View.VISIBLE)
                    val locked = st?.lockState == "LOCKED"
                    rv.setTextViewText(act, if (locked) "Unlock" else "Lock")
                    rv.setInt(act, "setBackgroundResource", R.drawable.bg_btn_lock)
                    rv.setOnClickPendingIntent(
                        act,
                        action(ctx, vehicle!!.vin, if (locked) "unlock" else "lock", 3010 + i)
                    )
                }
                else -> rv.setViewVisibility(act, View.GONE)
            }
        }
        val anyPhase = cars.firstOrNull {
            it != null && Store.widgetPhase(ctx, it.vin) != null
        }
        feedback(rv, R.id.g_spinner, R.id.g_feedback, anyPhase)
        rv.setOnClickPendingIntent(R.id.g_refresh, action(ctx, "", "refreshAll", 3020))
        rv.setTextViewText(R.id.g_age, oldest?.let { Fmt.age(it) } ?: "")
        return rv
    }

    // ---------- quick-start ----------
    private fun quickWidget(ctx: Context, widgetId: Int): RemoteViews {
        rvContext = ctx
        val rv = RemoteViews(ctx.packageName, R.layout.widget_quick)
        val chosen = Store.quickWidgetVin(ctx, widgetId)
        val vehicle = Store.vehicles(ctx).firstOrNull { it.vin == chosen && it.canRemoteStart }
            ?: Store.defaultStartVehicle(ctx)
        val st = vehicle?.let { Store.state(ctx, it.vin) }
        val mustang = vehicle?.detail?.contains("Mustang", true) == true ||
            vehicle?.label?.contains("Mustang", true) == true
        rv.setImageViewResource(
            R.id.q_img, if (mustang) R.drawable.ic_car_mustang else R.drawable.ic_car_escape
        )
        rv.setTextViewText(R.id.q_name, vehicle?.label ?: "No car")
        pill(rv, R.id.q_pill, vehicle, st)
        if (vehicle == null) {
            rv.setTextViewText(R.id.q_big, "No remote-start car")
            rv.setInt(R.id.q_big, "setBackgroundResource", R.drawable.bg_btn_plain)
            rv.setOnClickPendingIntent(R.id.q_big, openApp(ctx, 4000 + widgetId))
            rv.setTextViewText(R.id.q_state, "Open Car Remote — no car reports remote start.")
        } else {
            val running = st?.running == true
            rv.setTextViewText(
                R.id.q_big,
                if (running) "+  EXTEND ${vehicle.label.uppercase()}"
                else "▶  START ${vehicle.label.uppercase()}"
            )
            rv.setInt(
                R.id.q_big, "setBackgroundResource",
                if (running) R.drawable.bg_btn_extend else R.drawable.bg_btn_start
            )
            rv.setOnClickPendingIntent(
                R.id.q_big,
                action(
                    ctx, vehicle.vin,
                    if (running) "extendRemoteStart" else "remoteStart",
                    4000 + widgetId
                )
            )
            val last = Store.lastResult(ctx, vehicle.vin)
            rv.setTextViewText(
                R.id.q_state,
                when {
                    st?.remoteStartActive == true ->
                        "Turns off in ${Fmt.countdown(st.shutoffRemainingMs())} · off at ${Fmt.clock(st.shutoffAt!!)}" +
                            if (st.shutoffEstimated) " (estimated)" else ""
                    last != null -> "Last: $last"
                    else -> "Fuel ${Fmt.num(st?.fuelPct)}%"
                }
            )
            rv.setOnClickPendingIntent(
                R.id.q_refresh, action(ctx, vehicle.vin, "refresh", 4100 + widgetId)
            )
        }
        feedback(rv, R.id.q_spinner, R.id.q_feedback, vehicle)
        rv.setTextViewText(R.id.q_age, st?.let { Fmt.age(it.fetchedAt) } ?: "")
        return rv
    }
}

abstract class BaseWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        for (id in ids) {
            try { mgr.updateAppWidget(id, Widgets.build(ctx, javaClass, id)) } catch (e: Exception) { }
        }
    }
    override fun onAppWidgetOptionsChanged(
        ctx: Context, mgr: AppWidgetManager, id: Int, newOptions: Bundle?
    ) {
        try { mgr.updateAppWidget(id, Widgets.build(ctx, javaClass, id)) } catch (e: Exception) { }
    }
}

class EscapeWidget : BaseWidget()
class MustangWidget : BaseWidget()
class GarageWidget : BaseWidget()
class QuickStartWidget : BaseWidget()

/** Widget tap handling: commands go through the same engine + notifications. */
class WidgetActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val vin = intent.getStringExtra("vin") ?: ""
        val command = intent.getStringExtra("command") ?: return
        when (command) {
            "refresh", "refreshAll" -> {
                val pending = goAsync()
                Executors.newSingleThreadExecutor().execute {
                    try {
                        val targets = if (command == "refreshAll") Store.vehicles(ctx)
                        else Store.vehicles(ctx).filter { it.vin == vin }
                        for (v in targets) {
                            val st = Store.state(ctx, v.vin)
                            // Throttled: at most one Ford fetch per car per 30s from widgets.
                            if (st == null || System.currentTimeMillis() - st.fetchedAt > 30_000) {
                                try { FordApi.fetchState(ctx, v) } catch (e: Exception) {
                                    Notify.show(ctx, "Car Remote", e.message ?: "State refresh failed.")
                                }
                            }
                        }
                    } finally {
                        Surfaces.refresh(ctx, publishWear = true)
                        pending.finish()
                    }
                }
            }
            else -> {
                // Immediate "Sending…" feedback, then engine takes over.
                Store.setWidgetPhase(ctx, vin, "sending", "Sending…")
                Widgets.updateAll(ctx)
                Widgets.animateFeedback(ctx)
                CommandService.start(ctx, vin, command, source = "widget")
            }
        }
    }
}

/** Choose which supported car the quick-start widget controls. */
class QuickStartConfigActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val widgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
            setBackgroundColor(0xFF101418.toInt())
        }
        root.addView(TextView(this).apply {
            text = "Quick-start car"
            textSize = 24f; setTextColor(0xFFECEFF1.toInt())
        })
        val supported = Store.vehicles(this).filter { it.canRemoteStart }
        if (supported.isEmpty()) {
            root.addView(TextView(this).apply {
                text = "No car currently reports remote-start capability. " +
                    "The widget will show state only until one does (refresh the garage in Car Remote after activating)."
                textSize = 16f; setTextColor(0xFFFFCC80.toInt()); setPadding(0, 24, 0, 24)
            })
        }
        for (v in supported) {
            root.addView(Button(this).apply {
                text = "Start ${v.label}"
                textSize = 18f; minHeight = 140
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 10, 0, 10) }
                setOnClickListener {
                    if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                        Store.setQuickWidgetVin(this@QuickStartConfigActivity, widgetId, v.vin)
                    }
                    Widgets.updateAll(this@QuickStartConfigActivity)
                    setResult(
                        RESULT_OK,
                        Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                    )
                    finish()
                }
            })
        }
        root.addView(Button(this).apply {
            text = "Use first remote-start car"
            textSize = 16f; minHeight = 120
            setOnClickListener {
                Widgets.updateAll(this@QuickStartConfigActivity)
                setResult(
                    RESULT_OK,
                    Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                )
                finish()
            }
        })
        setContentView(root)
    }
}
