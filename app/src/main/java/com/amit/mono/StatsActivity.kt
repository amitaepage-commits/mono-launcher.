package com.amit.mono

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

class StatsActivity : Activity() {

    class Day(val start: Long) {
        val apps = HashMap<String, Long>()
        var total = 0L
        var social = 0L
        /** Screen time weighted by app type (see [Mono.weight]), in ms. */
        var weightedMs = 0.0
        val weighted: Long get() = weightedMs.toLong()
    }

    private lateinit var ui: Ui
    private lateinit var col: LinearLayout
    private var days: List<Day> = emptyList()
    private var today = 0
    private var selected = 0 // day index, or -1 for the whole week
    private var chart: WeekChart? = null
    private var detail: LinearLayout? = null
    private var weekGrade: android.widget.TextView? = null

    private val match = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            fitsSystemWindows = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(32), ui.dp(40), ui.dp(32), ui.dp(48))
        }
        scroll.addView(col, FrameLayout.LayoutParams(match, wrap))
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        if (!Mono.hasUsage(this)) { showNeedsAccess(); return }
        col.removeAllViews()
        col.addView(ui.header("STATS"))
        Thread {
            val d = load(this)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                days = d
                today = days.indexOfLast { it.start <= System.currentTimeMillis() }.coerceAtLeast(0)
                selected = today
                render()
            }
        }.start()
    }

    // ---------- Screens ----------

    private fun showNeedsAccess() {
        col.removeAllViews()
        col.addView(ui.header("STATS"))
        col.addView(ui.tv("See where your time goes", 30f, ui.white), lp(top = 18))
        col.addView(ui.tv(
            "Stats shows your screen time, each app's share and a grade for every day and week. " +
                "To count it, Mono needs Usage access. The numbers stay on your phone.\n\n" +
                "On the next screen, find Mono and turn it on.", 15f, ui.gray, ui.light
        ).apply { setLineSpacing(0f, 1.3f) }, lp(top = 14))
        col.addView(ui.chip("ALLOW USAGE ACCESS", false) {
            val tries = listOf(
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName")),
                Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            )
            for (i in tries) { try { startActivity(i); break } catch (_: Exception) {} }
        }, LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = ui.dp(28) })
    }

    private fun render() {
        col.removeAllViews()
        col.addView(ui.header("STATS"))
        val goal = Mono.goalMin(this) * 60_000.0

        // Week grade
        val elapsed = days.take(today + 1)
        val weekRatio = if (elapsed.isEmpty()) 0.0 else elapsed.sumOf { it.weighted } / elapsed.size / goal
        val avg = if (elapsed.isEmpty()) 0L else elapsed.sumOf { it.total } / elapsed.size
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { select(-1) }
        }
        weekGrade = ui.tv(Mono.grade(weekRatio), 76f, ui.white)
        top.addView(weekGrade)
        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(18), 0, 0, 0)
        }
        side.addView(ui.tv("THIS WEEK", 11f, ui.gray).apply { letterSpacing = 0.25f })
        side.addView(ui.tv("${Mono.dur(avg)} a day", 16f, ui.white, ui.semi))
        side.addView(ui.tv("goal ${Mono.dur(goal.toLong())}", 13f, ui.dim, ui.light))
        top.addView(side)
        col.addView(top, lp(top = 8))
        if (Mono.roastOn(this)) {
            col.addView(ui.tv(Mono.gradeRoast(Mono.grade(weekRatio)), 14f, ui.gray, ui.semi), lp(top = 6))
        }

        // Streak of days under the goal, counted in the background.
        val streakTv = ui.tv("", 13f, ui.gray, ui.semi).apply { letterSpacing = 0.02f }
        col.addView(streakTv, lp(top = 10))
        Thread {
            val n = streak(this)
            runOnUiThread {
                streakTv.text = when (n) {
                    0 -> "No streak yet. Stay under your goal today to start one."
                    1 -> "1 day in a row under your goal"
                    else -> "$n days in a row under your goal"
                }
                streakTv.setTextColor(if (n > 0) ui.white else ui.dim)
            }
        }.start()

        // Chart
        val fmt = SimpleDateFormat("EEE", Locale.ENGLISH)
        val c = WeekChart(this).apply {
            values = DoubleArray(7) { i -> if (i < days.size) days[i].weighted / 60_000.0 else 0.0 }
            goalMin = goal / 60_000.0
            labels = days.map { fmt.format(Date(it.start)).uppercase(Locale.ENGLISH) }
            grades = days.mapIndexed { i, d -> if (i <= today) Mono.grade(d.weighted / goal) else "" }
            future = BooleanArray(7) { it > today }
            selected = this@StatsActivity.selected
            onSelect = { select(it) }
        }
        chart = c
        col.addView(c, LinearLayout.LayoutParams(match, ui.dp(230)).apply { topMargin = ui.dp(28) })
        col.addView(ui.tv("Social apps and games count twice, useful apps barely count. Dashed line is your goal. Tap a day.", 11f, ui.dark, ui.light), lp(top = 8))

        val dt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        detail = dt
        col.addView(dt, lp(top = 30))
        renderDetail()
        c.post { c.animateIn() }
    }

    private fun select(i: Int) {
        selected = i
        chart?.let { it.selected = i; it.invalidate() }
        renderDetail()
    }

    private fun renderDetail() {
        val dt = detail ?: return
        dt.removeAllViews()
        val goal = Mono.goalMin(this) * 60_000.0
        val (title, set) = when (selected) {
            -1 -> "THIS WEEK" to days.take(today + 1)
            today -> "TODAY" to listOf(days[today])
            else -> SimpleDateFormat("EEEE", Locale.ENGLISH).format(Date(days[selected].start)).uppercase(Locale.ENGLISH) to listOf(days[selected])
        }
        val total = set.sumOf { it.total }
        val ratio = if (set.isEmpty()) 0.0 else set.sumOf { it.weighted } / set.size / goal
        dt.addView(ui.header(title))
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        r.addView(ui.tv(Mono.dur(total), 30f, ui.white), LinearLayout.LayoutParams(0, wrap, 1f))
        r.addView(ui.tv(Mono.grade(ratio), 30f, ui.gray))
        dt.addView(r, lp(top = 4))

        val apps = HashMap<String, Long>()
        for (d in set) for ((p, t) in d.apps) apps[p] = (apps[p] ?: 0L) + t
        val sorted = apps.entries.filter { it.value >= 60_000 }.sortedByDescending { it.value }.take(15)
        dt.addView(ui.header("WHERE IT WENT"), lp(top = 32))
        if (sorted.isEmpty()) {
            dt.addView(ui.tv("Nothing yet.", 15f, ui.dark, ui.light), lp(top = 12))
            return
        }
        val maxT = sorted.first().value.toFloat()
        for ((pkg, t) in sorted) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val line1 = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            line1.addView(ui.tv(label(pkg), 17f, ui.white, ui.semi), LinearLayout.LayoutParams(0, wrap, 1f))
            val w = Mono.weight(this, pkg)
            if (w != 1.0) line1.addView(ui.tv(if (w > 1.0) "×2" else "barely counts", 11f, ui.dim).apply { setPadding(0, 0, ui.dp(10), 0) })
            line1.addView(ui.tv(Mono.dur(t), 14f, ui.gray, ui.semi))
            row.addView(line1)
            val bar = ThinLine(this).apply {
                fraction = t / maxT
                fill = when {
                    w > 1.0 -> Color.rgb(140, 140, 140)
                    w < 1.0 -> Color.rgb(70, 70, 70)
                    else -> Color.WHITE
                }
            }
            row.addView(bar, LinearLayout.LayoutParams(match, ui.dp(2)).apply { topMargin = ui.dp(6) })
            dt.addView(row, lp(top = 16))
        }
    }

    private fun label(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) {
        Mono.SOCIAL[pkg] ?: pkg.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }

    private fun lp(top: Int = 0) = LinearLayout.LayoutParams(match, wrap).apply { topMargin = ui.dp(top) }

    // ---------- Data ----------

    companion object {
        fun weekStart(now: Long): Long {
            val cal = Calendar.getInstance()
            cal.timeInMillis = Mono.startOfDay(now)
            while (cal.get(Calendar.DAY_OF_WEEK) != cal.firstDayOfWeek) cal.add(Calendar.DAY_OF_YEAR, -1)
            return cal.timeInMillis
        }

        /** Foreground time per app per day for the current week, from Android's usage events. */
        fun load(ctx: Context): List<Day> = loadRange(ctx, weekStart(System.currentTimeMillis()), 7)

        /** Today so far: real time and time weighted by app type. */
        fun today(ctx: Context): Day = loadRange(ctx, Mono.startOfDay(System.currentTimeMillis()), 1)[0]

        /**
         * Days in a row under the daily goal, counted back from yesterday.
         * Finished days are remembered, because Android keeps usage events for only about a week.
         */
        fun streak(ctx: Context): Int {
            val p = Mono.prefs(ctx)
            val goal = Mono.goalMin(ctx) * 60_000L
            val today = Mono.startOfDay(System.currentTimeMillis())
            val n = 30
            val start = Mono.addDays(today, -n)
            val first = LongArray(1)
            val days = loadRange(ctx, start, n, first)
            val e = p.edit()
            for (d in days) {
                // A day counts as known if events reach back to its start.
                if (first[0] in 1..d.start) e.putLong("dw_${d.start}", d.weighted)
            }
            e.apply()
            var count = 0
            var day = Mono.addDays(today, -1)
            for (i in 0 until 365) {
                val w = p.getLong("dw_$day", -1)
                if (w < 0 || w > goal) break
                count++
                day = Mono.addDays(day, -1)
            }
            return count
        }

        fun loadRange(ctx: Context, start: Long, n: Int, firstEvent: LongArray? = null): List<Day> {
            val now = System.currentTimeMillis()
            val days = (0 until n).map { Day(Mono.addDays(start, it)) }
            val ends = (0 until n).map { Mono.addDays(start, it + 1) }

            val skip = HashSet<String>()
            skip += ctx.packageName
            skip += "com.android.systemui"
            try {
                val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                for (r in ctx.packageManager.queryIntentActivities(home, 0)) skip += r.activityInfo.packageName
            } catch (_: Exception) {}
            try {
                val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                for (m in imm.inputMethodList) skip += m.packageName
            } catch (_: Exception) {}

            val weights = HashMap<String, Double>()

            fun add(pkg: String, from: Long, to: Long) {
                if (pkg in skip || to <= from) return
                for (i in 0 until n) {
                    val a = max(from, days[i].start)
                    val b = min(to, ends[i])
                    if (b <= a) continue
                    val d = days[i]
                    val t = b - a
                    d.total += t
                    if (Mono.isSocial(pkg)) d.social += t
                    d.weightedMs += t * weights.getOrPut(pkg) { Mono.weight(ctx, pkg) }
                    d.apps[pkg] = (d.apps[pkg] ?: 0L) + t
                }
            }

            try {
                val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
                val ev = usm.queryEvents(start, now)
                val e = UsageEvents.Event()
                var cur: String? = null
                var since = 0L
                while (ev.hasNextEvent()) {
                    ev.getNextEvent(e)
                    val t = e.timeStamp
                    if (firstEvent != null && firstEvent[0] == 0L) firstEvent[0] = t
                    val pkg = e.packageName ?: continue
                    when (e.eventType) {
                        1 -> if (cur != pkg) { // activity resumed
                            cur?.let { add(it, since, t) }
                            cur = pkg; since = t
                        }
                        2 -> if (cur == pkg) { add(pkg, since, t); cur = null } // activity paused
                        16, 17, 26 -> { cur?.let { add(it, since, t) }; cur = null } // screen off, keyguard, shutdown
                    }
                }
                cur?.let { add(it, since, now) }
            } catch (_: Exception) {}
            return days
        }
    }
}

/** Seven bars for the week: green under the goal, red over it, dashed goal line. */
@SuppressLint("ViewConstructor")
class WeekChart(ctx: Context) : View(ctx) {
    var values = DoubleArray(7)
    var goalMin = 120.0
    var labels: List<String> = emptyList()
    var grades: List<String> = emptyList()
    var future = BooleanArray(7)
    var selected = -1
    var onSelect: ((Int) -> Unit)? = null

    private val d = ctx.resources.displayMetrics.density
    private val sd = ctx.resources.displayMetrics.scaledDensity
    private val grow = FloatArray(7)
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val goalP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.rgb(150, 150, 150)
        strokeWidth = 1.2f * d
        pathEffect = DashPathEffect(floatArrayOf(5 * d, 5 * d), 0f)
    }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = ctx.resources.getFont(R.font.assistant_bold)
    }
    private val r = RectF()
    private val green = Color.rgb(70, 190, 110)
    private val red = Color.rgb(235, 80, 80)

    /** Bars rise one after another; the whole thing takes under half a second. */
    fun animateIn() {
        val per = 260f
        val stagger = 30f
        val total = per + stagger * 6
        val ease = DecelerateInterpolator(1.6f)
        ValueAnimator.ofFloat(0f, total).apply {
            duration = total.toLong()
            addUpdateListener {
                val t = it.animatedValue as Float
                for (i in 0 until 7) grow[i] = ease.getInterpolation(((t - i * stagger) / per).coerceIn(0f, 1f))
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val bottomArea = 44 * d
        val topPad = 14 * d
        val chartH = h - bottomArea - topPad
        val maxV = max(goalMin * 1.4, (values.maxOrNull() ?: 0.0) * 1.1).coerceAtLeast(1.0)
        val colW = w / 7f
        val bw = colW * 0.46f
        val base = topPad + chartH

        for (i in 0 until 7) {
            val cx = colW * (i + 0.5f)
            if (future[i]) {
                bar.color = Color.rgb(40, 40, 40)
                r.set(cx - bw / 2, base - 2 * d, cx + bw / 2, base)
                canvas.drawRect(r, bar)
            } else {
                val bh = (chartH * min(values[i] / maxV, 1.0)).toFloat() * grow[i]
                bar.color = if (values[i] <= goalMin) green else red
                if (selected != -1 && selected != i) bar.alpha = 110
                r.set(cx - bw / 2, base - max(bh, 2 * d * grow[i]), cx + bw / 2, base)
                canvas.drawRoundRect(r, 4 * d, 4 * d, bar)
                bar.alpha = 255
            }
            val on = selected == i || selected == -1
            txt.textSize = 10 * sd
            txt.color = if (future[i]) Color.rgb(60, 60, 60) else if (on) Color.WHITE else Color.rgb(110, 110, 110)
            canvas.drawText(labels.getOrElse(i) { "" }, cx, base + 18 * d, txt)
            txt.textSize = 11 * sd
            txt.color = if (on) Color.rgb(170, 170, 170) else Color.rgb(90, 90, 90)
            canvas.drawText(grades.getOrElse(i) { "" }, cx, base + 36 * d, txt)
        }

        val gy = base - (chartH * min(goalMin / maxV, 1.0)).toFloat()
        canvas.drawLine(0f, gy, w, gy, goalP)
        txt.textSize = 9 * sd
        txt.color = Color.rgb(150, 150, 150)
        txt.textAlign = Paint.Align.RIGHT
        canvas.drawText("GOAL", w, gy - 5 * d, txt)
        txt.textAlign = Paint.Align.CENTER
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_UP) {
            val i = (e.x / (width / 7f)).toInt().coerceIn(0, 6)
            if (!future[i]) onSelect?.invoke(i)
        }
        return true
    }
}
