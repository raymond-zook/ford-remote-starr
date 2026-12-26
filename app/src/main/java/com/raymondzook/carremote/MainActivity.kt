package com.raymondzook.carremote

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var container: LinearLayout
    // Cached pool: cars refresh in parallel on open (single-flight
    // per VIN in FordApi prevents duplicate Ford requests); a single
    // thread made the second car wait out the first car's retries.
    private val io = Executors.newCachedThreadPool()
    private val handler = Handler(Looper.getMainLooper())
    private var loadingState = false
    private val refreshErrors = mutableMapOf<String, String>()

    // Live refs for phase/countdown updates without full re-render.
    private val rings = mutableMapOf<String, RingView>()
    private val phaseTexts = mutableMapOf<String, TextView>()
    private val countdownTexts = mutableMapOf<String, TextView>()
    private val countdownRings = mutableMapOf<String, RingView>()
    private val prevLock = mutableMapOf<String, String?>()
    private var cardIndex = 0

    private val phaseListener = CommandEvents.Listener { vin, _, phase, message ->
        runOnUiThread {
            val ring = rings[vin]
            val label = phaseTexts[vin]
            when (phase) {
                "sending" -> { ring?.mode = RingView.Mode.SPINNING; label?.text = "Sending…" }
                "waiting" -> { ring?.mode = RingView.Mode.SPINNING; label?.text = "Waiting for car…" }
                "success" -> {
                    ring?.mode = RingView.Mode.CHECK; label?.text = message
                    handler.postDelayed({ render() }, 1400)
                }
                "failure" -> {
                    ring?.mode = RingView.Mode.CROSS; label?.text = message
                    ring?.let { Anim.shake(it) }
                    handler.postDelayed({ render() }, 2200)
                }
            }
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            for ((vin, tv) in countdownTexts) {
                val st = Store.state(this@MainActivity, vin)
                if (st?.remoteStartActive == true) {
                    tv.text = countdownText(st)
                    val total = Store.startDurationMin(this@MainActivity) * 60_000L
                    countdownRings[vin]?.fraction =
                        (st.shutoffRemainingMs().toFloat() / maxOf(total, st.shutoffRemainingMs()))
                } else if (st != null && st.shutoffAt != null) {
                    render() // timer just expired
                    break
                }
            }
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        val frame = FrameLayout(this)
        frame.addView(
            AnimatedBgView(this),
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        val scroll = ScrollView(this)
        container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // Title sits well below the status bar (Raymond: further down).
            setPadding(dp(18), dp(52), dp(18), dp(36))
        }
        // Respect the status-bar inset on top of the generous base padding.
        container.setOnApplyWindowInsetsListener { v, insets ->
            val top = if (Build.VERSION.SDK_INT >= 30)
                insets.getInsets(android.view.WindowInsets.Type.statusBars()).top
            else @Suppress("DEPRECATION") insets.systemWindowInsetTop
            v.setPadding(dp(18), dp(52) + top, dp(18), dp(36))
            insets
        }
        scroll.addView(container)
        frame.addView(scroll)
        setContentView(frame)
        render()
    }

    override fun onResume() {
        super.onResume()
        CommandEvents.add(phaseListener)
        handler.post(ticker)
        render()
        // Every app open: redraw widgets + force QS tiles to re-listen
        // so icon/label/subtitle refresh after an app update (v3.1).
        Surfaces.refresh(this)
        maybeRefreshState(force = false)
    }

    override fun onPause() {
        super.onPause()
        CommandEvents.remove(phaseListener)
        handler.removeCallbacks(ticker)
    }

    private fun dp(v: Int): Int = Palette.dp(this, v)

    private fun text(
        s: String, size: Float = 16f, color: Int = Palette.TEXT,
        bold: Boolean = false
    ): TextView = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        // Readability over translucent liquid glass.
        setShadowLayer(3f, 0f, 1f, 0xCC000000.toInt())
        setPadding(0, dp(3), 0, dp(3))
    }

    /** Translucent glass chip: alpha body, frosted edge. */
    private fun roundedBg(color: Int, radiusDp: Int = 20): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(radiusDp).toFloat()
            // Force translucency so the textured backdrop shows through.
            setColor((color and 0x00FFFFFF) or 0x66000000)
            setStroke(dp(1), 0x9981D4FA.toInt())
        }

    private fun card(mustang: Boolean = false): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        // Liquid-glass card: translucent, frosted ice edge, gloss+bubble.
        background = getDrawable(
            if (mustang) R.drawable.bg_card_mustang else R.drawable.bg_card
        )
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(8), 0, dp(8)) }
        Anim.entrance(this, cardIndex++)
    }

    private fun actionButton(label: String, bgRes: Int, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label; textSize = 17f; minHeight = dp(56)
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(typeface, Typeface.BOLD)
            background = getDrawable(bgRes)
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(0, dp(5), 0, dp(5)) }
            Anim.pressable(this)
            setOnClickListener { onClick() }
        }

    private fun halfButton(label: String, bgRes: Int, first: Boolean, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label; textSize = 16f; minHeight = dp(52)
            setTextColor(0xFFFFFFFF.toInt())
            background = getDrawable(bgRes)
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                .apply { setMargins(if (first) 0 else dp(5), dp(5), if (first) dp(5) else 0, dp(5)) }
            Anim.pressable(this)
            setOnClickListener { onClick() }
        }

    private fun render() {
        rings.clear(); phaseTexts.clear(); countdownTexts.clear(); countdownRings.clear()
        cardIndex = 0
        container.removeAllViews()
        // Title + ⚙ gear into the settings page (v3.7).
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(text("Car Remote", 30f, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        titleRow.addView(Button(this).apply {
            text = "⚙"; textSize = 22f
            setTextColor(Palette.TEXT); background = getDrawable(R.drawable.bg_btn_plain)
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(dp(56), dp(52))
            contentDescription = "Settings"
            Anim.pressable(this)
            setOnClickListener {
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            }
        })
        container.addView(titleRow)
        container.addView(
            text(
                "Start, extend, stop, lock and unlock via Ford's cloud — with live state, " +
                    "home-screen widgets, a Wear OS app + tile, and shortcuts for Samsung " +
                    "Modes and Routines (Then → Open an app or do an app action → Car Remote).",
                14f, Palette.MUTED
            )
        )

        val signedIn = Store.signedIn(this)
        val authCard = card()
        authCard.addView(
            text(
                if (signedIn) "Ford account: signed in ✓" else "Ford account: not signed in",
                18f, bold = true
            )
        )
        if (!signedIn) {
            authCard.addView(
                text(
                    "Recommended: create a second Ford account with a spare email, invite it as an additional driver " +
                        "for both cars from your main Ford app account, accept the invites, then sign in here with that " +
                        "second account. This app uses Ford's unofficial API (same as Home Assistant's Ford integration); " +
                        "Ford can temporarily lock accounts used by unofficial clients, and a spare account keeps your main one safe.",
                    14f, 0xFF81D4FA.toInt()
                )
            )
            authCard.addView(actionButton("Sign in to Ford", R.drawable.bg_btn_start) {
                startActivity(Intent(this, LoginActivity::class.java))
            })
        } else {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(halfButton("Refresh garage", R.drawable.bg_btn_plain, true) { refreshGarage() })
            row.addView(halfButton("Sign out", R.drawable.bg_btn_plain, false) {
                AlertDialog.Builder(this)
                    .setTitle("Sign out?")
                    .setMessage("Tokens stored on this phone will be deleted. Shortcuts, widgets and the watch will stop working until you sign in again.")
                    .setPositiveButton("Sign out") { _, _ ->
                        Store.signOut(this)
                        Shortcuts.publish(this)
                        Surfaces.refresh(this, publishWear = true)
                        render()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            })
            authCard.addView(row)
            authCard.addView(actionButton("Refresh Ford images", R.drawable.bg_btn_plain) {
                refreshFordImages()
            })
            Store.diag(this, "garage")?.let {
                authCard.addView(text(it, 12f, Palette.FAINT))
            }
        }
        container.addView(authCard)

        val vehicles = Store.vehicles(this)
        if (signedIn && vehicles.isEmpty()) {
            container.addView(text("No vehicles loaded yet — tap Refresh garage.", 16f, 0xFF81D4FA.toInt()))
        }
        for (v in vehicles) container.addView(vehicleCard(v))
        // Settings (timer duration, manual-start switch, Now Bar
        // guidance) live on the ⚙ settings page since v3.7.
        container.addView(infoCard())
    }

    private fun countdownText(st: CarState): String =
        "Turns off in ${Fmt.countdown(st.shutoffRemainingMs())} · off at ${Fmt.clock(st.shutoffAt!!)}" +
            if (st.shutoffEstimated) " (estimated)" else ""

    private fun vehicleCard(v: Vehicle): LinearLayout {
        val mustang = v.detail.contains("Mustang", true) || v.label.contains("Mustang", true)
        val c = card(mustang)
        val st = Store.state(this, v.vin)
        val running = st?.running == true

        // Header: silhouette + name + rename
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        val carView = CarView(this, mustang, v.vin).apply {
            layoutParams = LinearLayout.LayoutParams(dp(168), dp(70))
            this.running = running
            contentDescription = "${v.label} ${if (running) "running" else "off"}"
        }
        header.addView(carView)
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(dp(10), 0, 0, 0)
        }
        titleCol.addView(text(v.label, 24f, bold = true))
        titleCol.addView(text(v.detail, 13f, Palette.MUTED))
        header.addView(titleCol)
        header.addView(Button(this).apply {
            text = "Rename"; textSize = 13f
            setTextColor(Palette.TEXT); background = getDrawable(R.drawable.bg_btn_plain)
            stateListAnimator = null
            Anim.pressable(this)
            setOnClickListener { renameDialog(v) }
        })
        c.addView(header)

        // Status pill: pulsing dot + words (never color alone) + lock icon
        val pillRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(2))
        }
        val dot = PulseDotView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
            color = when {
                running -> Palette.GREEN
                st?.lockState == "UNLOCKED" || st?.lockState == "PARTLY" -> Palette.ICE
                else -> Palette.FAINT
            }
            pulsing = running
        }
        pillRow.addView(dot)
        val hideStopExtend = Store.hideStopExtend(this, st)
        val pillText = when {
            st == null -> "State unknown yet"
            hideStopExtend -> "Manually started"
            running && st.remoteStartActive -> "Running · remote start"
            running -> "Running"
            st.lockState == "LOCKED" -> "Off · Locked"
            st.lockState == "UNLOCKED" -> "Off · Unlocked"
            st.lockState == "PARTLY" -> "Off · Partly locked"
            else -> "Off"
        }
        pillRow.addView(text(pillText, 16f, bold = true).apply {
            setPadding(dp(4), 0, dp(8), 0)
        })
        val lockIcon = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22))
            setImageResource(
                if (st?.lockState == "LOCKED") R.drawable.ic_lock else R.drawable.ic_unlock
            )
            contentDescription = when (st?.lockState) {
                "LOCKED" -> "Locked"; "UNLOCKED" -> "Unlocked"
                "PARTLY" -> "Partly locked"; else -> "Lock state unknown"
            }
            // Crossfade when lock state changed since last render.
            if (prevLock[v.vin] != null && prevLock[v.vin] != st?.lockState && Anim.enabled(context)) {
                alpha = 0f
                animate().alpha(1f).setDuration(Anim.dur(context, 450)).start()
            }
        }
        prevLock[v.vin] = st?.lockState
        pillRow.addView(lockIcon)
        pillRow.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        })
        val ageText = text(
            if (loadingState) "updating…" else st?.let { Fmt.age(it.fetchedAt) } ?: "never updated", 12f,
            if (st != null && System.currentTimeMillis() - st.fetchedAt > 30 * 60_000)
                Palette.ICE else Palette.FAINT)
        pillRow.addView(ageText)
        pillRow.addView(Button(this).apply {
            text = "⟳"; textSize = 17f
            setTextColor(Palette.TEXT); background = getDrawable(R.drawable.bg_btn_plain)
            stateListAnimator = null
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(42)).apply {
                setMargins(dp(8), 0, 0, 0)
            }
            contentDescription = "Refresh ${v.label} state"
            Anim.pressable(this)
            setOnClickListener { refreshState(v, force = true) }
        })
        c.addView(pillRow)

        if (v.authStatus.isNotBlank() && !v.authStatus.equals("Authorized", true)) {
            c.addView(text(
                "Authorization status: ${v.authStatus} — accept the driver invite in the Ford app.",
                14f, 0xFF81D4FA.toInt()
            ))
        }

        // Countdown ring while remote-started
        if (st?.remoteStartActive == true) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(2))
            }
            val ring = RingView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(64), dp(64))
                mode = RingView.Mode.COUNTDOWN
                val total = Store.startDurationMin(this@MainActivity) * 60_000L
                fraction = st.shutoffRemainingMs().toFloat() / maxOf(total, st.shutoffRemainingMs())
                contentDescription = "Remote start countdown"
            }
            countdownRings[v.vin] = ring
            row.addView(ring)
            val cd = text(countdownText(st), 17f, Palette.GREEN, bold = true).apply {
                setPadding(dp(12), 0, 0, 0)
            }
            countdownTexts[v.vin] = cd
            row.addView(cd)
            c.addView(row)
        }

        // State detail / shimmer skeleton
        if (st == null && loadingState) {
            c.addView(ShimmerView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(86)
                ).apply { setMargins(0, dp(8), 0, dp(8)) }
                contentDescription = "Loading ${v.label} state"
            })
        } else if (st != null) {
            c.addView(stateGrid(v, st))
        } else {
            c.addView(text("Tap ⟳ to load current state.", 14f, Palette.MUTED))
        }

        // Capability notes (controls below are hidden when unsupported)
        if (!v.canRemoteStart) {
            c.addView(text(
                "Remote start not available for this car" +
                    if (v.remoteStartCap.isBlank()) " (Ford didn't report it)." else " per Ford.",
                14f, 0xFF81D4FA.toInt()
            ))
        }
        if (!v.canRemoteLock) {
            c.addView(text("Remote lock/unlock not available for this car.", 14f, 0xFF81D4FA.toInt()))
        }
        Store.lastResult(this, v.vin)?.let {
            c.addView(text("Last: $it", 13f, Palette.MUTED))
        }
        c.addView(text(Store.fordImageStatus(this, v), 12f, Palette.FAINT))
        Store.diag(this, v.vin)?.let {
            c.addView(text(it, 12f, Palette.FAINT))
        }
        refreshErrors[v.vin]?.let {
            c.addView(text(it, 13f, Palette.ICE))
        }

        // Command phase row (ring + phase text driven by the real engine)
        if (v.canRemoteStart || v.canRemoteLock) {
            val phaseRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(8), 0, 0)
            }
            val ring = RingView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
                contentDescription = "Command progress"
            }
            rings[v.vin] = ring
            phaseRow.addView(ring)
            val phase = text("", 15f, Palette.BLUE).apply { setPadding(dp(10), 0, 0, 0) }
            phaseTexts[v.vin] = phase
            phaseRow.addView(phase)
            c.addView(phaseRow)
        }

        if (v.canRemoteStart) {
            if (running && hideStopExtend) {
                // Manually started: Ford can't stop/extend a manual
                // ignition, so no dead buttons (v3.7, switchable in
                // Settings). Lock/Unlock below still work.
                c.addView(text(
                    "Manually started — Ford can't stop or extend a manual start " +
                        "remotely. (Change in ⚙ Settings.)",
                    14f, 0xFF81D4FA.toInt()
                ))
            } else if (running) {
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(halfButton("+ Extend", R.drawable.bg_btn_extend, true) {
                    send(v, "extendRemoteStart")
                })
                row.addView(halfButton("■ Stop", R.drawable.bg_btn_stop, false) {
                    send(v, "cancelRemoteStart")
                })
                c.addView(row)
            } else {
                // No confirmation popup for Start (Raymond v3.2: "I
                // know that I'm hitting the button") — immediate
                // command + sending state. Unlock confirm stays.
                c.addView(actionButton("▶  Start ${v.label}", R.drawable.bg_btn_start) {
                    send(v, "remoteStart")
                })
            }
        }
        if (v.canRemoteLock) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(halfButton("Lock", R.drawable.bg_btn_lock, true) { send(v, "lock") })
            row.addView(halfButton("Unlock", R.drawable.bg_btn_plain, false) { confirm(v, "unlock") })
            c.addView(row)
        }
        return c
    }

    private fun stateGrid(v: Vehicle, st: CarState): LinearLayout {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Fuel arc + range, odometer count-up
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(2))
        }
        val arcWrap = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(86), dp(86))
        }
        arcWrap.addView(FuelArcView(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(86), dp(86))
            pct = st.fuelPct
            contentDescription = "Fuel ${Fmt.num(st.fuelPct)} percent"
        })
        arcWrap.addView(text("${Fmt.num(st.fuelPct)}%", 17f, bold = true).apply {
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        })
        top.addView(arcWrap)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        col.addView(text(
            "Fuel range: ${st.rangeMi?.let { "${Fmt.num(it)} mi" } ?: "—"}", 15f
        ))
        val odoText = text("Odometer: —", 15f)
        col.addView(odoText)
        st.odoMi?.let { target ->
            if (Anim.enabled(this)) {
                ValueAnimator.ofInt(0, target.toInt()).apply {
                    duration = Anim.dur(this@MainActivity, 1000)
                    addUpdateListener {
                        odoText.text = "Odometer: ${"%,d".format(it.animatedValue as Int)} mi"
                    }
                    start()
                }
            } else odoText.text = "Odometer: ${Fmt.grouped(target)} mi"
        }
        col.addView(text(
            "12V battery: " +
                (st.battVolts?.let { "${Fmt.num(it, 1)} V" } ?: "—") +
                (st.battPct?.let { " · ${Fmt.num(it)}%" } ?: ""),
            15f
        ))
        top.addView(col)
        root.addView(top)

        fun row(label: String, value: String, warn: Boolean = false) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            r.addView(text(label, 14f, Palette.MUTED).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            r.addView(text(value, 14f, if (warn) Palette.ICE else Palette.TEXT, bold = warn))
            root.addView(r)
        }
        val tires = listOf("FL", "FR", "RL", "RR")
            .map { "$it ${st.tiresPsi[it]?.let { p -> Fmt.num(p) } ?: "—"}" }
            .joinToString("  ")
        row("Tires (psi)", tires)
        row("Outside temp", st.ambientF?.let { "${Fmt.num(it)}°F" } ?: "—")
        st.oilPct?.let { row("Oil life", "${Fmt.num(it)}%") }
        st.parkingBrake?.let { row("Parking brake", it.lowercase().replaceFirstChar { ch -> ch.uppercase() }) }
        if (st.doorsAjar.isNotEmpty())
            row("⚠ Ajar", st.doorsAjar.joinToString(", "), warn = true)
        if (st.hoodAjar == true) row("⚠ Hood", "ajar", warn = true)
        if ((st.windowsOpen ?: 0) > 0)
            row("⚠ Windows", "${st.windowsOpen} open", warn = true)
        return root
    }

    private fun settingsCard(): LinearLayout {
        val c = card()
        c.addView(text("Remote-start timer", 18f, bold = true))
        c.addView(text(
            "Match this to the car's SYNC Remote Start Setup duration. It's only used to " +
                "estimate the shut-off time (labeled \"estimated\") when Ford doesn't send the " +
                "exact countdown — Ford's timer wins whenever it's available.",
            14f, Palette.MUTED
        ))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val current = Store.startDurationMin(this)
        for ((i, min) in listOf(5, 10, 15).withIndex()) {
            row.addView(Button(this).apply {
                text = if (min == current) "$min min ✓" else "$min min"
                textSize = 16f; minHeight = dp(52)
                setTextColor(0xFFFFFFFF.toInt())
                background = getDrawable(
                    if (min == current) R.drawable.bg_btn_start else R.drawable.bg_btn_plain
                )
                stateListAnimator = null
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(if (i == 0) 0 else dp(5), dp(5), if (i == 2) 0 else dp(5), dp(5)) }
                Anim.pressable(this)
                setOnClickListener {
                    Store.setStartDurationMin(this@MainActivity, min)
                    render()
                }
            })
        }
        c.addView(row)
        val nowBarOn = LiveNotify.nowBarTestEnabled(this)
        c.addView(text(
            "Now Bar: while a car is remote-started, an ongoing countdown notification with " +
                "Extend/Stop shows on the lock screen and, where supported, in Samsung's Now Bar. " +
                if (nowBarOn) "The \"Live notifications for all apps\" developer toggle is ON on this phone ✓."
                else "If it doesn't reach the Now Bar pill: Settings → Developer options → " +
                    "\"Live notifications for all apps\" (some One UI builds require this for third-party apps).",
            14f, Palette.MUTED
        ))
        return c
    }

    private fun infoCard(): LinearLayout {
        val c = card()
        c.addView(text("Good to know", 18f, bold = true))
        c.addView(
            text(
                "• Only remote-start in a ventilated area — never in an enclosed garage. Check local idling laws.\n" +
                    "• Extend adds another run period (Ford allows it once, up to ~30–35 min total). " +
                    "If Ford refuses, the result says so.\n" +
                    "• Commands go over mobile data to Ford, then to the car; confirmation can take up to ~90 seconds. " +
                    "You'll get a notification with the result, including from routines with the screen locked.\n" +
                    "• State refreshes every time you open the app, on ⟳, after commands, and " +
                    "once an hour in the background (switchable in ⚙ Settings) — no more " +
                    "frequent polling, which protects your Ford account from lockouts.\n" +
                    "• Widgets: long-press the home screen → Widgets → Car Remote (Escape, Mustang, Garage, Quick-start). " +
                    "Unsupported controls are hidden automatically.\n" +
                    "• Quick Settings tiles show each car's silhouette and state; tap starts, tap again while running extends. " +
                    "A car without remote start gets a lock/unlock tile instead.\n" +
                    "• If a car shows no remote-start capability: in the Ford app add it by VIN, accept the activation " +
                    "prompt on the car's screen, and enable remote features. Manual-transmission cars cannot remote-start at all.",
                14f, Palette.MUTED
            )
        )
        return c
    }

    private fun confirm(v: Vehicle, command: String) {
        val verb = FordApi.verb(command)
        AlertDialog.Builder(this)
            .setTitle("${verb.replaceFirstChar { it.uppercase() }} ${v.label}?")
            .setMessage(
                if (command == "remoteStart")
                    "Make sure ${v.label} is outdoors / well ventilated and safe to start."
                else
                    "This will unlock ${v.label}'s doors."
            )
            .setPositiveButton(verb.replaceFirstChar { it.uppercase() }) { _, _ -> send(v, command) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun send(v: Vehicle, command: String) {
        // Short vibration tick on every home-screen command tap
        // (Start/Extend/Stop/Lock/Unlock all funnel through here;
        // Unlock ticks when its confirm is accepted). v3.2 tick,
        // made a touch more feelable in v4.0.
        // performHapticFeedback respects the system haptic setting.
        container.performHapticFeedback(
            android.view.HapticFeedbackConstants.CONTEXT_CLICK
        )
        rings[v.vin]?.mode = RingView.Mode.SPINNING
        phaseTexts[v.vin]?.text = "Sending…"
        CommandService.start(this, v.vin, command, v.label, source = "app")
    }

    private fun renameDialog(v: Vehicle) {
        val input = EditText(this).apply {
            setText(v.label)
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle("Rename ${v.label}")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotBlank()) {
                    Store.rename(this, v.vin, name)
                    Shortcuts.publish(this)
                    Surfaces.refresh(this, publishWear = true)
                    render()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * State refresh on EVERY app open / foreground (onResume), all cars.
     * Only debounce: skip while a refresh is already in flight, or if this
     * car's state was fetched <3s ago (rotation / onResume double-fire).
     * Failures are silent — cached state + stale-age label stays on screen.
     */
    private fun maybeRefreshState(force: Boolean) {
        // Every app open also makes sure Ford's vehicle images are cached
        // for widgets/watch (throttled; no-op when fresh).
        FordApi.ensureVehicleImagesAsync(this)
        if (!Store.signedIn(this) || loadingState) return
        val stale = Store.vehicles(this).filter { v ->
            val st = Store.state(this, v.vin)
            force || st == null || System.currentTimeMillis() - st.fetchedAt > 3_000
        }
        if (stale.isEmpty()) return
        loadingState = true
        render()
        // Parallel per car; render as each lands so an already-running
        // car flips to Running ASAP, surfaces sync at the end.
        val remaining = java.util.concurrent.atomic.AtomicInteger(stale.size)
        for (v in stale) {
            io.execute {
                try {
                    FordApi.fetchState(this, v)
                    refreshErrors.remove(v.vin)
                } catch (e: Exception) {
                    // Keep cached state; plain message on the card.
                    refreshErrors[v.vin] = FordApi.friendly(e)
                }
                if (remaining.decrementAndGet() == 0) {
                    loadingState = false
                    Surfaces.refresh(this, publishWear = true)
                }
                runOnUiThread { render() }
            }
        }
    }

    private fun refreshState(v: Vehicle, force: Boolean) {
        Toast.makeText(this, "Refreshing ${v.label}…", Toast.LENGTH_SHORT).show()
        io.execute {
            try {
                FordApi.fetchState(this, v)
                refreshErrors.remove(v.vin)
                Surfaces.refresh(this, publishWear = true)
                runOnUiThread { render() }
            } catch (e: Exception) {
                refreshErrors[v.vin] = FordApi.friendly(e)
                runOnUiThread {
                    Toast.makeText(this, FordApi.friendly(e), Toast.LENGTH_LONG).show()
                    render()
                }
            }
        }
    }

    private fun refreshGarage() {
        Toast.makeText(this, "Refreshing garage…", Toast.LENGTH_SHORT).show()
        io.execute {
            try {
                val vehicles = FordApi.fetchGarage(this)
                Shortcuts.publish(this)
                for (v in vehicles) {
                    try {
                        FordApi.fetchState(this, v)
                        refreshErrors.remove(v.vin)
                    } catch (e: Exception) {
                        refreshErrors[v.vin] = FordApi.friendly(e)
                    }
                }
                Surfaces.refresh(this, publishWear = true)
                runOnUiThread {
                    Toast.makeText(this, "${vehicles.size} vehicle(s) loaded.", Toast.LENGTH_SHORT).show()
                    render()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, FordApi.friendly(e), Toast.LENGTH_LONG).show()
                    render()
                }
            }
        }
    }

    private fun refreshFordImages() {
        Toast.makeText(this, "Refreshing Ford images…", Toast.LENGTH_SHORT).show()
        io.execute {
            try {
                FordApi.refreshFordImages(this)
                Surfaces.refresh(this, publishWear = true)
                runOnUiThread {
                    Toast.makeText(this, "Ford images refreshed.", Toast.LENGTH_SHORT).show()
                    render()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    Toast.makeText(this, FordApi.friendly(e), Toast.LENGTH_LONG).show()
                    render()
                }
            }
        }
    }
}
