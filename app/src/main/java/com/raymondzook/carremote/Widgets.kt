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
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.SizeF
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
        // Ford image missing/stale? Fetch in background (throttled,
        // single-flight); this render uses cache/fallback immediately.
        FordApi.ensureVehicleImagesAsync(app)
        val mgr = AppWidgetManager.getInstance(app)
        for (cls in listOf(
            EscapeWidget::class.java, MustangWidget::class.java,
            GarageWidget::class.java, QuickStartWidget::class.java
        )) {
            val ids = mgr.getAppWidgetIds(ComponentName(app, cls))
            for (id in ids) updateOne(app, mgr, cls, id)
        }
    }

    /**
     * Push one widget with a defensive fallback chain: full size-map
     * build → single small bucket → minimal fallback layout. A failed
     * update must never leave the host showing "Couldn't add widget"
     * (v2.9's <Space> spacers were not RemoteViews-legal and did
     * exactly that; layouts are fixed, this is belt-and-suspenders).
     */
    fun updateOne(ctx: Context, mgr: AppWidgetManager, cls: Class<*>, id: Int) {
        try {
            mgr.updateAppWidget(id, build(ctx, cls, id)); return
        } catch (e: Exception) { }
        try {
            mgr.updateAppWidget(id, buildOne(ctx, cls, id, Bucket.SMALL)); return
        } catch (e: Exception) { }
        try {
            val rv = RemoteViews(ctx.packageName, R.layout.widget_fallback)
            rv.setOnClickPendingIntent(R.id.f_root, openApp(ctx, 7000 + id))
            mgr.updateAppWidget(id, rv)
        } catch (e: Exception) { }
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

    /** Car chosen for this widget on add; null = not chosen / car gone. */
    fun configuredVehicle(ctx: Context, widgetId: Int): Vehicle? {
        val vin = Store.widgetVin(ctx, widgetId) ?: return null
        return Store.vehicles(ctx).firstOrNull { it.vin == vin }
    }

    private fun configIntent(ctx: Context, widgetId: Int): PendingIntent =
        PendingIntent.getActivity(
            ctx, 9000 + widgetId,
            Intent(ctx, WidgetConfigActivity::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    enum class Bucket { SMALL, MEDIUM, LARGE }

    // Minimum dp size each bucket layout is designed to fit. On
    // API 31+ these are the RemoteViews size-map keys and the launcher
    // picks the largest bucket that fits; below that we pick from the
    // widget options ourselves (onAppWidgetOptionsChanged rebuilds).
    private fun bucketSizes(cls: Class<*>): List<Pair<SizeF, Bucket>> = when (cls) {
        // v2.9: thresholds = honest fit heights; layouts also use
        // weighted button rows so controls compress instead of clipping.
        GarageWidget::class.java -> listOf(
            SizeF(110f, 80f) to Bucket.SMALL,
            SizeF(250f, 180f) to Bucket.MEDIUM,
            SizeF(330f, 270f) to Bucket.LARGE
        )
        QuickStartWidget::class.java -> listOf(
            SizeF(110f, 70f) to Bucket.SMALL,
            SizeF(180f, 160f) to Bucket.MEDIUM,
            SizeF(250f, 250f) to Bucket.LARGE
        )
        else -> listOf(
            SizeF(110f, 40f) to Bucket.SMALL,
            SizeF(250f, 200f) to Bucket.MEDIUM,
            SizeF(330f, 300f) to Bucket.LARGE
        )
    }

    private fun bucketForOptions(ctx: Context, cls: Class<*>, widgetId: Int): Bucket {
        val opts = try {
            AppWidgetManager.getInstance(ctx).getAppWidgetOptions(widgetId)
        } catch (e: Exception) { null }
        val w = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) ?: 0
        val h = opts?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) ?: 0
        if (w <= 0 || h <= 0) return Bucket.MEDIUM
        return bucketSizes(cls).lastOrNull { w >= it.first.width && h >= it.first.height }
            ?.second ?: Bucket.SMALL
    }

    fun build(ctx: Context, cls: Class<*>, widgetId: Int): RemoteViews {
        if (Build.VERSION.SDK_INT >= 31) {
            val map = bucketSizes(cls).associate { (size, bucket) ->
                size to buildOne(ctx, cls, widgetId, bucket)
            }
            return RemoteViews(map)
        }
        return buildOne(ctx, cls, widgetId, bucketForOptions(ctx, cls, widgetId))
    }

    private fun buildOne(
        ctx: Context, cls: Class<*>, widgetId: Int, bucket: Bucket
    ): RemoteViews = when (cls) {
        // Single-car widgets control ONLY the car picked when placed
        // (reconfigurable by long-press). No pick = "pick a car" state,
        // never a guessed car. Garage is multi-car: no config.
        EscapeWidget::class.java, MustangWidget::class.java ->
            carWidget(ctx, configuredVehicle(ctx, widgetId), widgetId, bucket)
        GarageWidget::class.java -> garageWidget(ctx, bucket)
        else -> quickWidget(ctx, widgetId, bucket)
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

    /** Phase, ignoring stale leftovers (process killed mid-feedback). */
    private fun freshPhase(vehicle: Vehicle?): Triple<String, String, Long>? {
        val p = vehicle?.let { Store.widgetPhase(rvContext, it.vin) } ?: return null
        val age = System.currentTimeMillis() - p.third
        val limit = if (p.first == "sending" || p.first == "waiting") 150_000 else 15_000
        return if (age in 0..limit) p else null
    }

    private fun pill(rv: RemoteViews, id: Int, vehicle: Vehicle?, st: CarState?) {
        val phase = freshPhase(vehicle)
        val (text, bg) = when {
            vehicle == null -> "Sign in" to R.drawable.bg_pill_warn
            phase?.first == "sending" || phase?.first == "waiting" ->
                "◌ Sending…" to R.drawable.bg_pill_sending
            phase?.first == "success" -> "✓ Done" to R.drawable.bg_pill_running
            phase?.first == "failure" -> "✗ Failed" to R.drawable.bg_pill_fail
            Store.hideStopExtend(rvContext, st) ->
                "● Manually started" to R.drawable.bg_pill_running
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
        val phase = freshPhase(vehicle)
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


    /** Full state detail for large buckets. */
    private fun detailLine(st: CarState?): String {
        if (st == null) return ""
        val parts = mutableListOf<String>()
        st.odoMi?.let { parts += "${Fmt.grouped(it)} mi" }
        st.battVolts?.let { parts += "12V ${Fmt.num(it)}V" }
        st.oilPct?.let { parts += "Oil ${Fmt.num(it)}%" }
        if (st.tiresPsi.isNotEmpty()) {
            parts += "Tires " + listOf("FL", "FR", "RL", "RR")
                .joinToString("/") { st.tiresPsi[it]?.let { v -> Fmt.num(v) } ?: "—" } + " psi"
        }
        st.ambientF?.let { parts += "${Fmt.num(it)}°F outside" }
        st.alarm?.let { parts += "Alarm $it" }
        st.parkingBrake?.let { parts += "Parking brake $it" }
        return parts.joinToString(" · ")
    }

    /** Ford image > generated sketch art > traced vector. Bitmap width
     *  is capped per bucket: the API 31+ size map parcels every bucket,
     *  so full-size renders in all three would blow the binder budget. */
    private fun setCarImage(
        rv: RemoteViews, id: Int, vehicle: Vehicle?, mustang: Boolean, maxWidth: Int = 320
    ) {
        val bmp = vehicle?.let { Store.vehicleBitmap(rvContext, it.vin, maxWidth) }
        val artId = CarArt.resId(rvContext, mustang)
        when {
            bmp != null -> rv.setImageViewBitmap(id, bmp)
            artId != 0 -> rv.setImageViewResource(id, artId)
            else -> rv.setImageViewResource(id, CarArt.vectorRes(mustang))
        }
    }

    // ---------- per-car control widget ----------
    private fun carWidget(
        ctx: Context, vehicle: Vehicle?, widgetId: Int, bucket: Bucket
    ): RemoteViews {
        rvContext = ctx
        val rv = RemoteViews(
            ctx.packageName, when (bucket) {
                Bucket.SMALL -> R.layout.widget_car_small
                Bucket.MEDIUM -> R.layout.widget_car
                Bucket.LARGE -> R.layout.widget_car_large
            }
        )
        val mustang = vehicle?.detail?.contains("Mustang", true) == true ||
            vehicle?.label?.contains("Mustang", true) == true
        rv.setInt(
            R.id.w_root, "setBackgroundResource",
            if (mustang) R.drawable.bg_widget_mustang else R.drawable.bg_widget_escape
        )
        setCarImage(
            rv, R.id.w_car_img, vehicle, mustang,
            // v3.1: smaller caps — size map parcels all 3 buckets at once.
            when (bucket) { Bucket.SMALL -> 160; Bucket.MEDIUM -> 240; Bucket.LARGE -> 320 }
        )
        val st = vehicle?.let { Store.state(ctx, it.vin) }
        rv.setTextViewText(R.id.w_name, vehicle?.label ?: "Pick a car")
        pill(rv, R.id.w_pill, vehicle, st)
        if (bucket == Bucket.SMALL) {
            // Small: image + name/pill/countdown + ONE primary button.
            if (st?.remoteStartActive == true) {
                rv.setViewVisibility(R.id.w_countdown, View.VISIBLE)
                rv.setTextViewText(
                    R.id.w_countdown,
                    "Off in ${Fmt.countdown(st.shutoffRemainingMs())}"
                )
            } else rv.setViewVisibility(R.id.w_countdown, View.GONE)
            feedback(rv, R.id.w_spinner, R.id.w_feedback, vehicle)
            val base = 10000 + widgetId * 10
            rv.setOnClickPendingIntent(
                R.id.w_root,
                if (vehicle == null) configIntent(ctx, widgetId) else openApp(ctx, base)
            )
            val running = st?.running == true
            when {
                vehicle == null -> {
                    rv.setTextViewText(R.id.w_start, "Pick car")
                    rv.setInt(R.id.w_start, "setBackgroundResource", R.drawable.bg_btn_plain)
                    rv.setOnClickPendingIntent(R.id.w_start, configIntent(ctx, widgetId))
                }
                // Manually started + hide setting: no Extend (Ford
                // can't extend a manual ignition) — fall through to
                // Lock/Unlock or Open below.
                vehicle.canRemoteStart && !Store.hideStopExtend(ctx, st) -> {
                    rv.setTextViewText(R.id.w_start, if (running) "+ Extend" else "▶ Start")
                    rv.setInt(
                        R.id.w_start, "setBackgroundResource",
                        if (running) R.drawable.bg_btn_extend else R.drawable.bg_btn_start
                    )
                    rv.setOnClickPendingIntent(
                        R.id.w_start,
                        action(
                            ctx, vehicle.vin,
                            if (running) "extendRemoteStart" else "remoteStart", base + 2
                        )
                    )
                }
                vehicle.canRemoteLock -> {
                    val locked = st?.lockState == "LOCKED"
                    rv.setTextViewText(R.id.w_start, if (locked) "Unlock" else "Lock")
                    rv.setInt(R.id.w_start, "setBackgroundResource", R.drawable.bg_btn_lock)
                    rv.setOnClickPendingIntent(
                        R.id.w_start,
                        action(ctx, vehicle.vin, if (locked) "unlock" else "lock", base + 5)
                    )
                }
                else -> {
                    rv.setTextViewText(R.id.w_start, "Open")
                    rv.setInt(R.id.w_start, "setBackgroundResource", R.drawable.bg_btn_plain)
                    rv.setOnClickPendingIntent(R.id.w_start, openApp(ctx, base))
                }
            }
            return rv
        }
        rv.setTextViewText(
            R.id.w_state,
            if (vehicle == null) "Tap to choose which car this widget controls" else stateLine(st)
        )
        if (bucket == Bucket.LARGE) rv.setTextViewText(R.id.w_detail, detailLine(st))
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
        val base = 10000 + widgetId * 10
        rv.setOnClickPendingIntent(
            R.id.w_root,
            if (vehicle == null) configIntent(ctx, widgetId) else openApp(ctx, base)
        )
        rv.setOnClickPendingIntent(R.id.w_refresh, action(ctx, vin, "refresh", base + 1))
        // Capability gating: unsupported actions are not shown at all.
        val canStart = vehicle?.canRemoteStart == true
        val canLock = vehicle?.canRemoteLock == true
        val running = st?.running == true
        // Manually started + hide setting: Extend/Stop row gone
        // entirely (Lock/Unlock row remains).
        val hideStopExtend = Store.hideStopExtend(ctx, st)
        rv.setViewVisibility(
            R.id.w_row_start,
            if (canStart && !(running && hideStopExtend)) View.VISIBLE else View.GONE
        )
        rv.setViewVisibility(R.id.w_start, if (canStart && !running) View.VISIBLE else View.GONE)
        rv.setViewVisibility(R.id.w_extend, if (canStart && running && !hideStopExtend) View.VISIBLE else View.GONE)
        rv.setViewVisibility(R.id.w_stop, if (canStart && running && !hideStopExtend) View.VISIBLE else View.GONE)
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
            hideStopExtend -> "Manually started — Ford can't stop/extend it remotely."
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
    private fun garageWidget(ctx: Context, bucket: Bucket): RemoteViews {
        rvContext = ctx
        val rv = RemoteViews(
            ctx.packageName, when (bucket) {
                Bucket.SMALL -> R.layout.widget_garage_small
                Bucket.MEDIUM -> R.layout.widget_garage
                Bucket.LARGE -> R.layout.widget_garage_large
            }
        )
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
            setCarImage(
                rv, img, vehicle, mustang = i != 0,
                // v3.1: 2 cars x 3 buckets parcel together — keep small.
                when (bucket) { Bucket.SMALL -> 140; Bucket.MEDIUM -> 200; Bucket.LARGE -> 260 }
            )
            rv.setTextViewText(name, vehicle?.label ?: if (i == 0) "Escape" else "Mustang")
            if (bucket == Bucket.LARGE) {
                rv.setTextViewText(if (i == 0) R.id.g1_detail else R.id.g2_detail, detailLine(st))
            }
            if (bucket != Bucket.SMALL) rv.setTextViewText(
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
                // Manually started + hide setting: no Stop — fall
                // through to Lock/Unlock (or no button).
                canStart && !Store.hideStopExtend(ctx, st) -> {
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
        if (bucket != Bucket.SMALL) {
            feedback(rv, R.id.g_spinner, R.id.g_feedback, anyPhase)
            rv.setOnClickPendingIntent(R.id.g_refresh, action(ctx, "", "refreshAll", 3020))
            rv.setTextViewText(R.id.g_age, oldest?.let { Fmt.age(it) } ?: "")
        }
        return rv
    }

    // ---------- quick-start ----------
    private fun quickWidget(ctx: Context, widgetId: Int, bucket: Bucket): RemoteViews {
        rvContext = ctx
        val rv = RemoteViews(
            ctx.packageName, when (bucket) {
                Bucket.SMALL -> R.layout.widget_quick_small
                Bucket.MEDIUM -> R.layout.widget_quick
                Bucket.LARGE -> R.layout.widget_quick_large
            }
        )
        val vehicle = configuredVehicle(ctx, widgetId)
        val st = vehicle?.let { Store.state(ctx, it.vin) }
        val mustang = vehicle?.detail?.contains("Mustang", true) == true ||
            vehicle?.label?.contains("Mustang", true) == true
        setCarImage(
            rv, R.id.q_img, vehicle, mustang,
            when (bucket) { Bucket.SMALL -> 160; Bucket.MEDIUM -> 240; Bucket.LARGE -> 320 }
        )
        rv.setTextViewText(R.id.q_name, vehicle?.label ?: "No car")
        pill(rv, R.id.q_pill, vehicle, st)
        if (bucket == Bucket.LARGE) {
            rv.setTextViewText(
                R.id.q_detail,
                listOf(stateLine(st), detailLine(st)).filter { it.isNotBlank() }
                    .joinToString("\n")
            )
        }
        if (vehicle == null) {
            rv.setTextViewText(R.id.q_name, "Pick a car")
            rv.setTextViewText(R.id.q_big, "Choose car")
            rv.setInt(R.id.q_big, "setBackgroundResource", R.drawable.bg_btn_plain)
            rv.setOnClickPendingIntent(R.id.q_big, configIntent(ctx, widgetId))
            rv.setTextViewText(R.id.q_state, "Tap to choose which car this widget controls.")
        } else if (!vehicle.canRemoteStart) {
            // Chosen car has no remote start: lock toggle if supported.
            val locked = st?.lockState == "LOCKED"
            rv.setTextViewText(
                R.id.q_big,
                if (vehicle.canRemoteLock) (if (locked) "Unlock" else "Lock")
                else "No remote features"
            )
            rv.setInt(R.id.q_big, "setBackgroundResource", R.drawable.bg_btn_lock)
            rv.setOnClickPendingIntent(
                R.id.q_big,
                if (vehicle.canRemoteLock)
                    action(ctx, vehicle.vin, if (locked) "unlock" else "lock", 4000 + widgetId)
                else configIntent(ctx, widgetId)
            )
            rv.setTextViewText(R.id.q_state, "Remote start not available for this car.")
            if (bucket != Bucket.SMALL) rv.setOnClickPendingIntent(
                R.id.q_refresh, action(ctx, vehicle.vin, "refresh", 4100 + widgetId)
            )
        } else if (Store.hideStopExtend(ctx, st)) {
            // Manually started: no Extend big-button (Ford can't
            // extend a manual ignition) — Lock/Unlock or Open instead.
            val locked = st?.lockState == "LOCKED"
            rv.setTextViewText(
                R.id.q_big,
                if (vehicle.canRemoteLock) (if (locked) "Unlock" else "Lock")
                else "Manually started"
            )
            rv.setInt(R.id.q_big, "setBackgroundResource", R.drawable.bg_btn_lock)
            rv.setOnClickPendingIntent(
                R.id.q_big,
                if (vehicle.canRemoteLock)
                    action(ctx, vehicle.vin, if (locked) "unlock" else "lock", 4000 + widgetId)
                else openApp(ctx, 4000 + widgetId)
            )
            rv.setTextViewText(
                R.id.q_state,
                "Manually started — Ford can't stop/extend it remotely."
            )
            if (bucket != Bucket.SMALL) rv.setOnClickPendingIntent(
                R.id.q_refresh, action(ctx, vehicle.vin, "refresh", 4100 + widgetId)
            )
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
            if (bucket != Bucket.SMALL) rv.setOnClickPendingIntent(
                R.id.q_refresh, action(ctx, vehicle.vin, "refresh", 4100 + widgetId)
            )
        }
        feedback(rv, R.id.q_spinner, R.id.q_feedback, vehicle)
        if (bucket != Bucket.SMALL) {
            rv.setTextViewText(R.id.q_age, st?.let { Fmt.age(it.fetchedAt) } ?: "")
        }
        return rv
    }
}

abstract class BaseWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        for (id in ids) Widgets.updateOne(ctx, mgr, javaClass, id)
    }
    override fun onDeleted(ctx: Context, ids: IntArray) {
        for (id in ids) Store.clearWidgetVin(ctx, id)
    }
    override fun onAppWidgetOptionsChanged(
        ctx: Context, mgr: AppWidgetManager, id: Int, newOptions: Bundle?
    ) {
        Widgets.updateOne(ctx, mgr, javaClass, id)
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
                            // Throttled: at most one Ford fetch per car per 15s from widgets.
                            if (st == null || System.currentTimeMillis() - st.fetchedAt > 15_000) {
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
/**
 * Opens the FIRST time a single-car widget (Escape / Mustang /
 * Quick-start) is placed, and again on long-press reconfigure:
 * pick which car THIS widget controls. Stored per appWidgetId.
 * Garage (multi-car) widget has no config. Back = cancel placement.
 */
class WidgetConfigActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val widgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(28), dp(22), dp(28))
            setBackgroundColor(0xFF05080C.toInt())
        }
        root.addView(TextView(this).apply {
            text = "Which car should this widget control?"
            textSize = 23f; setTextColor(0xFFFFFFFF.toInt())
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "You can change this later: long-press the widget → reconfigure."
            textSize = 14f; setTextColor(0xFF7FA8C9.toInt()); setPadding(0, dp(6), 0, dp(14))
        })
        val vehicles = Store.vehicles(this)
        if (vehicles.isEmpty()) {
            root.addView(TextView(this).apply {
                text = "No cars loaded yet. Open Car Remote, sign in to Ford and " +
                    "refresh the garage, then add the widget again."
                textSize = 16f; setTextColor(0xFF81D4FA.toInt()); setPadding(0, dp(10), 0, dp(10))
            })
        }
        for (v in vehicles) {
            val mustang = v.detail.contains("Mustang", true) || v.label.contains("Mustang", true)
            val caps = listOfNotNull(
                if (v.canRemoteStart) "remote start" else null,
                if (v.canRemoteLock) "lock/unlock" else null
            ).joinToString(" · ").ifBlank { "state only" }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = getDrawable(
                    if (mustang) R.drawable.bg_widget_mustang else R.drawable.bg_widget_escape
                )
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, dp(7), 0, dp(7)) }
                isClickable = true; isFocusable = true
                contentDescription = "Control ${v.label}"
                setOnClickListener {
                    if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                        Store.setWidgetVin(this@WidgetConfigActivity, widgetId, v.vin)
                    }
                    Widgets.updateAll(this@WidgetConfigActivity)
                    setResult(
                        RESULT_OK,
                        Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                    )
                    finish()
                }
            }
            card.addView(android.widget.ImageView(this).apply {
                val bmp = Store.vehicleBitmap(this@WidgetConfigActivity, v.vin)
                val artId = CarArt.resId(this@WidgetConfigActivity, mustang)
                when {
                    bmp != null -> setImageBitmap(bmp)
                    artId != 0 -> setImageResource(artId)
                    else -> setImageResource(CarArt.vectorRes(mustang))
                }
                layoutParams = LinearLayout.LayoutParams(dp(110), dp(46))
            })
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, 0, 0)
            }
            col.addView(TextView(this).apply {
                text = v.label; textSize = 20f; setTextColor(0xFFFFFFFF.toInt())
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            col.addView(TextView(this).apply {
                text = "${v.detail}\n$caps"
                textSize = 14f; setTextColor(0xFFB3E5FC.toInt())
            })
            card.addView(col)
            root.addView(card)
        }
        setContentView(android.widget.ScrollView(this).apply { addView(root) })
    }
}
