package com.raymondzook.carremote

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Ongoing "car turns off in mm:ss" notification — Android Live Update /
 * Samsung Now Bar surface.
 *
 * compileSdk here is 35 (only android-35 in the toolchain), so the API 36
 * Live Update APIs (Notification.ProgressStyle, setShortCriticalText,
 * setRequestPromotedOngoing) are invoked reflectively when present on the
 * device, plus the promoted-ongoing extra. On older OS it degrades to an
 * ongoing notification: title "<Car> is on", the system chronometer
 * as the single countdown timer, + depleting progress bar (v3.4 —
 * title previously duplicated the chronometer). Countdown is computed locally from the shutoff
 * time (telemetry remoteStartCountdownTimer, or a labeled estimate) —
 * no Ford polling.
 *
 * Samsung gate: on some One UI builds third-party Live Updates only reach
 * the Now Bar pill with Developer options → "Live notifications for all
 * apps" (secure setting enable_notification_nowbar_test). We only detect
 * and explain; no Samsung private extras are used.
 */
object LiveNotify {
    private const val CHANNEL = "carremote_live"
    private val handler = Handler(Looper.getMainLooper())
    private val activeVins = CopyOnWriteArraySet<String>()
    private var ticking = false
    private var lastWidgetTick = 0L

    fun notifId(vin: String): Int = 7000 + (vin.hashCode() and 0x3FF)

    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Remote start timer", NotificationManager.IMPORTANCE_DEFAULT)
                    .apply {
                        description = "Countdown until a remote-started car turns off (Now Bar / Live Update)"
                        setSound(null, null)
                        enableVibration(false)
                    }
            )
        }
    }

    fun nowBarTestEnabled(ctx: Context): Boolean = try {
        Settings.Secure.getInt(ctx.contentResolver, "enable_notification_nowbar_test", 0) == 1
    } catch (e: Exception) { false }

    /** Call on app start / state change: (re)post for any active shutoff. */
    fun sync(ctx: Context) {
        val app = ctx.applicationContext
        for (v in Store.vehicles(app)) {
            val st = Store.state(app, v.vin)
            // Manually started + hide setting: no Now Bar Extend/Stop
            // actions (Ford can't stop/extend a manual ignition) —
            // cancel any lingering countdown notification.
            if (st != null && st.remoteStartActive && v.canRemoteStart &&
                !Store.hideStopExtend(app, st)
            ) {
                activeVins.add(v.vin)
                post(app, v, st)
            } else {
                // Shutoff passed or car stopped elsewhere (fob/Ford
                // app). Cancel unconditionally: after a process
                // restart activeVins is empty but the notification
                // may still be posted (v3.2).
                activeVins.remove(v.vin)
                cancel(app, v.vin)
            }
        }
        ensureTicker(app)
    }

    fun start(ctx: Context, vehicle: Vehicle) {
        activeVins.add(vehicle.vin)
        Store.state(ctx, vehicle.vin)?.let { post(ctx.applicationContext, vehicle, it) }
        ensureTicker(ctx.applicationContext)
    }

    fun cancel(ctx: Context, vin: String) {
        activeVins.remove(vin)
        ctx.getSystemService(NotificationManager::class.java).cancel(notifId(vin))
    }

    /** Car turned off (timer expiry or Stop): brief result, then dismiss. */
    fun turnedOff(ctx: Context, vehicle: Vehicle) {
        cancel(ctx, vehicle.vin)
        ensureChannel(ctx)
        val open = PendingIntent.getActivity(
            ctx, 1,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_power)
            .setContentTitle("${vehicle.label} turned off")
            .setContentText("Remote start ended.")
            .setContentIntent(open)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .build()
        // Separate id from the ongoing countdown: Surfaces.refresh ->
        // sync() cancels the countdown id and would instantly kill
        // this brief "turned off" notice if they shared one (v3.2).
        ctx.getSystemService(NotificationManager::class.java)
            .notify(notifId(vehicle.vin) + 5000, n)
    }

    private fun ensureTicker(ctx: Context) {
        if (ticking || activeVins.isEmpty()) return
        ticking = true
        handler.post(object : Runnable {
            override fun run() {
                if (activeVins.isEmpty()) { ticking = false; return }
                val now = System.currentTimeMillis()
                for (vin in activeVins.toList()) {
                    val v = Store.vehicles(ctx).firstOrNull { it.vin == vin }
                    val st = Store.state(ctx, vin)
                    if (v == null || st?.shutoffAt == null) {
                        activeVins.remove(vin); cancel(ctx, vin); continue
                    }
                    if (st.shutoffAt <= now) {
                        // Timer expired locally; update cache + surfaces.
                        Store.clearShutoff(ctx, vin)
                        Store.state(ctx, vin)?.let {
                            Store.saveState(
                                ctx,
                                it.copy(ignition = "OFF", shutoffAt = null, remoteStart = false)
                            )
                        }
                        activeVins.remove(vin)
                        turnedOff(ctx, v)
                        Surfaces.refresh(ctx, publishWear = true)
                    } else {
                        post(ctx, v, st)
                    }
                }
                // Widget countdown text refresh, throttled to ~30s.
                if (now - lastWidgetTick > 30_000) {
                    lastWidgetTick = now
                    Widgets.updateAll(ctx)
                    Tiles.requestListening(ctx)
                }
                handler.postDelayed(this, 1000)
            }
        })
    }

    private fun actionIntent(ctx: Context, vehicle: Vehicle, command: String, req: Int): PendingIntent {
        val intent = Intent(ctx, CommandService::class.java).apply {
            putExtra("vin", vehicle.vin); putExtra("command", command)
            putExtra("label", vehicle.label); putExtra("source", "nowbar")
        }
        return if (Build.VERSION.SDK_INT >= 26)
            PendingIntent.getForegroundService(
                ctx, req, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        else PendingIntent.getService(
            ctx, req, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun post(ctx: Context, vehicle: Vehicle, st: CarState) {
        // Belt-and-suspenders for the ticker/start paths: never post
        // Extend/Stop actions for a manually started car when the
        // hide setting is on.
        if (Store.hideStopExtend(ctx, st)) { cancel(ctx, vehicle.vin); return }
        val shutoff = st.shutoffAt ?: return
        val remainingMs = shutoff - System.currentTimeMillis()
        if (remainingMs <= 0) return
        ensureChannel(ctx)
        val totalMs = maxOf(remainingMs, Store.startDurationMin(ctx) * 60_000L)
        val countdown = Fmt.countdown(remainingMs)
        val est = if (st.shutoffEstimated) " (estimated)" else ""
        val open = PendingIntent.getActivity(
            ctx, 1,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_power)
            // Exactly ONE timer (v3.4, Raymond's call): title is
            // "<Car> is on" and the system chronometer beside it is
            // the single countdown. Previously the title also carried
            // "turns off in mm:ss", duplicating the chronometer.
            .setContentTitle("${vehicle.label} is on$est")
            .setContentText("Off at ${Fmt.clock(shutoff)}$est · tap Extend for more time")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(true)
            .setWhen(shutoff)
            .setUsesChronometer(true)
            .setChronometerCountDown(true)
            .setProgress(1000, (remainingMs * 1000 / totalMs).toInt().coerceIn(0, 1000), false)
            .addAction(Notification.Action.Builder(null, "Extend", actionIntent(ctx, vehicle, "extendRemoteStart", 11)).build())
            .addAction(Notification.Action.Builder(null, "Stop", actionIntent(ctx, vehicle, "cancelRemoteStart", 12)).build())
        applyLiveUpdate(b, countdown, (remainingMs * 1000 / totalMs).toInt().coerceIn(0, 1000))
        ctx.getSystemService(NotificationManager::class.java).notify(notifId(vehicle.vin), b.build())
    }

    /** API 36 Live Update promotion via reflection (compileSdk 35). */
    private fun applyLiveUpdate(b: Notification.Builder, countdown: String, progress: Int) {
        try {
            val extras = android.os.Bundle()
            extras.putBoolean("android.requestPromotedOngoing", true)
            b.addExtras(extras)
        } catch (e: Exception) { /* older OS */ }
        if (Build.VERSION.SDK_INT < 36) return
        try {
            val styleCls = Class.forName("android.app.Notification\$ProgressStyle")
            val style = styleCls.getDeclaredConstructor().newInstance()
            styleCls.getMethod("setProgress", Int::class.javaPrimitiveType)
                .invoke(style, progress)
            try {
                styleCls.getMethod("setProgressMax", Int::class.javaPrimitiveType)
                    .invoke(style, 1000)
            } catch (e: Exception) { /* optional */ }
            b.javaClass.getMethod("setStyle", Notification.Style::class.java).invoke(b, style)
        } catch (e: Exception) { /* fall back to setProgress */ }
        try {
            b.javaClass.getMethod("setShortCriticalText", String::class.java)
                .invoke(b, countdown)
        } catch (e: Exception) { /* not available */ }
        try {
            b.javaClass.getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType)
                .invoke(b, true)
        } catch (e: Exception) { /* not available */ }
    }
}
