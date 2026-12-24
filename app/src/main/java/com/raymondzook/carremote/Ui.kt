package com.raymondzook.carremote

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.provider.Settings
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.min

object Anim {
    /** Respect Settings.Global animator duration scale (0 = animations off). */
    fun scale(ctx: Context): Float = try {
        Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
    } catch (e: Exception) { 1f }
    fun enabled(ctx: Context): Boolean = scale(ctx) > 0f
    fun dur(ctx: Context, baseMs: Long): Long =
        if (!enabled(ctx)) 0 else (baseMs * scale(ctx)).toLong().coerceAtLeast(1)

    /** Button press scale feedback. */
    fun pressable(v: View) {
        v.setOnTouchListener { view, ev ->
            if (!enabled(view.context)) return@setOnTouchListener false
            when (ev.action) {
                MotionEvent.ACTION_DOWN ->
                    view.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    view.animate().scaleX(1f).scaleY(1f).setDuration(160)
                        .setInterpolator(DecelerateInterpolator()).start()
            }
            false
        }
    }

    fun shake(v: View) {
        if (!enabled(v.context)) return
        v.animate().translationX(14f).setDuration(50).withEndAction {
            v.animate().translationX(-12f).setDuration(50).withEndAction {
                v.animate().translationX(8f).setDuration(50).withEndAction {
                    v.animate().translationX(0f).setDuration(60).start()
                }.start()
            }.start()
        }.start()
    }

    fun entrance(v: View, index: Int) {
        if (!enabled(v.context)) return
        v.alpha = 0f
        v.translationY = 46f
        v.animate().alpha(1f).translationY(0f)
            .setStartDelay(index * 90L)
            .setDuration(dur(v.context, 420))
            .setInterpolator(DecelerateInterpolator()).start()
    }
}

/** Subtle animated gradient background. */
class AnimatedBgView(ctx: Context) : View(ctx) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var t = 0f
    private var animator: ValueAnimator? = null
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (Anim.enabled(context)) {
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 14000
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener { t = it.animatedValue as Float; invalidate() }
                start()
            }
        }
    }
    override fun onDetachedFromWindow() { animator?.cancel(); super.onDetachedFromWindow() }
    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val shift = w * 0.35f * t
        paint.shader = LinearGradient(
            -shift, 0f, w + shift, h,
            intArrayOf(0xFF0B1016.toInt(), 0xFF12202E.toInt(), 0xFF0D1620.toInt(), 0xFF161226.toInt()),
            floatArrayOf(0f, 0.4f, 0.75f, 1f), Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w, h, paint)
    }
}

/**
 * Custom Canvas car silhouettes: boxy Escape SUV vs low Mustang coupe.
 * Drawn in a 240x96 design space, scaled to fit.
 */
class CarView(ctx: Context, private val mustang: Boolean) : View(ctx) {
    var running: Boolean = false
        set(v) { field = v; invalidate() }
    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glass = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF9FD8F2.toInt() }
    private val dark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF0A0E13.toInt() }
    private val hub = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB0BEC5.toInt() }
    private val light = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFF59D.toInt() }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val s = min(width / 240f, height / 96f)
        c.save()
        c.translate((width - 240f * s) / 2, (height - 96f * s) / 2)
        c.scale(s, s)
        if (running) {
            glow.color = 0x334FC3F7
            c.drawOval(RectF(8f, 74f, 232f, 94f), glow)
        }
        body.shader = LinearGradient(
            0f, 10f, 0f, 80f,
            if (mustang) intArrayOf(0xFFE53935.toInt(), 0xFF7F1414.toInt())
            else intArrayOf(0xFF42A5F5.toInt(), 0xFF14456E.toInt()),
            null, Shader.TileMode.CLAMP
        )
        val p = Path()
        val win = Path()
        if (mustang) {
            // Low fastback coupe.
            p.moveTo(6f, 72f); p.lineTo(10f, 58f); p.quadTo(12f, 50f, 30f, 47f)
            p.lineTo(66f, 42f); p.quadTo(92f, 24f, 122f, 22f)
            p.quadTo(158f, 22f, 184f, 40f); p.lineTo(222f, 50f)
            p.quadTo(234f, 54f, 234f, 66f); p.lineTo(233f, 72f)
            p.lineTo(202f, 72f); p.arcTo(RectF(160f, 52f, 202f, 84f), 0f, -180f)
            p.lineTo(84f, 72f); p.arcTo(RectF(42f, 52f, 84f, 84f), 0f, -180f)
            p.close()
            win.moveTo(84f, 41f); win.quadTo(104f, 27f, 122f, 26f)
            win.quadTo(146f, 26f, 166f, 41f); win.close()
        } else {
            // Upright SUV.
            p.moveTo(8f, 72f); p.lineTo(12f, 52f); p.quadTo(14f, 43f, 28f, 41f)
            p.lineTo(48f, 38f); p.lineTo(62f, 18f); p.quadTo(65f, 12f, 76f, 12f)
            p.lineTo(158f, 12f); p.quadTo(170f, 12f, 178f, 20f)
            p.lineTo(198f, 38f); p.lineTo(220f, 44f)
            p.quadTo(232f, 47f, 232f, 60f); p.lineTo(231f, 72f)
            p.lineTo(204f, 72f); p.arcTo(RectF(162f, 52f, 204f, 84f), 0f, -180f)
            p.lineTo(86f, 72f); p.arcTo(RectF(44f, 52f, 86f, 84f), 0f, -180f)
            p.close()
            win.moveTo(70f, 36f); win.lineTo(80f, 19f); win.lineTo(112f, 19f)
            win.lineTo(112f, 36f); win.close()
            win.moveTo(119f, 36f); win.lineTo(119f, 19f); win.lineTo(154f, 19f)
            win.quadTo(162f, 19f, 168f, 26f); win.lineTo(178f, 36f); win.close()
        }
        c.drawPath(p, body)
        c.drawPath(win, glass)
        // Headlight / taillight
        c.drawRoundRect(RectF(222f, 52f, 232f, 58f), 3f, 3f, light)
        val tail = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF5252.toInt() }
        c.drawRoundRect(RectF(8f, 52f, 17f, 58f), 3f, 3f, tail)
        // Wheels
        val wheelY = 72f
        val wheels = if (mustang) listOf(63f, 181f) else listOf(65f, 183f)
        for (x in wheels) {
            c.drawCircle(x, wheelY, 17f, dark)
            c.drawCircle(x, wheelY, 8f, hub)
            c.drawCircle(x, wheelY, 3f, dark)
        }
        c.restore()
    }
}

/** Pulsing status dot (static when animations off / not running). */
class PulseDotView(ctx: Context) : View(ctx) {
    var color: Int = 0xFF78909C.toInt()
        set(v) { field = v; invalidate() }
    var pulsing: Boolean = false
        set(v) { field = v; if (v) startPulse() else { animator?.cancel(); scale = 1f; invalidate() } }
    private var scale = 1f
    private var animator: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun startPulse() {
        if (!Anim.enabled(context)) return
        animator?.cancel()
        animator = ValueAnimator.ofFloat(1f, 1.55f).apply {
            duration = 750
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { scale = it.animatedValue as Float; invalidate() }
            start()
        }
    }
    override fun onDetachedFromWindow() { animator?.cancel(); super.onDetachedFromWindow() }
    override fun onDraw(c: Canvas) {
        val r = min(width, height) / 2f
        paint.color = color
        paint.alpha = 70
        c.drawCircle(width / 2f, height / 2f, r * scale.coerceAtMost(1.55f) * 0.72f, paint)
        paint.alpha = 255
        c.drawCircle(width / 2f, height / 2f, r * 0.45f, paint)
    }
}

/** Animated fuel arc (0..1). */
class FuelArcView(ctx: Context) : View(ctx) {
    private var shown = 0f
    var pct: Double? = null
        set(v) {
            field = v
            val target = ((v ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)
            if (Anim.enabled(context)) {
                ValueAnimator.ofFloat(shown, target).apply {
                    duration = Anim.dur(context, 900)
                    interpolator = DecelerateInterpolator()
                    addUpdateListener { shown = it.animatedValue as Float; invalidate() }
                    start()
                }
            } else { shown = target; invalidate() }
        }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; color = 0xFF263645.toInt()
    }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    override fun onDraw(c: Canvas) {
        val stroke = min(width, height) * 0.14f
        track.strokeWidth = stroke; arc.strokeWidth = stroke
        val inset = stroke / 2 + 2
        val rect = RectF(inset, inset, width - inset, height - inset)
        c.drawArc(rect, 135f, 270f, false, track)
        arc.color = when {
            pct == null -> 0xFF546E7A.toInt()
            (pct ?: 0.0) < 15 -> 0xFFEF5350.toInt()
            (pct ?: 0.0) < 30 -> 0xFFFFCA28.toInt()
            else -> 0xFF66BB6A.toInt()
        }
        if (shown > 0.005f) c.drawArc(rect, 135f, 270f * shown, false, arc)
    }
}

/**
 * Progress ring around Start: spinning arc while sending/waiting,
 * draw-on checkmark on success, red X flash on failure, countdown
 * fraction when idle-running.
 */
class RingView(ctx: Context) : View(ctx) {
    enum class Mode { IDLE, SPINNING, CHECK, CROSS, COUNTDOWN }
    var mode: Mode = Mode.IDLE
        set(v) {
            field = v
            when (v) {
                Mode.SPINNING -> startSpin()
                Mode.CHECK, Mode.CROSS -> { spin?.cancel(); animateDraw() }
                else -> { spin?.cancel(); invalidate() }
            }
        }
    var fraction: Float = 1f
        set(v) { field = v.coerceIn(0f, 1f); if (mode == Mode.COUNTDOWN) invalidate() }
    private var angle = 0f
    private var drawT = 0f
    private var spin: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private fun startSpin() {
        if (!Anim.enabled(context)) { invalidate(); return }
        spin?.cancel()
        spin = ValueAnimator.ofFloat(0f, 360f).apply {
            duration = 900
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { angle = it.animatedValue as Float; invalidate() }
            start()
        }
    }
    private fun animateDraw() {
        if (!Anim.enabled(context)) { drawT = 1f; invalidate(); return }
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = Anim.dur(context, 550)
            interpolator = DecelerateInterpolator()
            addUpdateListener { drawT = it.animatedValue as Float; invalidate() }
            start()
        }
    }
    override fun onDetachedFromWindow() { spin?.cancel(); super.onDetachedFromWindow() }
    override fun onDraw(c: Canvas) {
        val stroke = min(width, height) * 0.09f
        paint.strokeWidth = stroke
        val inset = stroke / 2 + 2
        val rect = RectF(inset, inset, width - inset, height - inset)
        when (mode) {
            Mode.IDLE -> {
                paint.color = 0xFF2E4A5E.toInt()
                c.drawArc(rect, 0f, 360f, false, paint)
            }
            Mode.SPINNING -> {
                paint.color = 0xFF263645.toInt()
                c.drawArc(rect, 0f, 360f, false, paint)
                paint.color = 0xFF4FC3F7.toInt()
                c.drawArc(rect, angle, 110f, false, paint)
            }
            Mode.COUNTDOWN -> {
                paint.color = 0xFF263645.toInt()
                c.drawArc(rect, 0f, 360f, false, paint)
                paint.color = 0xFF66BB6A.toInt()
                c.drawArc(rect, -90f, 360f * fraction, false, paint)
            }
            Mode.CHECK, Mode.CROSS -> {
                val ok = mode == Mode.CHECK
                paint.color = if (ok) 0xFF66BB6A.toInt() else 0xFFEF5350.toInt()
                c.drawArc(rect, -90f, 360f * drawT, false, paint)
                val cx = width / 2f; val cy = height / 2f; val r = min(width, height) * 0.22f
                paint.strokeWidth = stroke * 1.15f
                if (ok) {
                    val p = Path()
                    p.moveTo(cx - r, cy)
                    p.lineTo(cx - r * 0.25f, cy + r * 0.75f)
                    p.lineTo(cx + r, cy - r * 0.8f)
                    // Approximate draw-on by clipping with dash effect via alpha+scale.
                    c.save()
                    c.scale(0.6f + 0.4f * drawT, 0.6f + 0.4f * drawT, cx, cy)
                    c.drawPath(p, paint)
                    c.restore()
                } else {
                    c.drawLine(cx - r * 0.7f, cy - r * 0.7f, cx + r * 0.7f, cy + r * 0.7f, paint)
                    c.drawLine(cx + r * 0.7f, cy - r * 0.7f, cx - r * 0.7f, cy + r * 0.7f, paint)
                }
            }
        }
    }
}

/** Shimmer skeleton block while state first loads. */
class ShimmerView(ctx: Context) : View(ctx) {
    private var t = 0f
    private var animator: ValueAnimator? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (Anim.enabled(context)) {
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1100
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener { t = it.animatedValue as Float; invalidate() }
                start()
            }
        }
    }
    override fun onDetachedFromWindow() { animator?.cancel(); super.onDetachedFromWindow() }
    override fun onDraw(c: Canvas) {
        val base = 0xFF1B2836.toInt()
        val hi = 0xFF2A3D52.toInt()
        paint.shader = LinearGradient(
            -width * t, 0f, width * (1f - t) + width * 0.4f, 0f,
            intArrayOf(base, hi, base), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP
        )
        c.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), 24f, 24f, paint)
    }
}

object Palette {
    const val TEXT = 0xFFECEFF1.toInt()
    const val MUTED = 0xFF90A4AE.toInt()
    const val FAINT = 0xFF607D8B.toInt()
    const val GREEN = 0xFF66BB6A.toInt()
    const val RED = 0xFFEF5350.toInt()
    const val AMBER = 0xFFFFCA28.toInt()
    const val BLUE = 0xFF4FC3F7.toInt()
    const val CARD = 0xE61A2634.toInt()
    fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()
}
