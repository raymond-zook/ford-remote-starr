package com.raymondzook.carremote

import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

object Notify {
    private const val CHANNEL = "carremote_results"
    fun ensureChannel(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, "Car command results", NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { description = "Start/stop/lock/unlock results from shortcuts, tiles and routines" }
            )
        }
    }

    fun show(ctx: Context, title: String, text: String, id: Int = (System.currentTimeMillis() % 100000).toInt()) {
        ensureChannel(ctx)
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_power)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(id, n)
    }

    fun progress(ctx: Context, text: String): Notification {
        ensureChannel(ctx)
        return Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_power)
            .setContentTitle("Car Remote")
            .setContentText(text)
            .setOngoing(true)
            .build()
    }
}

/** Refresh every surface from cache (no Ford traffic). */
object Surfaces {
    fun refresh(ctx: Context, publishWear: Boolean = false) {
        val app = ctx.applicationContext
        try { Widgets.updateAll(app) } catch (e: Exception) { }
        try { Tiles.requestListening(app) } catch (e: Exception) { }
        try { LiveNotify.sync(app) } catch (e: Exception) { }
        if (publishWear) try { WearSync.publish(app) } catch (e: Exception) { }
    }
}

/** In-process command phase events for the in-app UI animation. */
object CommandEvents {
    fun interface Listener {
        fun onPhase(vin: String, command: String, phase: String, message: String)
    }
    private val listeners = CopyOnWriteArraySet<Listener>()
    fun add(l: Listener) { listeners.add(l) }
    fun remove(l: Listener) { listeners.remove(l) }
    fun emit(vin: String, command: String, phase: String, message: String = "") {
        for (l in listeners) try { l.onPhase(vin, command, phase, message) } catch (e: Exception) { }
    }
}

object Shortcuts {
    private val iconCache = mutableMapOf<Boolean, Icon>()

    /**
     * Raymond's black silhouette line-art (front 3/4 Mustang top /
     * Escape bottom, art/process_shortcuts.py) recolored ice-white
     * with transparent detail lines, on a dark frosted-ring disc —
     * black-on-dark wouldn't read at shortcut size. Falls back to the
     * traced car vector if the processed asset is absent.
     */
    private fun shortcutIcon(ctx: Context, mustang: Boolean): Icon =
        iconCache.getOrPut(mustang) {
            val resId = ctx.resources.getIdentifier(
                if (mustang) "shortcut_mustang" else "shortcut_escape",
                "drawable", ctx.packageName
            )
            val bmp = if (resId != 0) android.graphics.BitmapFactory.decodeResource(
                ctx.resources, resId
            ) else null
            val s = 256
            val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.color = 0xFF101214.toInt()
            c.drawCircle(s / 2f, s / 2f, s / 2f, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 5f
            p.color = 0x66B3E5FC.toInt()
            c.drawCircle(s / 2f, s / 2f, s / 2f - 5f, p)
            if (bmp != null) {
                val w = s * 0.90f
                val h = w * bmp.height / bmp.width
                c.drawBitmap(
                    bmp, null,
                    RectF((s - w) / 2, (s - h) / 2, (s + w) / 2, (s + h) / 2),
                    Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                )
            } else {
                val car = ctx.getDrawable(CarArt.vectorRes(mustang))
                if (car != null) {
                    val w = (s * 0.88f).toInt()
                    val h = w * 200 / 480
                    car.setBounds((s - w) / 2, (s - h) / 2, (s + w) / 2, (s + h) / 2)
                    car.draw(c)
                }
            }
            Icon.createWithBitmap(out)
        }

    /**
     * Capability-gated dynamic shortcuts (Android cap: 4).
     * - Both cars remote-start: Start/Stop Escape, Start/Stop Mustang
     *   (Extend lives in app/widgets/Wear/Now Bar/QS tile).
     * - One car remote-starts: Start/Extend/Stop for it + Lock for the
     *   other car if it can lock (else Lock for the start car).
     * - None remote-start: Lock/Unlock per lockable car.
     * - Neither capability: single "Open Car Remote".
     * Unsupported pinned shortcuts are disabled with an explanation.
     */
    fun publish(ctx: Context) {
        val sm = ctx.getSystemService(ShortcutManager::class.java) ?: return
        val vehicles = Store.vehicles(ctx)
        val shortcuts = mutableListOf<ShortcutInfo>()
        fun add(
            id: String, label: String, vin: String, command: String, carLabel: String,
            mustang: Boolean = carLabel.contains("Mustang", true)
        ) {
            val intent = Intent(ctx, ActionActivity::class.java).apply {
                action = "com.raymondzook.carremote.ACTION_COMMAND"
                putExtra("vin", vin)
                putExtra("command", command)
                putExtra("label", carLabel)
            }
            shortcuts.add(
                ShortcutInfo.Builder(ctx, id)
                    .setShortLabel(label)
                    .setLongLabel(label)
                    .setIcon(shortcutIcon(ctx, mustang))
                    .setIntent(intent)
                    .setRank(shortcuts.size)
                    .build()
            )
        }
        if (vehicles.isEmpty()) {
            // Placeholders so Modes and Routines can see the app before login.
            add("start_escape", "Start Escape", "", "remoteStart", "Escape")
            add("stop_escape", "Stop Escape", "", "cancelRemoteStart", "Escape")
            add("start_mustang", "Start Mustang", "", "remoteStart", "Mustang")
            add("stop_mustang", "Stop Mustang", "", "cancelRemoteStart", "Mustang")
        } else {
            val startable = vehicles.filter { it.canRemoteStart }
            val lockable = vehicles.filter { it.canRemoteLock }
            when {
                startable.size >= 2 -> for (v in startable.take(2)) {
                    val m = v.detail.contains("Mustang", true) || v.label.contains("Mustang", true)
                    add("start_${v.vin.takeLast(6)}", "Start ${v.label}", v.vin, "remoteStart", v.label, m)
                    add("stop_${v.vin.takeLast(6)}", "Stop ${v.label}", v.vin, "cancelRemoteStart", v.label, m)
                }
                startable.size == 1 -> {
                    val v = startable[0]
                    val m = v.detail.contains("Mustang", true) || v.label.contains("Mustang", true)
                    add("start_${v.vin.takeLast(6)}", "Start ${v.label}", v.vin, "remoteStart", v.label, m)
                    add("extend_${v.vin.takeLast(6)}", "Extend ${v.label}", v.vin, "extendRemoteStart", v.label, m)
                    add("stop_${v.vin.takeLast(6)}", "Stop ${v.label}", v.vin, "cancelRemoteStart", v.label, m)
                    val other = lockable.firstOrNull { it.vin != v.vin }
                        ?: lockable.firstOrNull()
                    if (other != null) {
                        add(
                            "lock_${other.vin.takeLast(6)}", "Lock ${other.label}",
                            other.vin, "lock", other.label,
                            other.detail.contains("Mustang", true) ||
                                other.label.contains("Mustang", true)
                        )
                    }
                }
                lockable.isNotEmpty() -> for (v in lockable.take(2)) {
                    val m = v.detail.contains("Mustang", true) || v.label.contains("Mustang", true)
                    add("lock_${v.vin.takeLast(6)}", "Lock ${v.label}", v.vin, "lock", v.label, m)
                    add("unlock_${v.vin.takeLast(6)}", "Unlock ${v.label}", v.vin, "unlock", v.label, m)
                }
                else -> {
                    val intent = Intent(ctx, MainActivity::class.java).apply {
                        action = Intent.ACTION_VIEW
                    }
                    shortcuts.add(
                        ShortcutInfo.Builder(ctx, "open_app")
                            .setShortLabel("Open Car Remote")
                            .setLongLabel("Open Car Remote")
                            .setIcon(Icon.createWithResource(ctx, R.drawable.ic_power))
                            .setIntent(intent).setRank(0).build()
                    )
                }
            }
            // Disable pinned shortcuts for unsupported actions.
            try {
                val disable = mutableListOf<String>()
                for (v in vehicles) {
                    if (!v.canRemoteStart) {
                        disable += listOf(
                            "start_${v.vin.takeLast(6)}", "stop_${v.vin.takeLast(6)}",
                            "extend_${v.vin.takeLast(6)}"
                        )
                        if (v.label.equals("Mustang", true)) disable += listOf("start_mustang", "stop_mustang")
                        if (v.label.equals("Escape", true)) disable += listOf("start_escape", "stop_escape")
                    }
                    if (!v.canRemoteLock) {
                        disable += listOf("lock_${v.vin.takeLast(6)}", "unlock_${v.vin.takeLast(6)}")
                    }
                }
                if (disable.isNotEmpty()) {
                    sm.disableShortcuts(disable, "Not available for this car (Ford reports no such capability). Open Car Remote.")
                }
            } catch (e: Exception) { /* never crash */ }
        }
        try {
            // v3.8: 4 static shortcuts (shortcuts.xml) share the
            // per-activity cap with dynamic ones. Trim dynamic to
            // the remaining slots (Extend first — it has no static
            // twin) so publishing never fails wholesale and Modes
            // and Routines keep working via static + dynamic.
            val cap = try { sm.maxShortcutCountPerActivity } catch (e: Exception) { 4 }
            val slots = (cap - 4).coerceAtLeast(0)
            val toPublish = if (shortcuts.size <= slots) shortcuts else {
                fun prio(id: String) = when {
                    id.startsWith("extend_") -> 0
                    id.startsWith("start_") -> 1
                    id.startsWith("stop_") -> 2
                    id.startsWith("lock_") -> 3
                    id.startsWith("unlock_") -> 4
                    else -> 5
                }
                // Rank gaps are fine; launcher sorts by rank.
                shortcuts.sortedBy { prio(it.id) }.take(slots)
            }
            sm.dynamicShortcuts = toPublish
        } catch (e: Exception) {
            // Shortcut publishing must never crash the app.
        }
    }
}

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Notify.ensureChannel(this)
        LiveNotify.ensureChannel(this)
        Shortcuts.publish(this)
        Surfaces.refresh(this)
        HourlyRefresh.schedule(this)
    }
}

/**
 * No-UI entry point for Modes and Routines shortcuts, App Actions
 * (Gemini/Google Assistant) fulfillment, static shortcuts, and the
 * exported deep links any assistant/automation app can fire:
 *   carremote://command/start|stop|extend|lock|unlock|status?car=escape|mustang
 * car is optional (default car for that command). Everything routes
 * into CommandService, so capability gating, confirmation
 * notifications and the manually-started hide logic all apply.
 */
class ActionActivity : Activity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        handle(intent)
        finish()
    }

    override fun onNewIntent(newIntent: Intent?) {
        super.onNewIntent(newIntent)
        handle(newIntent)
        finish()
    }

    private fun handle(intent: Intent?) {
        // Legacy Modes and Routines dynamic-shortcut extras.
        val extraCommand = intent?.getStringExtra("command")
        if (extraCommand != null) {
            CommandService.start(
                this, intent.getStringExtra("vin") ?: "", extraCommand,
                intent.getStringExtra("label"), source = "shortcut"
            )
            return
        }
        // Deep link / App Actions fulfillment.
        val data = intent?.data
        val action = (data?.pathSegments?.firstOrNull()
            ?: intent?.getStringExtra("action") ?: "status").lowercase()
        val carParam = data?.getQueryParameter("car")
            ?: intent?.getStringExtra("car")
        val command = when (action) {
            "start", "remotestart", "remote_start" -> "remoteStart"
            "stop", "cancel", "cancelremotestart" -> "cancelRemoteStart"
            "extend", "extendremotestart" -> "extendRemoteStart"
            "lock" -> "lock"
            "unlock" -> "unlock"
            "status" -> "status"
            else -> null
        }
        if (command == null) {
            Notify.show(
                this, "Car Remote ✗",
                "Unknown command \"$action\". Use carremote://command/" +
                    "start|stop|extend|lock|unlock|status?car=escape|mustang"
            )
            return
        }
        val vehicle = resolveVehicle(carParam, command)
        if (vehicle == null) {
            val msg = when {
                !Store.signedIn(this) ->
                    "Not signed in. Open Car Remote and sign in to Ford first."
                carParam.isNullOrBlank() ->
                    "No car available for that command. Open Car Remote and refresh your garage."
                else ->
                    "Couldn't find a car matching \"$carParam\". Try car=escape or car=mustang."
            }
            Notify.show(this, "Car Remote ✗", msg)
            return
        }
        if (command == "status") {
            reportStatus(vehicle, allCars = carParam.isNullOrBlank())
            // Also open the app (it refreshes on open) so a voice
            // "is my car running" lands on the live state.
            try {
                startActivity(
                    Intent(this, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (e: Exception) { /* notification still posts */ }
            return
        }
        CommandService.start(this, vehicle.vin, command, vehicle.label, source = "assistant")
    }

    /**
     * Resolve ?car= (escape/mustang/label/detail substring, or an
     * inline-inventory id) to a vehicle. Blank/"car" = default for
     * the command: first remote-start car for start/stop/extend,
     * first lockable for lock/unlock, first car for status.
     */
    private fun resolveVehicle(carParam: String?, command: String): Vehicle? {
        val vehicles = Store.vehicles(this)
        if (vehicles.isEmpty()) return null
        val q = carParam?.trim()?.lowercase()
        if (!q.isNullOrBlank() && q != "car" && q != "my car" && q != "the car") {
            return vehicles.firstOrNull { v ->
                v.label.equals(q, true) || v.detail.contains(q, true) ||
                    q.contains(v.label.lowercase()) ||
                    (q.contains("escape") &&
                        (v.label.contains("Escape", true) || v.detail.contains("Escape", true))) ||
                    (q.contains("mustang") &&
                        (v.label.contains("Mustang", true) || v.detail.contains("Mustang", true)))
            }
        }
        return when (command) {
            "remoteStart", "cancelRemoteStart", "extendRemoteStart" ->
                vehicles.firstOrNull { it.canRemoteStart } ?: vehicles.firstOrNull()
            "lock", "unlock" ->
                vehicles.firstOrNull { it.canRemoteLock } ?: vehicles.firstOrNull()
            else -> vehicles.firstOrNull()
        }
    }

    /** Fresh status fetch + result notification (hands-free answer). */
    private fun reportStatus(vehicle: Vehicle, allCars: Boolean) {
        val app = applicationContext
        val targets = if (allCars) Store.vehicles(app) else listOf(vehicle)
        Thread {
            val lines = targets.map { v ->
                val st = try {
                    FordApi.fetchState(app, v)
                } catch (e: Exception) {
                    Store.state(app, v.vin)
                }
                statusLine(v, st)
            }
            Surfaces.refresh(app, publishWear = true)
            Notify.show(app, "Car Remote status", lines.joinToString("\n"))
        }.start()
    }

    private fun statusLine(v: Vehicle, st: CarState?): String {
        if (st == null) return "${v.label}: no state yet — open Car Remote to refresh."
        val run = when {
            st.manuallyStarted -> "manually started (running)"
            st.remoteStartActive ->
                "remote-started, turns off in ${Fmt.countdown(st.shutoffRemainingMs())}" +
                    " (off at ${Fmt.clock(st.shutoffAt!!)}" +
                    (if (st.shutoffEstimated) ", estimated" else "") + ")"
            st.running -> "running"
            else -> "off"
        }
        val lock = when (st.lockState) {
            "LOCKED" -> "locked"
            "UNLOCKED" -> "unlocked"
            "PARTLY" -> "partly locked"
            else -> "lock state unknown"
        }
        val fuel = st.fuelPct?.let { ", fuel ${Fmt.num(it)}%" } ?: ""
        return "${v.label}: $run, $lock$fuel (${Fmt.age(st.fetchedAt)})."
    }
}

/**
 * Single command engine for app, shortcuts/routines, QS tiles, widgets,
 * Now Bar actions and Wear relay. Capability gating is enforced here as
 * defense in depth even if a stale surface offers an unsupported action.
 */
class CommandService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val vin = intent?.getStringExtra("vin") ?: ""
        val command = intent?.getStringExtra("command") ?: "remoteStart"
        val labelHint = intent?.getStringExtra("label")
        val source = intent?.getStringExtra("source") ?: "app"
        val replyNode = intent?.getStringExtra("replyNode")
        startForeground(NOTIF_ID, Notify.progress(this, "Sending ${FordApi.verb(command)} command…"))
        executor.execute {
            try {
                runCommand(vin, command, labelHint, source, replyNode)
            } finally {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
        }
        return START_NOT_STICKY
    }

    private fun runCommand(vin: String, command: String, labelHint: String?, source: String, replyNode: String?) {
        val vehicles = Store.vehicles(this)
        val vehicle = vehicles.firstOrNull { it.vin == vin }
            ?: vehicles.firstOrNull { labelHint != null && it.label.equals(labelHint, true) }
        if (vehicle == null) {
            val msg = if (!Store.signedIn(this))
                "Not signed in. Open Car Remote and sign in to Ford first."
            else
                "Vehicle not found. Open Car Remote and refresh your garage."
            Notify.show(this, "Car Remote", msg)
            replyNode?.let { WearSync.replyResult(this, it, false, msg, null) }
            return
        }
        if (!inFlight.add(vehicle.vin)) {
            val msg = "A command for ${vehicle.label} is already in progress — wait for its result."
            Notify.show(this, "Car Remote", msg)
            replyNode?.let { WearSync.replyResult(this, it, false, msg, Store.state(this, vehicle.vin)) }
            return
        }
        try {
            // Manually-started guard (v3.7 setting, enforced in the
            // engine so assistant/deep-link/stale-surface Stop and
            // Extend are refused too, not just hidden in the UI):
            // Ford can't stop or extend a manual ignition.
            if (command in listOf("cancelRemoteStart", "extendRemoteStart") &&
                Store.hideStopExtend(this, Store.state(this, vehicle.vin))
            ) {
                fail(
                    vehicle, command,
                    "${vehicle.label} was manually started — Ford can't " +
                        "${FordApi.verb(command)} a manual start remotely. " +
                        "Turn it off in the car. (Settings → \"Hide Stop/Extend " +
                        "when manually started\" controls this.)",
                    replyNode
                )
                return
            }
            // Capability gating (strict: missing/ambiguous = unsupported).
            val unsupported = when (command) {
                "remoteStart", "cancelRemoteStart", "extendRemoteStart" -> !vehicle.canRemoteStart
                "lock", "unlock" -> !vehicle.canRemoteLock
                else -> false
            }
            if (unsupported) {
                val what = if (command in listOf("lock", "unlock")) "remote lock/unlock" else "remote start"
                val msg = "${vehicle.label} doesn't report $what capability in Ford's system, so the " +
                    "${FordApi.verb(command)} command was not sent. It may need activation in the Ford app, " +
                    "or may not be equipped (manual-transmission cars can't remote-start)."
                fail(vehicle, command, msg, replyNode)
                return
            }
            val prevShutoff = Store.state(this, vehicle.vin)?.shutoffAt
            val outcome = FordApi.sendCommand(this, vehicle, command) { phase ->
                Store.setWidgetPhase(
                    this, vehicle.vin, phase,
                    if (phase == "sending") "Sending…" else "Waiting for car…"
                )
                CommandEvents.emit(vehicle.vin, command, phase)
                Widgets.updateAll(this)
                Widgets.animateFeedback(this)
                Tiles.requestListening(this)
            }
            var message = outcome.message
            if (outcome.success) {
                when (command) {
                    "remoteStart", "extendRemoteStart" -> {
                        val st = Store.state(this, vehicle.vin)
                        val nowMs = System.currentTimeMillis()
                        val durMs = Store.startDurationMin(this) * 60_000L
                        // Sanity-validate Ford's shutoff (v3.1: stale
                        // countdown showed 8 min right after a start
                        // with a 15-min setting). Fresh start: remaining
                        // must be ~the full duration. Extend: must push
                        // past the previous shutoff. Otherwise use a
                        // labeled estimate: confirmation + setting.
                        val fordOk = when {
                            st?.shutoffAt == null -> false
                            command == "remoteStart" ->
                                st.shutoffAt >= nowMs + durMs - 120_000 &&
                                    st.shutoffAt <= nowMs + durMs + 16 * 60_000L
                            else ->
                                st.shutoffAt > nowMs + 60_000 &&
                                    (prevShutoff == null || st.shutoffAt > prevShutoff)
                        }
                        if (!fordOk) {
                            val base = if (command == "extendRemoteStart" && prevShutoff != null &&
                                prevShutoff > nowMs
                            ) prevShutoff else nowMs
                            Store.setEstimatedShutoff(this, vehicle.vin, base + durMs)
                        }
                        val now = Store.state(this, vehicle.vin)
                        now?.shutoffAt?.let {
                            message += " Off at ${Fmt.clock(it)}" +
                                if (now.shutoffEstimated) " (estimated)." else "."
                        }
                        LiveNotify.start(this, vehicle)
                    }
                    "cancelRemoteStart" -> {
                        Store.clearShutoff(this, vehicle.vin)
                        Store.state(this, vehicle.vin)?.let {
                            Store.saveState(
                                this,
                                it.copy(ignition = "OFF", shutoffAt = null, remoteStart = false)
                            )
                        }
                        LiveNotify.turnedOff(this, vehicle)
                    }
                }
                Store.setWidgetPhase(this, vehicle.vin, "success", shortResult(command, true))
                CommandEvents.emit(vehicle.vin, command, "success", message)
            } else {
                Store.setWidgetPhase(this, vehicle.vin, "failure", shortResult(command, false))
                CommandEvents.emit(vehicle.vin, command, "failure", message)
            }
            Store.setLastResult(this, vehicle.vin, stamp(message))
            // In-app commands already show the result; still notify for
            // every source so locked-screen/routine use is covered (v1).
            Notify.show(this, if (outcome.success) "Car Remote ✓" else "Car Remote ✗", message)
            replyNode?.let {
                WearSync.replyResult(this, it, outcome.success, message, Store.state(this, vehicle.vin))
            }
        } catch (e: FordApi.ApiException) {
            fail(vehicle, command, e.message ?: "Failed", replyNode)
        } catch (e: Exception) {
            fail(
                vehicle, command,
                "Could not ${FordApi.verb(command)} ${vehicle.label}: ${e.message ?: "network error"}. Check mobile data and try again.",
                replyNode
            )
        } finally {
            inFlight.remove(vehicle.vin)
            Surfaces.refresh(this, publishWear = true)
            Widgets.schedulePhaseClear(this, vehicle.vin)
        }
    }

    private fun fail(vehicle: Vehicle, command: String, msg: String, replyNode: String?) {
        Store.setLastResult(this, vehicle.vin, stamp(msg))
        Store.setWidgetPhase(this, vehicle.vin, "failure", "Failed")
        CommandEvents.emit(vehicle.vin, command, "failure", msg)
        Notify.show(this, "Car Remote ✗", msg)
        replyNode?.let { WearSync.replyResult(this, it, false, msg, Store.state(this, vehicle.vin)) }
    }

    private fun shortResult(command: String, ok: Boolean): String = when (command) {
        "remoteStart" -> if (ok) "Started ✓" else "Start failed"
        "extendRemoteStart" -> if (ok) "Extended ✓" else "Extend failed — may already be at max run time"
        "cancelRemoteStart" -> if (ok) "Stopped ✓" else "Stop failed"
        "lock" -> if (ok) "Locked ✓" else "Lock failed"
        "unlock" -> if (ok) "Unlocked ✓" else "Unlock failed"
        else -> if (ok) "Done ✓" else "Failed"
    }

    private fun stamp(text: String): String {
        val fmt = SimpleDateFormat("MMM d, h:mm a", Locale.US)
        return "$text (${fmt.format(Date())})"
    }

    companion object {
        private const val NOTIF_ID = 4242
        private val executor = Executors.newCachedThreadPool()
        private val inFlight: MutableSet<String> = ConcurrentHashMap.newKeySet()

        fun isInFlight(vin: String): Boolean = inFlight.contains(vin)

        fun start(
            ctx: Context, vin: String, command: String, labelHint: String? = null,
            source: String = "app", replyNode: String? = null
        ) {
            // Immediate widget feedback before the service even starts.
            val v = Store.vehicles(ctx).firstOrNull { it.vin == vin }
                ?: Store.vehicles(ctx).firstOrNull { labelHint != null && it.label.equals(labelHint, true) }
            if (v != null) {
                Store.setWidgetPhase(ctx, v.vin, "sending", "Sending…")
                Widgets.updateAll(ctx)
                Widgets.animateFeedback(ctx)
            }
            val intent = Intent(ctx, CommandService::class.java).apply {
                putExtra("vin", vin)
                putExtra("command", command)
                putExtra("label", labelHint)
                putExtra("source", source)
                putExtra("replyNode", replyNode)
            }
            try {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(intent)
                else ctx.startService(intent)
            } catch (e: Exception) {
                Notify.show(ctx, "Car Remote ✗", "Could not start command service: ${e.message}")
            }
        }
    }
}

object Tiles {
    fun requestListening(ctx: Context) {
        try {
            TileService.requestListeningState(ctx, ComponentName(ctx, EscapeTileService::class.java))
            TileService.requestListeningState(ctx, ComponentName(ctx, MustangTileService::class.java))
        } catch (e: Exception) { /* tiles may not be added */ }
    }
}

/**
 * Dynamic QS tile per car: silhouette icon, vehicle name, live-state
 * subtitle. Tap: off → Start, running → Extend (Stop via Now Bar /
 * widget / app). No remote start → repurposed to lock/unlock toggle if
 * supported, else UNAVAILABLE with explanation. Cache-only on panel
 * open — no Ford fetch.
 */
abstract class CarTileService(private val labelHint: String) : TileService() {
    override fun onTileAdded() {
        super.onTileAdded()
        refreshTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    private fun tileVehicle(): Vehicle? = Store.vehicles(this).firstOrNull {
        it.label.equals(labelHint, true) || it.detail.contains(labelHint, true)
    }

    private fun refreshTile() {
        val vehicle = tileVehicle()
        val st = vehicle?.let { Store.state(this, it.vin) }
        qsTile?.apply {
            label = vehicle?.label ?: labelHint
            // v3.1: Raymond's silhouette as white-on-alpha mask, NEW
            // resource names — Samsung caches QS tile icons by
            // resource, so reusing ic_tile_* kept the old icon.
            icon = Icon.createWithResource(
                this@CarTileService,
                if (labelHint.equals("Mustang", true)) R.drawable.tile_mustang_v31 else R.drawable.tile_escape_v31
            )
            val sending = vehicle != null && CommandService.isInFlight(vehicle.vin)
            when {
                !Store.signedIn(this@CarTileService) -> {
                    state = Tile.STATE_UNAVAILABLE
                    if (Build.VERSION.SDK_INT >= 29) subtitle = "Sign in first"
                }
                vehicle == null -> {
                    state = Tile.STATE_UNAVAILABLE
                    if (Build.VERSION.SDK_INT >= 29) subtitle = "Not in garage"
                }
                vehicle.canRemoteStart -> {
                    state = if (st?.running == true) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                    if (Build.VERSION.SDK_INT >= 29) subtitle = when {
                        sending -> "Sending…"
                        // Manually started + hide setting: no Extend
                        // on tap (see onClick) — say so plainly.
                        Store.hideStopExtend(this@CarTileService, st) ->
                            if (vehicle.canRemoteLock)
                                "Manually started · tap to ${if (st?.lockState == "LOCKED") "unlock" else "lock"}"
                            else "Manually started"
                        st?.remoteStartActive == true ->
                            "Running · off in ${Fmt.countdown(st.shutoffRemainingMs())} · tap to extend"
                        st?.running == true -> "Running · tap to extend"
                        st?.lockState == "LOCKED" -> "Off · Locked · tap to start"
                        st?.lockState == "UNLOCKED" -> "Off · Unlocked · tap to start"
                        else -> "Tap to start"
                    }
                }
                vehicle.canRemoteLock -> {
                    // Keep the car silhouette icon (v3.1); subtitle says lock.
                    state = if (st?.lockState == "LOCKED") Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                    if (Build.VERSION.SDK_INT >= 29) subtitle = when {
                        sending -> "Sending…"
                        st?.lockState == "LOCKED" -> "Locked · tap to unlock"
                        st?.lockState == "UNLOCKED" -> "Unlocked · tap to lock"
                        else -> "No remote start · tap to lock"
                    }
                }
                else -> {
                    state = Tile.STATE_UNAVAILABLE
                    if (Build.VERSION.SDK_INT >= 29) subtitle = "No remote features"
                }
            }
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val vehicle = tileVehicle()
        if (vehicle == null || !Store.signedIn(this)) {
            Notify.show(this, "Car Remote", "Open Car Remote and sign in / refresh garage first.")
            return
        }
        val st = Store.state(this, vehicle.vin)
        when {
            // Manually started + hide setting: tap must not Extend
            // (Ford can't extend a manual ignition) — lock toggle
            // if supported, else explain.
            vehicle.canRemoteStart && Store.hideStopExtend(this, st) -> {
                if (vehicle.canRemoteLock) {
                    val cmd = if (st?.lockState == "LOCKED") "unlock" else "lock"
                    CommandService.start(this, vehicle.vin, cmd, labelHint, source = "tile")
                } else Notify.show(
                    this, "Car Remote",
                    "${vehicle.label} was manually started — Ford can't stop or extend " +
                        "a manual start remotely."
                )
            }
            vehicle.canRemoteStart -> {
                val cmd = if (st?.running == true) "extendRemoteStart" else "remoteStart"
                CommandService.start(this, vehicle.vin, cmd, labelHint, source = "tile")
            }
            vehicle.canRemoteLock -> {
                val cmd = if (st?.lockState == "LOCKED") "unlock" else "lock"
                CommandService.start(this, vehicle.vin, cmd, labelHint, source = "tile")
            }
            else -> Notify.show(
                this, "Car Remote",
                "${vehicle.label} has no remote start or remote lock in Ford's system. " +
                    "Activate it in the Ford app / car screen, then refresh the garage in Car Remote."
            )
        }
        refreshTile()
    }
}

class EscapeTileService : CarTileService("Escape")
class MustangTileService : CarTileService("Mustang")
