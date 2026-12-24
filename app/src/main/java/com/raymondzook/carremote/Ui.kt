package com.raymondzook.carremote

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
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

/**
 * Liquid-glass backdrop (v2.6, matching widgets + Raymond's home
 * screen): dark black-blue gradient, woven dot texture showing
 * through the translucent glass cards, slow-drifting blue
 * glows, and glossy bubble highlights. Static when animations off.
 */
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
            intArrayOf(0xFF05080C.toInt(), 0xFF0A1622.toInt(), 0xFF0D141C.toInt(), 0xFF060B12.toInt()),
            floatArrayOf(0f, 0.4f, 0.75f, 1f), Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w, h, paint)
        // Blue + ice glows drifting under the glass.
        paint.shader = android.graphics.RadialGradient(
            w * (0.15f + 0.25f * t), h * 0.12f, w * 0.75f,
            intArrayOf(0x1F81D4FA, 0x0081D4FA), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w, h, paint)
        paint.shader = android.graphics.RadialGradient(
            w * (0.9f - 0.2f * t), h * 0.85f, w * 0.8f,
            intArrayOf(0x332F5D8A, 0x002F5D8A), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w, h, paint)
        paint.shader = null
        // Woven texture: offset dot grid, like the wallpaper in his screenshot.
        val step = 26f
        paint.color = 0x0AFFFFFF
        var row = 0
        var y = step / 2
        while (y < h) {
            var x = if (row % 2 == 0) step / 2 else step
            while (x < w) {
                c.drawCircle(x, y, 1.6f, paint)
                x += step
            }
            y += step; row++
        }
        // Glossy bubbles.
        for ((fx, fy, fr) in listOf(
            Triple(0.86f, 0.06f, 0.045f), Triple(0.93f, 0.13f, 0.022f),
            Triple(0.08f, 0.92f, 0.035f)
        )) {
            val cx = w * fx; val cy = h * fy; val r = w * fr
            paint.shader = android.graphics.RadialGradient(
                cx - r * 0.35f, cy - r * 0.35f, r * 1.4f,
                intArrayOf(0x26FFFFFF, 0x0AFFFFFF, 0x00FFFFFF),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
            )
            c.drawCircle(cx, cy, r, paint)
            paint.shader = null
            paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.5f
            paint.color = 0x1FB3E5FC
            c.drawCircle(cx, cy, r, paint)
            paint.style = Paint.Style.FILL
        }
    }
}

/**
 * Generated sketch art (blue 2020 Escape / red S550 Mustang GT,
 * pinstripe, transparent cutout) shipped as drawable-nodpi WebP. Looked
 * up by name so a source checkout without the binary assets still
 * compiles and falls back to the traced vectors.
 *
 * Widgets, widget config picker, and Wear ONLY — never in the app.
 * Inside the app UI, CarView draws Ford's server image when cached,
 * else the old traced vector icon. Shortcut icons use the car
 * vectors; the launcher icon is the old blue power symbol.
 */
object CarArt {
    private val cache = mutableMapOf<Boolean, Bitmap?>()
    fun resId(ctx: Context, mustang: Boolean): Int = ctx.resources.getIdentifier(
        if (mustang) "car_mustang_art" else "car_escape_art", "drawable", ctx.packageName
    )
    fun bitmap(ctx: Context, mustang: Boolean): Bitmap? = cache.getOrPut(mustang) {
        val id = resId(ctx, mustang)
        if (id == 0) null else try {
            BitmapFactory.decodeResource(ctx.resources, id)
        } catch (e: Exception) { null }
    }
    fun vectorRes(mustang: Boolean): Int =
        if (mustang) R.drawable.ic_car_mustang else R.drawable.ic_car_escape
}

/**
 * In-app car art: Ford's server image (same processed transparent
 * bitmap as the widgets) when cached; traced vector fallback only
 * when Ford's image is unavailable. Generated sketch art never
 * appears in the app.
 */
class CarView(
    ctx: Context, private val mustang: Boolean, private val vin: String? = null
) : View(ctx) {
    var running: Boolean = false
        set(v) { field = v; invalidate() }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val art by lazy { context.getDrawable(CarArt.vectorRes(mustang)) }
    private val fordBmp by lazy { vin?.let { Store.vehicleBitmap(context, it, maxWidth = 720) } }

    override fun onDraw(c: Canvas) {
        if (running) {
            glow.color = 0x1A4FC3F7
            c.drawOval(RectF(width * 0.04f, height * 0.78f, width * 0.96f, height * 0.98f), glow)
        }
        val bmp = fordBmp
        if (bmp != null && bmp.width > 0 && bmp.height > 0) {
            val scale = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
            val dw = bmp.width * scale; val dh = bmp.height * scale
            val left = (width - dw) / 2f; val top = (height - dh) / 2f
            c.drawBitmap(bmp, null, RectF(left, top, left + dw, top + dh), bmpPaint)
        } else {
            art?.setBounds(0, 0, width, height)
            art?.draw(c)
        }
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
            (pct ?: 0.0) < 30 -> 0xFF81D4FA.toInt()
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
    // Liquid-glass palette: white/ice text, ice-muted secondary.
    const val TEXT = 0xFFFFFFFF.toInt()
    const val MUTED = 0xFFB3E5FC.toInt()
    const val FAINT = 0xFF7FA8C9.toInt()
    const val GREEN = 0xFF66BB6A.toInt()
    const val RED = 0xFFEF5350.toInt()
    const val ICE = 0xFF81D4FA.toInt()
    const val BLUE = 0xFF4FC3F7.toInt()
    const val FROST = 0xFF81D4FA.toInt()
    const val CARD = 0x800A1622.toInt()
    fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()
}
