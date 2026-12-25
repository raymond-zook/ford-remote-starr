package com.raymondzook.carremote

import android.app.Activity
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/**
 * Settings page (v3.7), reached by the ⚙ gear on the main screen.
 * Liquid-glass charcoal theme matching the app. Holds the
 * manual-start Stop/Extend switch plus the settings that used to
 * live on the main screen (remote-start timer duration, Now Bar
 * guidance). Every change refreshes all surfaces immediately.
 */
class SettingsActivity : Activity() {
    private lateinit var container: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
            setPadding(dp(18), dp(52), dp(18), dp(36))
        }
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

    private fun dp(v: Int): Int = Palette.dp(this, v)

    private fun text(
        s: String, size: Float = 16f, color: Int = Palette.TEXT,
        bold: Boolean = false
    ): TextView = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setShadowLayer(3f, 0f, 1f, 0xCC000000.toInt())
        setPadding(0, dp(3), 0, dp(3))
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(18), dp(16), dp(18), dp(16))
        background = getDrawable(R.drawable.bg_card)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { setMargins(0, dp(8), 0, dp(8)) }
    }

    private fun render() {
        container.removeAllViews()

        // Header: back + title
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(Button(this).apply {
            text = "‹ Back"; textSize = 16f; minHeight = dp(48)
            setTextColor(Palette.TEXT); background = getDrawable(R.drawable.bg_btn_plain)
            stateListAnimator = null
            Anim.pressable(this)
            contentDescription = "Back to Car Remote"
            setOnClickListener { finish() }
        })
        header.addView(text("Settings", 30f, bold = true).apply {
            setPadding(dp(14), 0, 0, 0)
        })
        container.addView(header)

        // --- Manual-start Stop/Extend switch (v3.7) ---
        val manualCard = card()
        val switchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        switchRow.addView(text("Hide Stop/Extend when manually started", 18f, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(0, 0, dp(12), 0)
        })
        switchRow.addView(Switch(this).apply {
            isChecked = Store.hideManualStopExtend(this@SettingsActivity)
            contentDescription = "Hide Stop and Extend when manually started"
            setOnCheckedChangeListener { _, checked ->
                Store.setHideManualStopExtend(this@SettingsActivity, checked)
                // Widgets, QS tiles, Now Bar and Wear pick it up now.
                Surfaces.refresh(this@SettingsActivity, publishWear = true)
            }
        })
        manualCard.addView(switchRow)
        manualCard.addView(text(
            "Ford can only cancel a remote start — it can't shut off a car that was " +
                "started manually with the key / push-button, and Extend does nothing then " +
                "either. With this on, a manually started car shows \"Manually started\" and " +
                "the Stop/Extend buttons are hidden in the app, widgets, Quick Settings " +
                "tiles, the Now Bar notification and on the watch. Turn it off to keep the " +
                "buttons visible anyway.",
            14f, Palette.MUTED
        ))
        container.addView(manualCard)

        // --- Hourly background refresh switch (v3.9) ---
        val hourlyCard = card()
        val hourlyRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        hourlyRow.addView(text("Hourly background refresh", 18f, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setPadding(0, 0, dp(12), 0)
        })
        hourlyRow.addView(Switch(this).apply {
            isChecked = Store.hourlyRefresh(this@SettingsActivity)
            contentDescription = "Hourly background refresh"
            setOnCheckedChangeListener { _, checked ->
                Store.setHourlyRefresh(this@SettingsActivity, checked)
                HourlyRefresh.schedule(this@SettingsActivity)
            }
        })
        hourlyCard.addView(hourlyRow)
        hourlyCard.addView(text(
            "Once an hour the app quietly refreshes both cars in the background, so the " +
                "widgets, Quick Settings tiles, Now Bar and watch stay current — for example " +
                "if a car was started with the key fob or the Ford app. That's the only " +
                "background polling; opening the app, tapping refresh and command " +
                "confirmation still update immediately. Turn it off to only refresh when " +
                "you open the app or tap something.",
            14f, Palette.MUTED
        ))
        container.addView(hourlyCard)

        // --- Remote-start timer (moved from the main screen) ---
        val timerCard = card()
        timerCard.addView(text("Remote-start timer", 18f, bold = true))
        timerCard.addView(text(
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
                    Store.setStartDurationMin(this@SettingsActivity, min)
                    Surfaces.refresh(this@SettingsActivity, publishWear = true)
                    render()
                }
            })
        }
        timerCard.addView(row)
        val nowBarOn = LiveNotify.nowBarTestEnabled(this)
        timerCard.addView(text(
            "Now Bar: while a car is remote-started, an ongoing countdown notification with " +
                "Extend/Stop shows on the lock screen and, where supported, in Samsung's Now Bar. " +
                if (nowBarOn) "The \"Live notifications for all apps\" developer toggle is ON on this phone ✓."
                else "If it doesn't reach the Now Bar pill: Settings → Developer options → " +
                    "\"Live notifications for all apps\" (some One UI builds require this for third-party apps).",
            14f, Palette.MUTED
        ))
        container.addView(timerCard)
    }
}
