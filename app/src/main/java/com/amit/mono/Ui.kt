package com.amit.mono

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** Shared look: black, white, grays and the Assistant fonts. */
class Ui(private val c: Context) {
    val white = Color.WHITE
    val gray = Color.rgb(140, 140, 140)
    val dim = Color.rgb(95, 95, 95)
    val dark = Color.rgb(60, 60, 60)
    val line = Color.rgb(90, 90, 90)

    val bold: Typeface by lazy { c.resources.getFont(R.font.assistant_bold) }
    val semi: Typeface by lazy { c.resources.getFont(R.font.assistant_semibold) }
    val light: Typeface by lazy { c.resources.getFont(R.font.assistant_light) }

    fun dp(v: Int) = (v * c.resources.displayMetrics.density).toInt()
    fun dpf(v: Float) = v * c.resources.displayMetrics.density

    fun tv(text: String, size: Float, color: Int, face: Typeface = bold) = TextView(c).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        typeface = face
    }

    /** Small gray letter-spaced section title. */
    fun header(text: String) = tv(text, 11f, gray).apply { letterSpacing = 0.25f }

    fun pillBg(filled: Boolean, radius: Int = 20) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        if (filled) setColor(Color.WHITE) else {
            setColor(Color.TRANSPARENT)
            setStroke(dp(1), line)
        }
    }

    /** A pill chip: white when selected, outlined otherwise. */
    fun chip(text: String, selected: Boolean, onTap: () -> Unit) = tv(text, 12f, if (selected) Color.BLACK else white).apply {
        letterSpacing = 0.12f
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(9), dp(14), dp(9))
        background = pillBg(selected)
        setOnClickListener { onTap() }
    }

    /** Rows of chips, [perRow] to a row. */
    fun chipRows(labels: List<String>, selected: Int, perRow: Int, onTap: (Int) -> Unit): LinearLayout {
        val col = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        labels.indices.chunked(perRow).forEachIndexed { r, idxs ->
            val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
            for (i in idxs) {
                row.addView(chip(labels[i], i == selected) { onTap(i) },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        rightMargin = dp(8)
                    })
            }
            col.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                if (r > 0) topMargin = dp(8)
            })
        }
        return col
    }
}

/** On/off switch in the Mono style: outlined when off, white when on. */
@SuppressLint("ClickableViewAccessibility")
class MonoSwitch(ctx: Context) : View(ctx) {
    var checked = false
        set(v) { field = v; pos = if (v) 1f else 0f; invalidate() }
    var onChange: ((Boolean) -> Unit)? = null
    private var pos = 0f
    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    init { setOnClickListener { toggle() } }

    fun toggle() {
        val target = !checked
        checked = target
        pos = if (target) 0f else 1f
        ValueAnimator.ofFloat(pos, if (target) 1f else 0f).apply {
            duration = 160
            interpolator = DecelerateInterpolator()
            addUpdateListener { pos = it.animatedValue as Float; invalidate() }
            start()
        }
        onChange?.invoke(target)
    }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((44 * d).toInt(), (26 * d).toInt())

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        r.set(d, d, w - d, h - d)
        val rad = r.height() / 2f
        if (pos > 0.5f) {
            p.style = Paint.Style.FILL; p.color = Color.WHITE
            canvas.drawRoundRect(r, rad, rad, p)
        } else {
            p.style = Paint.Style.STROKE; p.strokeWidth = d; p.color = Color.rgb(90, 90, 90)
            canvas.drawRoundRect(r, rad, rad, p)
        }
        val kr = rad - 4 * d
        val cx = r.left + rad + (r.width() - 2 * rad) * pos
        p.style = Paint.Style.FILL
        p.color = if (pos > 0.5f) Color.BLACK else Color.rgb(140, 140, 140)
        canvas.drawCircle(cx, h / 2f, kr, p)
    }
}

/** Thin gear outline for the settings button. */
class GearIcon(ctx: Context) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        color = Color.rgb(140, 140, 140)
    }
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        val pad = paddingLeft.toFloat()
        val size = min(width, height) - 2 * pad
        val cx = width / 2f; val cy = height / 2f
        val ro = size / 2f - d
        val ri = ro * 0.74f
        p.strokeWidth = 1.6f * d
        path.reset()
        val teeth = 8
        for (i in 0 until teeth) {
            val base = Math.toRadians(i * 360.0 / teeth)
            val pts = listOf(-0.30 to ri, -0.16 to ro, 0.16 to ro, 0.30 to ri)
            pts.forEachIndexed { j, (off, rad) ->
                val a = base + off
                val x = cx + (rad * cos(a)).toFloat(); val y = cy + (rad * sin(a)).toFloat()
                if (i == 0 && j == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
        }
        path.close()
        canvas.drawPath(path, p)
        canvas.drawCircle(cx, cy, ro * 0.32f, p)
    }
}

/** Analog clock: white hands on black, no numerals. */
class AnalogClock(ctx: Context) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    var time: Long = System.currentTimeMillis()
        set(v) { field = v; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val r = min(width, height) / 2f - 2 * d
        // Ring and four quiet marks
        p.style = Paint.Style.STROKE
        p.strokeWidth = d
        p.color = Color.rgb(45, 45, 45)
        canvas.drawCircle(cx, cy, r, p)
        p.color = Color.rgb(95, 95, 95)
        p.strokeWidth = 2 * d
        for (i in 0 until 4) {
            val a = Math.toRadians(i * 90.0)
            canvas.drawLine(
                cx + ((r - 9 * d) * sin(a)).toFloat(), cy - ((r - 9 * d) * cos(a)).toFloat(),
                cx + ((r - 3 * d) * sin(a)).toFloat(), cy - ((r - 3 * d) * cos(a)).toFloat(), p
            )
        }
        val t = time
        val cal = Calendar.getInstance().apply { timeInMillis = t }
        val mins = cal.get(Calendar.MINUTE) + cal.get(Calendar.SECOND) / 60.0
        val hours = cal.get(Calendar.HOUR) + mins / 60.0
        p.color = Color.WHITE
        hand(canvas, cx, cy, hours * 30.0, r * 0.5f, 5 * d)
        hand(canvas, cx, cy, mins * 6.0, r * 0.8f, 2.5f * d)
        p.style = Paint.Style.FILL
        canvas.drawCircle(cx, cy, 4.5f * d, p)
        p.color = Color.BLACK
        canvas.drawCircle(cx, cy, 1.6f * d, p)
    }

    private fun hand(canvas: Canvas, cx: Float, cy: Float, deg: Double, len: Float, w: Float) {
        val a = Math.toRadians(deg)
        p.style = Paint.Style.STROKE
        p.strokeWidth = w
        canvas.drawLine(cx, cy, cx + (len * sin(a)).toFloat(), cy - (len * cos(a)).toFloat(), p)
    }
}

/** Media control glyphs drawn in white. */
class Glyph(ctx: Context, var kind: Int) : View(ctx) {
    companion object { const val PREV = 0; const val PLAY = 1; const val PAUSE = 2; const val NEXT = 3 }
    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
    private val path = Path()

    override fun onDraw(canvas: Canvas) {
        val s = if (kind == PLAY || kind == PAUSE) 16 * d else 12 * d
        val cx = width / 2f; val cy = height / 2f
        val l = cx - s / 2; val t = cy - s / 2; val r = cx + s / 2; val b = cy + s / 2
        path.reset()
        when (kind) {
            PLAY -> { path.moveTo(l + s * 0.1f, t); path.lineTo(r, cy); path.lineTo(l + s * 0.1f, b); path.close(); canvas.drawPath(path, p) }
            PAUSE -> {
                val w = s * 0.3f
                canvas.drawRect(l + s * 0.1f, t, l + s * 0.1f + w, b, p)
                canvas.drawRect(r - s * 0.1f - w, t, r - s * 0.1f, b, p)
            }
            NEXT -> {
                path.moveTo(l, t); path.lineTo(r - s * 0.2f, cy); path.lineTo(l, b); path.close(); canvas.drawPath(path, p)
                canvas.drawRect(r - s * 0.18f, t, r, b, p)
            }
            PREV -> {
                path.moveTo(r, t); path.lineTo(l + s * 0.2f, cy); path.lineTo(r, b); path.close(); canvas.drawPath(path, p)
                canvas.drawRect(l, t, l + s * 0.18f, b, p)
            }
        }
    }
}

/** A one-line progress bar. */
class ThinLine(ctx: Context) : View(ctx) {
    var fraction = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }
    var fill = Color.WHITE
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        p.color = Color.rgb(45, 45, 45)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p)
        p.color = fill
        canvas.drawRect(0f, 0f, width * fraction, height.toFloat(), p)
    }
}
