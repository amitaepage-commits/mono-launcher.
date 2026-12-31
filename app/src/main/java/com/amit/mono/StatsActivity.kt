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
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Stats. Everyone gets this week; the month map, the year, the week-to-week comparison,
 * when you scroll and "Mono stopped you" are premium. Only real time is shown; the grade
 * uses weighted time (see [Mono.weight]) and is explained on the website, not in the app.
 */
class StatsActivity : Activity() {

    class Day(val start: Long) {
        val apps = HashMap<String, Long>()
        var total = 0L
        var social = 0L
        /** Screen time weighted by app type (see [Mono.weight]), in ms. */
        var weightedMs = 0.0
        val weighted: Long get() = weightedMs.toLong()
        /** Time in each hour of the day, in ms. */
        val hours = LongArray(24)
        var pickups = 0
        var unlocks = 0
        var screenOns = 0
        /** First pickup of the day, or -1. */
        var firstPickup = -1L
    }

    private lateinit var ui: Ui
    private lateinit var col: LinearLayout
    private var week: List<Day> = emptyList()
    private var weekRecs: List<History.Rec> = emptyList()
    private var lastWeek: List<History.Rec> = emptyList()
    private var recs: List<History.Rec> = emptyList()
    private var today = 0
    private var selected = 0 // day of the week, or -1 for the whole week
    private var tab = 0 // 0 week, 1 month, 2 year
    private var monthOffset = 0 // 0 is this month, 1 last month...
    private var yearWeeks = false
    private var chart: WeekChart? = null
    private var detail: LinearLayout? = null
    private var dayCard: LinearLayout? = null
    private var monthSwipe: View? = null
    private lateinit var backGestures: GestureDetector

    private val match = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

    private val green = Color.rgb(70, 190, 110)
    private val red = Color.rgb(235, 80, 80)
    private val lockGray = Color.rgb(106, 106, 106)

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

        // Swipe right goes back to the home screen, except on the month calendar, where it changes month.
        backGestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null) return false
                val dx = e2.x - e1.x
                if (dx < ui.dp(60) || vx < 400 || abs(dx) < abs(e2.y - e1.y) * 1.5f) return false
                monthSwipe?.let { v ->
                    val box = android.graphics.Rect()
                    if (v.isShown && v.getGlobalVisibleRect(box) && box.contains(e1.rawX.toInt(), e1.rawY.toInt())) return false
                }
                finish()
                return true
            }
        })
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (::backGestures.isInitialized) backGestures.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    @Suppress("DEPRECATION")
    override fun finish() {
        super.finish()
        overridePendingTransition(R.anim.slide_in_left, R.anim.slide_out_right)
    }

    override fun onResume() {
        super.onResume()
        if (!Mono.hasUsage(this)) { showNeedsAccess(); return }
        col.removeAllViews()
        col.addView(ui.header("STATS"))
        Thread {
            try { History.sync(this, force = true) } catch (_: Exception) {}
            val now = System.currentTimeMillis()
            val ws = weekStart(now)
            val w = loadRange(this, ws, 7)
            val lws = Mono.addDays(ws, -7)
            val lw = loadRange(this, lws, 7).map { d -> History.get(this, d.start) ?: History.fromDay(this, d) }
            val todayStart = Mono.startOfDay(now)
            val r = History.range(this, Mono.addDays(todayStart, -400), todayStart)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                week = w
                weekRecs = w.map { History.fromDay(this, it) }
                lastWeek = lw
                recs = r
                today = week.indexOfLast { it.start <= System.currentTimeMillis() }.coerceAtLeast(0)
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

    private val goal get() = Mono.goalMin(this) * 60_000.0
    private val premium get() = Mono.premium(this)

    private fun render() {
        col.removeAllViews()
        monthSwipe = null
        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(ui.header("STATS"), LinearLayout.LayoutParams(0, wrap, 1f))
        listOf("WEEK", "MONTH", "YEAR").forEachIndexed { i, name ->
            val t = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ui.dp(if (i == 0) 0 else 16), ui.dp(8), 0, ui.dp(8))
                setOnClickListener { if (tab != i) { tab = i; render() } }
            }
            if (i > 0 && !premium) t.addView(lockIcon(), LinearLayout.LayoutParams(ui.dp(10), ui.dp(10)).apply { rightMargin = ui.dp(4) })
            t.addView(ui.tv(name, 11f, if (tab == i) ui.white else ui.dim).apply { letterSpacing = 0.2f })
            head.addView(t)
        }
        col.addView(head)
        when (tab) {
            0 -> renderWeek()
            1 -> if (premium) renderMonth() else historyCard()
            else -> if (premium) renderYear() else historyCard()
        }
    }

    private fun lockIcon() = ImageView(this).apply {
        setImageResource(R.drawable.ic_lock)
        setColorFilter(lockGray)
    }

    /** A section heading; for a free user a premium section gets a small gray lock and nothing else. */
    private fun section(title: String, prem: Boolean, top: Int = 36): Boolean {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        r.addView(ui.header(title))
        val locked = prem && !premium
        if (locked) r.addView(lockIcon(), LinearLayout.LayoutParams(ui.dp(11), ui.dp(11)).apply { leftMargin = ui.dp(6) })
        col.addView(r, lp(top = top))
        return !locked
    }

    /** For a free user: how much history is already waiting for them. */
    private fun historyCard() {
        val n = max(History.savedDays(this), 1)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(ui.dp(16), ui.dp(16), ui.dp(16), ui.dp(16))
            background = cardBg()
        }
        box.addView(ui.tv(if (n == 1) "1 day of history saved" else "$n days of history saved", 14f, Color.rgb(185, 185, 185), ui.semi))
        box.addView(ui.tv("Unlock to see them", 12f, lockGray, ui.light), LinearLayout.LayoutParams(wrap, wrap).apply { topMargin = ui.dp(2) })
        col.addView(box, lp(top = 24))
    }

    private fun cardBg() = GradientDrawable().apply {
        cornerRadius = ui.dpf(14f)
        setColor(Color.BLACK)
        setStroke(ui.dp(1), Color.rgb(42, 42, 42))
    }

    private fun openGrades() {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Mono.GRADES_URL))) } catch (_: Exception) {}
    }

    /** Big grade on the left (a tap opens how grades work), real time on the right. */
    private fun gradeHeader(grade: String, label: String, perDay: Long, extra: String?, extraColor: Int, onSide: (() -> Unit)? = null) {
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(ui.tv(grade, 76f, ui.white).apply { setOnClickListener { openGrades() } })
        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(18), 0, 0, 0)
            if (onSide != null) setOnClickListener { onSide() }
        }
        side.addView(ui.tv(label, 11f, ui.gray).apply { letterSpacing = 0.25f })
        side.addView(ui.tv("${Mono.dur(perDay)} a day", 16f, ui.white, ui.semi))
        if (extra != null) side.addView(ui.tv(extra, 13f, extraColor, ui.semi))
        side.addView(ui.tv("goal ${Mono.dur(goal.toLong())}", 13f, ui.dim, ui.light))
        top.addView(side)
        col.addView(top, lp(top = 12))
        val roast = if (Mono.roastOn(this) && grade != "–") Mono.gradeRoast(grade) else ""
        if (roast.isNotEmpty()) col.addView(ui.tv(roast, 14f, ui.gray, ui.semi), lp(top = 6))
    }

    // ---------- Week ----------

    private fun renderWeek() {
        val elapsed = week.take(today + 1)
        val weekRatio = if (elapsed.isEmpty()) 0.0 else elapsed.sumOf { it.weighted } / elapsed.size / goal
        val avg = if (elapsed.isEmpty()) 0L else elapsed.sumOf { it.total } / elapsed.size
        gradeHeader(Mono.grade(weekRatio), "THIS WEEK", avg, null, ui.gray) { select(-1) }

        // Streak of days under the goal, counted in the background.
        val streakTv = ui.tv("", 13f, ui.gray, ui.semi).apply { letterSpacing = 0.02f }
        col.addView(streakTv, lp(top = 10))
        Thread {
            val n = streak(this)
            val ended = if (n == 0) endedStreak(this) else 0
            runOnUiThread {
                streakTv.text = when {
                    n == 1 -> "1 day in a row under your goal"
                    n > 1 -> "$n days in a row under your goal"
                    ended >= 2 -> "Streak ended at $ended days. Start again today."
                    else -> "No streak yet. Stay under your goal today to start one."
                }
                streakTv.setTextColor(if (n > 0) ui.white else if (ended >= 2) ui.gray else ui.dim)
            }
        }.start()

        val fmt = SimpleDateFormat("EEE", Locale.ENGLISH)
        val c = WeekChart(this).apply {
            values = DoubleArray(7) { i -> if (i < week.size) week[i].total / 60_000.0 else 0.0 }
            over = BooleanArray(7) { i -> i < week.size && week[i].weighted > goal }
            labels = week.map { fmt.format(Date(it.start)).uppercase(Locale.ENGLISH) }
            grades = week.mapIndexed { i, d -> if (i <= today) Mono.grade(d.weighted / goal) else "" }
            future = BooleanArray(7) { it > today }
            selected = this@StatsActivity.selected
            onSelect = { select(it) }
        }
        chart = c
        col.addView(c, LinearLayout.LayoutParams(match, ui.dp(230)).apply { topMargin = ui.dp(28) })
        col.addView(ui.tv("Tap a day.", 11f, ui.dark, ui.light), lp(top = 8))

        val dt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        detail = dt
        col.addView(dt, lp(top = 30))
        renderDetail()
        c.post { c.animateIn() }

        val sofar = weekRecs.take(today + 1)
        if (section("VS LAST WEEK", true)) compareWeeks(sofar)
        if (section("WHEN YOU SCROLL", true)) hoursSection(sofar)
        if (section("MONO STOPPED YOU", true)) stoppedSection(sofar)
        if (!premium) historyCard()
    }

    private fun select(i: Int) {
        selected = i
        chart?.let { it.selected = i; it.invalidate() }
        renderDetail()
    }

    private fun renderDetail() {
        val dt = detail ?: return
        dt.removeAllViews()
        if (week.isEmpty()) return
        val (title, set) = when (selected) {
            -1 -> "THIS WEEK" to week.take(today + 1)
            today -> "TODAY" to listOf(week[today])
            else -> SimpleDateFormat("EEEE", Locale.ENGLISH).format(Date(week[selected].start)).uppercase(Locale.ENGLISH) to listOf(week[selected])
        }
        val total = set.sumOf { it.total }
        val ratio = if (set.isEmpty()) 0.0 else set.sumOf { it.weighted } / set.size / goal
        dt.addView(ui.header(title))
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
        }
        r.addView(ui.tv(Mono.dur(total), 30f, ui.white), LinearLayout.LayoutParams(0, wrap, 1f))
        r.addView(ui.tv(Mono.grade(ratio), 30f, ui.gray).apply { setOnClickListener { openGrades() } })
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
            line1.addView(ui.tv(Mono.dur(t), 14f, ui.gray, ui.semi))
            row.addView(line1)
            row.addView(ThinLine(this).apply { fraction = t / maxT; fill = Color.WHITE },
                LinearLayout.LayoutParams(match, ui.dp(2)).apply { topMargin = ui.dp(6) })
            dt.addView(row, lp(top = 16))
        }
    }

    private fun row(into: LinearLayout, left: String, right: String, rightColor: Int = Color.rgb(185, 185, 185)) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, ui.dp(6), 0, ui.dp(6))
        }
        r.addView(ui.tv(left, 15f, ui.white, ui.semi), LinearLayout.LayoutParams(0, wrap, 1f))
        r.addView(ui.tv(right, 14f, rightColor, ui.semi))
        into.addView(r)
    }

    private fun diffText(minutes: Long): Pair<String, Int> = when {
        minutes < 0 -> "${Mono.dur(-minutes * 60_000)} less" to green
        minutes > 0 -> "${Mono.dur(minutes * 60_000)} more" to red
        else -> "the same" to ui.gray
    }

    private fun compareWeeks(now: List<History.Rec>) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(box, lp(top = 8))
        val cur = now.filter { it.total > 0 }
        val prev = lastWeek.filter { it.total > 0 }
        if (cur.isEmpty() || prev.isEmpty()) {
            box.addView(ui.tv("Next week you'll see how it compares to this one.", 13f, ui.dim, ui.light))
            return
        }
        val (t, c) = diffText((cur.sumOf { it.total } / cur.size - prev.sumOf { it.total } / prev.size) / 60_000)
        row(box, "Every day", t, c)
        // The apps that changed most, per day.
        val a = HashMap<String, Long>()
        for (d in cur) for ((p, v) in d.apps) a[p] = (a[p] ?: 0L) + v
        val b = HashMap<String, Long>()
        for (d in prev) for ((p, v) in d.apps) b[p] = (b[p] ?: 0L) + v
        val change = (a.keys + b.keys).associateWith { ((a[it] ?: 0L) / cur.size - (b[it] ?: 0L) / prev.size) / 60_000 }
            .filter { abs(it.value) >= 5 }.entries.sortedByDescending { abs(it.value) }.take(2)
        for ((p, m) in change) {
            val (tt, cc) = diffText(m)
            row(box, label(p), "$tt a day", cc)
        }
    }

    /** Time by hour, pickups and the first pickup, averaged over the days used. */
    private fun hoursSection(set: List<History.Rec>) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(box, lp(top = 12))
        val used = set.filter { it.total > 0 }
        if (used.isEmpty()) { box.addView(ui.tv("Nothing yet.", 15f, ui.dark, ui.light)); return }
        val hours = DoubleArray(24) { h -> used.sumOf { it.hours[h] }.toDouble() / used.size }
        box.addView(HourChart(this).apply { values = hours }, LinearLayout.LayoutParams(match, ui.dp(70)))
        // The busiest three hours in a row.
        var best = 0
        var bestV = -1.0
        for (h in 0 until 24) {
            val v = hours[h] + hours[(h + 1) % 24] + hours[(h + 2) % 24]
            if (v > bestV) { bestV = v; best = h }
        }
        val all = hours.sum()
        val share = if (all > 0) (bestV / all * 100).roundToInt() else 0
        val spacer = View(this)
        box.addView(spacer, LinearLayout.LayoutParams(match, ui.dp(10)))
        row(box, "Busiest hours", "${Mono.hm(best * 60)}–${Mono.hm(((best + 3) % 24) * 60)} · $share%")
        row(box, "Phone pickups", "${used.sumOf { it.pickups } / used.size} a day")
        val firsts = used.filter { it.firstPickup > 0 }.map { ((it.firstPickup - it.day) / 60_000).toInt() }
        if (firsts.isNotEmpty()) row(box, "First pickup", Mono.hm(firsts.sum() / firsts.size))
    }

    // Card colors: background, border, number, caption.
    private val tones = listOf(
        intArrayOf(Color.rgb(14, 36, 22), Color.rgb(31, 90, 51), Color.rgb(70, 190, 110), Color.rgb(143, 211, 165)),
        intArrayOf(Color.rgb(30, 34, 16), Color.rgb(74, 85, 32), Color.rgb(168, 192, 72), Color.rgb(207, 220, 143)),
        intArrayOf(Color.rgb(42, 26, 10), Color.rgb(106, 64, 18), Color.rgb(224, 144, 42), Color.rgb(240, 195, 138)),
        intArrayOf(Color.rgb(42, 15, 15), Color.rgb(106, 32, 32), Color.rgb(235, 80, 80), Color.rgb(243, 160, 160)),
        intArrayOf(Color.BLACK, Color.rgb(42, 42, 42), Color.WHITE, Color.rgb(138, 138, 138))
    )

    private fun statCard(tone: IntArray, big: String, small: String): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(ui.dp(12), ui.dp(10), ui.dp(12), ui.dp(12))
        background = GradientDrawable().apply { cornerRadius = ui.dpf(12f); setColor(tone[0]); setStroke(ui.dp(1), tone[1]) }
        addView(ui.tv(big, 22f, tone[2]))
        addView(ui.tv(small, 11f, tone[3], ui.semi))
    }

    /** "never mind" colored by its share of the pauses; cooldowns by how many. */
    private fun stoppedSection(set: List<History.Rec>) {
        val pauses = set.sumOf { it.pauses }
        val nm = set.sumOf { it.neverMind }
        val cd = set.sumOf { it.cooldowns }
        val share = if (pauses > 0) nm * 100 / pauses else -1
        val nmTone = when {
            share < 0 -> tones[4]
            share >= 50 -> tones[0]
            share >= 30 -> tones[1]
            share >= 15 -> tones[2]
            else -> tones[3]
        }
        // Up to five weeks in a month: scale the weekly bands.
        val weeks = max(1.0, set.size / 7.0)
        val perWeek = cd / weeks
        val cdTone = when {
            cd == 0 -> tones[0]
            perWeek <= 2 -> tones[1]
            perWeek <= 4 -> tones[2]
            else -> tones[3]
        }
        val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        r.addView(statCard(nmTone, if (pauses > 0) "$nm of $pauses" else "0", "never mind at the pause"),
            LinearLayout.LayoutParams(0, wrap, 1f).apply { rightMargin = ui.dp(5) })
        r.addView(statCard(cdTone, "$cd", "cooldowns hit"),
            LinearLayout.LayoutParams(0, wrap, 1f).apply { leftMargin = ui.dp(5) })
        col.addView(r, lp(top = 12))
    }

    // ---------- Month ----------

    /** Every day Mono knows about: saved days plus this week as it stands. */
    private fun allDays(): Map<Long, History.Rec> {
        val m = HashMap<Long, History.Rec>()
        for (r in recs) m[r.day] = r
        for (r in lastWeek) if (r.total > 0 && r.day !in m) m[r.day] = r
        for ((i, r) in weekRecs.withIndex()) if (i <= today) m[r.day] = r
        return m
    }

    private fun monthStart(offset: Int): Long = Calendar.getInstance().apply {
        timeInMillis = Mono.startOfDay(System.currentTimeMillis())
        set(Calendar.DAY_OF_MONTH, 1)
        add(Calendar.MONTH, -offset)
    }.timeInMillis

    /** How many months back there is history, up to 11. */
    private fun monthsBack(): Int {
        val first = Calendar.getInstance().apply { timeInMillis = allDays().keys.minOrNull() ?: System.currentTimeMillis() }
        val now = Calendar.getInstance()
        val n = (now.get(Calendar.YEAR) - first.get(Calendar.YEAR)) * 12 + now.get(Calendar.MONTH) - first.get(Calendar.MONTH)
        return n.coerceIn(0, 11)
    }

    private fun renderMonth() {
        val all = allDays()
        val start = monthStart(monthOffset)
        val end = monthStart(monthOffset - 1)
        val inMonth = all.values.filter { it.day in start until end && it.total > 0 }.sortedBy { it.day }
        val ratio = if (inMonth.isEmpty()) 0.0 else inMonth.sumOf { it.weighted } / inMonth.size / goal
        val avg = if (inMonth.isEmpty()) 0L else inMonth.sumOf { it.total } / inMonth.size
        val prevStart = monthStart(monthOffset + 1)
        val prev = all.values.filter { it.day in prevStart until start && it.total > 0 }
        var extra: String? = null
        var extraColor = ui.gray
        if (prev.isNotEmpty() && inMonth.isNotEmpty()) {
            val (t, c) = diffText((avg - prev.sumOf { it.total } / prev.size) / 60_000)
            extra = "$t than ${SimpleDateFormat("MMMM", Locale.ENGLISH).format(Date(prevStart))}"
            extraColor = c
        }
        val name = SimpleDateFormat("MMMM", Locale.ENGLISH).format(Date(start)).uppercase(Locale.ENGLISH)
        gradeHeader(if (inMonth.isEmpty()) "–" else Mono.grade(ratio), name, avg, extra, extraColor)

        // Month switcher
        val back = monthsBack()
        val nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        nav.addView(ui.tv("‹", 26f, if (monthOffset < back) ui.white else ui.dark).apply {
            setPadding(0, 0, ui.dp(20), 0)
            setOnClickListener { if (monthOffset < back) { monthOffset++; render() } }
        })
        nav.addView(ui.tv(SimpleDateFormat("MMMM yyyy", Locale.ENGLISH).format(Date(start)).uppercase(Locale.ENGLISH), 11f, ui.gray).apply {
            letterSpacing = 0.2f
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(0, wrap, 1f))
        nav.addView(ui.tv("›", 26f, if (monthOffset > 0) ui.white else ui.dark).apply {
            setPadding(ui.dp(20), 0, 0, 0)
            setOnClickListener { if (monthOffset > 0) { monthOffset--; render() } }
        })
        col.addView(nav, lp(top = 26))

        val swipe = SwipeFrame(this) { dir ->
            if (dir > 0 && monthOffset < back) { monthOffset++; render() }
            else if (dir < 0 && monthOffset > 0) { monthOffset--; render() }
        }
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        swipe.addView(grid, FrameLayout.LayoutParams(match, wrap))
        monthSwipe = swipe
        col.addView(swipe, lp(top = 8))

        // Weekday letters
        val cal = Calendar.getInstance()
        val firstDow = cal.firstDayOfWeek
        val letters = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val names = listOf("S", "M", "T", "W", "T", "F", "S")
        for (k in 0 until 7) letters.addView(ui.tv(names[(firstDow - 1 + k) % 7], 10f, ui.dim).apply { gravity = Gravity.CENTER },
            LinearLayout.LayoutParams(0, wrap, 1f))
        grid.addView(letters)

        cal.timeInMillis = start
        val lead = (cal.get(Calendar.DAY_OF_WEEK) - firstDow + 7) % 7
        val daysIn = cal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val todayStart = Mono.startOfDay(System.currentTimeMillis())
        var cell = 0
        var rowL = LinearLayout(this)
        while (cell < lead + daysIn) {
            if (cell % 7 == 0) {
                rowL = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                grid.addView(rowL, lp(top = 5))
            }
            val v: View = if (cell < lead) View(this) else {
                val dayNum = cell - lead + 1
                val day = Mono.startOfDay(Calendar.getInstance().apply { timeInMillis = start; set(Calendar.DAY_OF_MONTH, dayNum) }.timeInMillis)
                val r = all[day]?.takeIf { it.total > 0 }
                val g = r?.let { Mono.grade(it.weighted / goal) }
                ui.tv("$dayNum", 12f, if (g != null) Color.BLACK else ui.dark).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, ui.dp(9), 0, ui.dp(9))
                    background = GradientDrawable().apply {
                        cornerRadius = ui.dpf(7f)
                        setColor(if (g != null) Mono.gradeColor(g) else Color.rgb(22, 22, 22))
                        if (day == todayStart) setStroke(ui.dp(1), Color.WHITE)
                    }
                    if (r != null) setOnClickListener { showDayCard(r) }
                }
            }
            rowL.addView(v, LinearLayout.LayoutParams(0, wrap, 1f).apply {
                leftMargin = ui.dp(2); rightMargin = ui.dp(2)
            })
            cell++
        }
        while (cell % 7 != 0) {
            rowL.addView(View(this), LinearLayout.LayoutParams(0, wrap, 1f).apply { leftMargin = ui.dp(2); rightMargin = ui.dp(2) })
            cell++
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(10))
            background = cardBg()
        }
        dayCard = card
        col.addView(card, lp(top = 16))
        val last = inMonth.lastOrNull()
        if (last != null) showDayCard(last) else card.addView(ui.tv("No days saved for this month.", 13f, ui.dim, ui.light), lp(top = 0).apply { bottomMargin = ui.dp(4) })
        col.addView(ui.tv("Tap a day.", 11f, ui.dark, ui.light), lp(top = 8))

        if (section("MONO STOPPED YOU", true)) stoppedSection(inMonth)
    }

    private fun showDayCard(r: History.Rec) {
        val card = dayCard ?: return
        card.removeAllViews()
        val t = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        t.addView(ui.tv(SimpleDateFormat("EEEE d MMMM", Locale.ENGLISH).format(Date(r.day)).uppercase(Locale.ENGLISH), 11f, ui.gray).apply {
            letterSpacing = 0.2f
        }, LinearLayout.LayoutParams(0, wrap, 1f))
        t.addView(ui.tv(Mono.grade(r.weighted / goal), 22f, ui.white).apply { setOnClickListener { openGrades() } })
        card.addView(t)
        card.addView(ui.tv(Mono.dur(r.total), 26f, ui.white))
        for ((p, v) in r.apps.entries.sortedByDescending { it.value }.take(3)) row(card, label(p), Mono.dur(v))
    }

    // ---------- Year ----------

    private fun renderYear() {
        val all = allDays().values.filter { it.total > 0 }
        val sw = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("MONTHS", "WEEKS").forEachIndexed { i, name ->
            val on = (i == 1) == yearWeeks
            sw.addView(ui.tv(name, 12f, if (on) Color.BLACK else ui.white).apply {
                letterSpacing = 0.12f
                gravity = Gravity.CENTER
                setPadding(0, ui.dp(9), 0, ui.dp(9))
                background = ui.pillBg(on)
                setOnClickListener { if (yearWeeks != (i == 1)) { yearWeeks = i == 1; render() } }
            }, LinearLayout.LayoutParams(0, wrap, 1f).apply { if (i == 1) leftMargin = ui.dp(8) })
        }
        col.addView(sw, lp(top = 18))

        // Fixed slots, oldest first, so a new user sees the year waiting to be filled:
        // always 12 months, and at least 12 weeks (up to 52 once there is more history).
        val slots = ArrayList<List<History.Rec>>()
        val labels = ArrayList<String>()
        val letter = SimpleDateFormat("MMM", Locale.ENGLISH)
        if (!yearWeeks) {
            for (k in 11 downTo 0) {
                val s = monthStart(k)
                val e = monthStart(k - 1)
                slots += all.filter { it.day in s until e }
                labels += letter.format(Date(s)).uppercase(Locale.ENGLISH).take(1)
            }
        } else {
            val ws = weekStart(System.currentTimeMillis())
            val first = all.minOfOrNull { it.day } ?: ws
            val back = (((ws - weekStart(first)) / (7 * 86_400_000L)).toInt() + 1).coerceIn(12, 52)
            for (k in back - 1 downTo 0) {
                val s = Mono.addDays(ws, -7 * k)
                val e = Mono.addDays(s, 7)
                slots += all.filter { it.day in s until e }
                // Month letter under the week that holds the 1st.
                val c = Calendar.getInstance().apply { timeInMillis = s }
                var l = ""
                for (d in 0 until 7) {
                    if (c.get(Calendar.DAY_OF_MONTH) == 1) l = letter.format(c.time).uppercase(Locale.ENGLISH).take(1)
                    c.add(Calendar.DAY_OF_YEAR, 1)
                }
                labels += l
            }
        }
        val unit = if (yearWeeks) "week" else "month"
        val avgs = slots.map { s -> if (s.isEmpty()) null else s.sumOf { it.total }.toDouble() / s.size / 60_000.0 }
        val pts = avgs.withIndex().filter { it.value != null }.map { it.index to it.value!! }
        if (pts.size < 2) {
            col.addView(ui.tv("After two ${unit}s with Mono you'll see your trend here.", 14f, ui.gray, ui.light)
                .apply { setLineSpacing(0f, 1.3f) }, lp(top = 22))
        } else {
            // Trend: least squares over the filled slots, in minutes per slot.
            val n = pts.size
            val sx = pts.sumOf { it.first }.toDouble()
            val sy = pts.sumOf { it.second }
            val sxy = pts.sumOf { it.first * it.second }
            val sxx = pts.sumOf { it.first * it.first }.toDouble()
            val k = (n * sxy - sx * sy) / (n * sxx - sx * sx)
            val per = abs(k).roundToInt()
            // Two points are a change, not yet a trend: say it against the last one.
            val every = if (n == 2) "than last $unit" else "every $unit"
            val (arrow, text, color) = when {
                per == 0 -> Triple("→", if (n == 2) "About the same as last $unit" else "Steady: about the same every $unit", ui.gray)
                k < 0 -> Triple("↘", "Improving: ${per}m less a day $every", green)
                else -> Triple("↗", "Getting worse: ${per}m more a day $every", red)
            }
            val tr = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            tr.addView(ui.tv(arrow, 26f, color).apply { setPadding(0, 0, ui.dp(10), 0) })
            val txt = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            txt.addView(ui.tv(text, 15f, color, ui.semi))
            txt.addView(ui.tv("${Mono.dur((pts.first().second * 60_000).toLong())} to ${Mono.dur((pts.last().second * 60_000).toLong())} a day", 12f, ui.gray, ui.light))
            tr.addView(txt)
            col.addView(tr, lp(top = 22))
        }
        val c = YearChart(this).apply {
            values = avgs
            colors = slots.map { s -> if (s.isEmpty()) 0 else Mono.gradeColor(Mono.grade(s.sumOf { it.weighted }.toDouble() / s.size / goal)) }
            this.labels = labels
            thin = slots.size > 20
        }
        col.addView(c, LinearLayout.LayoutParams(match, ui.dp(200)).apply { topMargin = ui.dp(18) })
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

        /** Today so far: real time and weighted time. */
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
            return runUnder(ctx, Mono.addDays(today, -1), goal)
        }

        /** A finished day's weighted time, or -1 if Mono doesn't know it. */
        private fun dayWeighted(ctx: Context, day: Long): Long {
            val w = Mono.prefs(ctx).getLong("dw_$day", -1)
            return if (w >= 0) w else History.get(ctx, day)?.weighted ?: -1
        }

        /** Days in a row under [goal], counted back from [from]. */
        private fun runUnder(ctx: Context, from: Long, goal: Long): Int {
            var count = 0
            var day = from
            for (i in 0 until 365) {
                val w = dayWeighted(ctx, day)
                if (w < 0 || w > goal) break
                count++
                day = Mono.addDays(day, -1)
            }
            return count
        }

        /**
         * If yesterday broke a streak, how long that streak was; otherwise 0.
         * Call after [streak], which saves the finished days this reads.
         */
        fun endedStreak(ctx: Context): Int {
            val goal = Mono.goalMin(ctx) * 60_000L
            val yesterday = Mono.addDays(Mono.startOfDay(System.currentTimeMillis()), -1)
            if (dayWeighted(ctx, yesterday) <= goal) return 0
            return runUnder(ctx, Mono.addDays(yesterday, -1), goal)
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

            fun dayOf(t: Long): Int {
                for (i in 0 until n) if (t >= days[i].start && t < ends[i]) return i
                return -1
            }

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
                    // Split across the hours of the day. A 25-hour day puts its last hour in 23.
                    var x = a
                    while (x < b) {
                        val h = ((x - d.start) / 3_600_000L).toInt().coerceIn(0, 23)
                        val hEnd = d.start + (h + 1) * 3_600_000L
                        val end = if (h < 23 && hEnd > x) min(b, hEnd) else b
                        d.hours[h] += end - x
                        x = end
                    }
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
                    when (e.eventType) {
                        15 -> dayOf(t).let { if (it >= 0) days[it].screenOns++ } // screen on
                        18 -> dayOf(t).let { // unlocked
                            if (it >= 0) {
                                days[it].unlocks++
                                if (days[it].firstPickup < 0) days[it].firstPickup = t
                            }
                        }
                    }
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
            // With no lock screen there are no unlocks, so screen-ons count instead.
            for (d in days) d.pickups = if (d.unlocks > 0) d.unlocks else d.screenOns
            return days
        }
    }
}

/** Passes a sideways fling up as -1 (to the left) or 1 (to the right), and lets taps through. */
@SuppressLint("ViewConstructor")
class SwipeFrame(ctx: Context, private val onSwipe: (Int) -> Unit) : FrameLayout(ctx) {
    private val min = 60 * ctx.resources.displayMetrics.density
    private val detector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (e1 == null) return false
            val dx = e2.x - e1.x
            if (abs(dx) < min || abs(dx) < abs(e2.y - e1.y)) return false
            onSwipe(if (dx > 0) 1 else -1)
            return true
        }
    })

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        detector.onTouchEvent(ev)
        super.dispatchTouchEvent(ev)
        return true
    }
}

/** Seven bars of real time: green when the day's grade is on target, red when over. */
@SuppressLint("ViewConstructor")
class WeekChart(ctx: Context) : View(ctx) {
    var values = DoubleArray(7)
    var over = BooleanArray(7)
    var labels: List<String> = emptyList()
    var grades: List<String> = emptyList()
    var future = BooleanArray(7)
    var selected = -1
    var onSelect: ((Int) -> Unit)? = null

    private val d = ctx.resources.displayMetrics.density
    private val sd = ctx.resources.displayMetrics.scaledDensity
    private val grow = FloatArray(7)
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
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
        val maxV = max(60.0, (values.maxOrNull() ?: 0.0) * 1.1)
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
                bar.color = if (over[i]) red else green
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

/** Twenty-four thin bars, one per hour; the three busiest in white. */
class HourChart(ctx: Context) : View(ctx) {
    var values = DoubleArray(24)
    private val d = ctx.resources.displayMetrics.density
    private val sd = ctx.resources.displayMetrics.scaledDensity
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(90, 90, 90)
        typeface = ctx.resources.getFont(R.font.assistant_bold)
    }
    private val r = RectF()

    override fun onDraw(canvas: Canvas) {
        val labelH = 16 * d
        val h = height - labelH
        val mx = (values.maxOrNull() ?: 0.0).coerceAtLeast(1.0)
        val top = values.sortedDescending().getOrElse(2) { 0.0 }
        val cw = width / 24f
        for (i in 0 until 24) {
            val bh = max(2 * d, (values[i] / mx * h).toFloat())
            p.color = if (values[i] > 0 && values[i] >= top) Color.WHITE else Color.rgb(80, 80, 80)
            r.set(i * cw + cw * 0.15f, h - bh, (i + 1) * cw - cw * 0.15f, h)
            canvas.drawRoundRect(r, 2 * d, 2 * d, p)
        }
        txt.textSize = 10 * sd
        txt.textAlign = Paint.Align.LEFT
        for ((k, s) in listOf(0 to "00", 6 to "06", 12 to "12", 18 to "18")) canvas.drawText(s, k * cw, height - 2 * d, txt)
        txt.textAlign = Paint.Align.RIGHT
        canvas.drawText("24", width.toFloat(), height - 2 * d, txt)
    }
}

/**
 * The year: a fixed row of slots (12 months, or weeks), each filled slot a bar in its grade's color,
 * empty slots as faint tracks. A sharp line joins the bar tops. The axis starts below the lowest bar
 * so change is easy to see, but always spans at least an hour and a half, so one or two bars stay calm.
 */
class YearChart(ctx: Context) : View(ctx) {
    var values: List<Double?> = emptyList()
    var colors: List<Int> = emptyList()
    var labels: List<String> = emptyList()
    var thin = false
    private val d = ctx.resources.displayMetrics.density
    private val sd = ctx.resources.displayMetrics.scaledDensity
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeJoin = Paint.Join.MITER
        strokeCap = Paint.Cap.BUTT
    }
    private val hair = Paint().apply { color = Color.rgb(34, 34, 34) }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = ctx.resources.getFont(R.font.assistant_bold)
    }
    private val r = RectF()
    private val path = Path()

    private fun dur(m: Double): String {
        val t = m.roundToInt()
        return if (t >= 60) "${t / 60}h${String.format(Locale.US, "%02d", t % 60)}" else "${t}m"
    }

    override fun onDraw(canvas: Canvas) {
        val n = values.size
        if (n == 0) return
        val axisW = 40 * d
        val labelH = 20 * d
        val topPad = 8 * d
        val w = width - axisW
        val h = height - labelH
        val real = values.filterNotNull()
        val lo = real.minOrNull() ?: 0.0
        val hi = real.maxOrNull() ?: 60.0
        val pad = max(30.0, (hi - lo) * 0.25)
        var mn = max(0.0, floor((lo - pad) / 30) * 30)
        var mx = ceil((hi + pad / 2) / 30) * 30
        if (mx - mn < 90) { val c = (mx + mn) / 2; mn = max(0.0, floor((c - 45) / 30) * 30); mx = mn + 90 }
        val span = mx - mn
        val cw = w / n
        val gap = if (thin) 2f * d else min(8 * d, cw * 0.28f)
        fun y(v: Double) = (h - (v - mn) / span * (h - topPad)).toFloat()

        // Hairlines at the top and bottom of the axis.
        canvas.drawRect(0f, topPad, w, topPad + d, hair)
        canvas.drawRect(0f, h - d, w, h, hair)
        for (i in 0 until n) {
            val l = i * cw + gap / 2
            val rr = (i + 1) * cw - gap / 2
            p.color = Color.rgb(20, 20, 20) // empty track
            r.set(l, topPad, rr, h)
            canvas.drawRoundRect(r, 3 * d, 3 * d, p)
            val v = values[i] ?: continue
            p.color = colors.getOrElse(i) { Color.GRAY }
            r.set(l, y(v), rr, h)
            canvas.drawRoundRect(r, 3 * d, 3 * d, p)
        }
        if (real.size > 1) {
            path.reset()
            var started = false
            for (i in 0 until n) {
                val v = values[i] ?: continue
                val x = i * cw + cw / 2
                val yy = y(v) - 4 * d
                if (!started) { path.moveTo(x, yy); started = true } else path.lineTo(x, yy)
            }
            line.strokeWidth = 1.5f * d
            canvas.drawPath(path, line)
        }
        txt.textSize = 10 * sd
        txt.textAlign = Paint.Align.LEFT
        txt.color = Color.rgb(106, 106, 106)
        canvas.drawText(dur(mx), w + 6 * d, topPad + 8 * sd, txt)
        canvas.drawText(dur(mn), w + 6 * d, h, txt)
        txt.textAlign = Paint.Align.CENTER
        for (i in 0 until n) {
            val l = labels.getOrElse(i) { "" }
            if (l.isEmpty()) continue
            txt.color = if (values[i] != null) Color.rgb(170, 170, 170) else Color.rgb(70, 70, 70)
            canvas.drawText(l, i * cw + cw / 2, height - 4 * d, txt)
        }
    }
}
