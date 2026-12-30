package com.amit.mono

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Shared settings, social app list and permission checks. */
object Mono {
    const val DEFAULT_QUOTE = "Do the hard work, especially when you don't feel like it."

    /** Apps that get the "how long are you staying?" question and count double in Stats. */
    val SOCIAL = linkedMapOf(
        "com.instagram.android" to "Instagram",
        "com.instagram.barcelona" to "Threads",
        "com.zhiliaoapp.musically" to "TikTok",
        "com.ss.android.ugc.trill" to "TikTok",
        "com.zhiliaoapp.musically.go" to "TikTok Lite",
        "com.twitter.android" to "X",
        "com.facebook.katana" to "Facebook",
        "com.facebook.lite" to "Facebook Lite",
        "com.snapchat.android" to "Snapchat",
        "com.reddit.frontpage" to "Reddit",
        "com.google.android.youtube" to "YouTube",
        "com.pinterest" to "Pinterest",
        "com.tumblr" to "Tumblr",
        "com.bereal.ft" to "BeReal",
        "tv.twitch.android.app" to "Twitch"
    )

    fun isSocial(pkg: String?) = pkg != null && SOCIAL.containsKey(pkg)

    // One time limit shared by all social apps: these keys hold its state (see SocialGuard).
    const val LEFT = "left_social"
    const val SDAY = "sday_social"
    const val CLOSE = "close_social"
    const val CLOSED = "closed_social"
    const val LIMIT_NID = 2000

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences("mono", Context.MODE_PRIVATE)

    // ---------- Settings ----------

    /** Cooldown choices in minutes; -1 means until the end of the day. Minimum is 5. */
    val COOLDOWNS = listOf(5, 15, 30, 60, 120, 300, -1)
    val GOALS = listOf(60, 90, 120, 180, 240, 300)

    fun cooldownLabel(m: Int) = when {
        m == -1 -> "END OF DAY"
        m < 60 -> "$m MIN"
        else -> "${m / 60} H"
    }

    fun goalLabel(m: Int) = if (m % 60 == 0) "${m / 60}H" else "${m / 60}H${m % 60}"

    fun cooldownMin(c: Context): Int {
        val m = prefs(c).getInt("cooldown_min", 30)
        return if (m == -1) -1 else m.coerceAtLeast(5)
    }

    fun goalMin(c: Context): Int = prefs(c).getInt("goal_min", 180).coerceAtLeast(15)

    /** When an app that closed at [closedAt] can be opened again. Reads the setting live. */
    fun cooldownEnd(c: Context, closedAt: Long): Long {
        val m = cooldownMin(c)
        return if (m == -1) maxOf(endOfDay(closedAt), closedAt + 15 * 60_000L) else closedAt + m * 60_000L
    }

    fun startOfDay(t: Long): Long = Calendar.getInstance().apply {
        timeInMillis = t
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun addDays(t: Long, n: Int): Long = Calendar.getInstance().apply {
        timeInMillis = t
        add(Calendar.DAY_OF_YEAR, n)
    }.timeInMillis

    fun endOfDay(t: Long): Long = addDays(startOfDay(t), 1)

    fun hhmm(t: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(t))

    fun dur(ms: Long): String {
        val m = ms / 60_000
        val h = m / 60
        return if (h > 0) "${h}h ${m % 60}m" else "${m}m"
    }

    /**
     * Grade from weighted screen time divided by the daily goal. Up to 80% of the goal is an A+,
     * up to the goal an A, then every 10% over the goal drops one grade. F only at twice the goal.
     */
    fun grade(ratio: Double): String = when {
        ratio <= 0.8 -> "A+"
        ratio <= 1.0 -> "A"
        ratio <= 1.1 -> "B+"
        ratio <= 1.2 -> "B"
        ratio <= 1.3 -> "C+"
        ratio <= 1.4 -> "C"
        ratio < 2.0 -> "D"
        else -> "F"
    }

    /** Grade colors, from A+ (deep green) to F (red). Shared by Stats' map, bars and cards. */
    fun gradeColor(g: String): Int = when (g) {
        "A+" -> android.graphics.Color.rgb(47, 138, 79)
        "A" -> android.graphics.Color.rgb(70, 190, 110)
        "B+" -> android.graphics.Color.rgb(122, 154, 58)
        "B" -> android.graphics.Color.rgb(154, 138, 48)
        "C+" -> android.graphics.Color.rgb(176, 122, 42)
        "C" -> android.graphics.Color.rgb(184, 96, 42)
        "D" -> android.graphics.Color.rgb(192, 74, 58)
        else -> android.graphics.Color.rgb(235, 80, 80)
    }

    /**
     * Premium unlocks month, year, the week comparison, hours and "Mono stopped you".
     * There is no purchase yet, so everyone has it for now; the free view is ready for when there is.
     */
    fun premium(c: Context): Boolean = prefs(c).getBoolean("premium", true)

    const val GRADES_URL = "https://monolauncher.com/grades.html"

    // ---------- Weighting apps in Stats ----------

    const val W_HEAVY = 2.0
    const val W_USEFUL = 0.5

    /** Messaging, maps, study, work and banking apps that are known by package name. */
    private val USEFUL = setOf(
        // Messaging
        "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.telegram.messenger.web",
        "org.thoughtcrime.securesms", "com.google.android.apps.messaging", "com.samsung.android.messaging",
        "com.facebook.orca", "com.android.mms", "com.google.android.gm", "com.microsoft.office.outlook",
        "com.samsung.android.email.provider",
        // Maps and transport
        "com.google.android.apps.maps", "com.waze", "com.tranzmate", "com.moovit", "com.gett.android",
        // Study and work
        "com.google.android.apps.classroom", "com.google.android.apps.docs", "com.google.android.apps.docs.editors.docs",
        "com.google.android.apps.docs.editors.sheets", "com.google.android.apps.docs.editors.slides",
        "com.google.android.keep", "com.google.android.calendar", "com.samsung.android.calendar",
        "com.google.android.apps.tachyon", "com.google.android.apps.meetings", "com.microsoft.teams",
        "com.microsoft.office.word", "com.microsoft.office.excel", "com.microsoft.office.powerpoint",
        "com.microsoft.office.onenote", "com.microsoft.office.officehubrow", "com.microsoft.todos",
        "notion.id", "com.Slack", "us.zoom.videomeetings", "com.duolingo", "com.quizlet.quizletandroid",
        "com.google.android.apps.translate", "com.google.ar.lens", "com.wolfram.android.alpha",
        "com.photomath", "com.microblink.photomath", "com.openai.chatgpt", "com.anthropic.claude",
        "com.google.android.apps.bard", "com.samsung.android.app.notes",
        // Banking and payments
        "com.bnhp.payments.paymentsapp", "com.payboxapp", "com.ideomobile.hapoalim",
        "com.leumi.leumiwallet", "com.ideomobile.leumi", "com.ideomobile.discount", "com.ideomobile.mizrahi",
        "com.fibi.android", "com.ideomobile.fibi", "com.mercantile.mobile", "com.onezero.bank",
        "com.google.android.apps.walletnfcrel", "com.paypal.android.p2pmobile"
    )

    /** Parts of a package name that point to a useful app. */
    private val USEFUL_WORDS = listOf(
        "bank", "banking", "classroom", "school", "mashov", "webtop", "university", "moodle",
        "messag", "calendar", "maps", "navigation"
    )

    /**
     * How much an app's time counts toward the grade: social apps and games twice,
     * useful apps (study, work, maps, banking, messaging) half, everything else once.
     */
    fun weight(c: Context, pkg: String): Double = when {
        isSocial(pkg) -> W_HEAVY
        isGame(c, pkg) -> W_HEAVY
        isUseful(c, pkg) -> W_USEFUL
        else -> 1.0
    }

    fun isUseful(c: Context, pkg: String): Boolean {
        if (pkg in USEFUL) return true
        val low = pkg.lowercase(Locale.ROOT)
        if (USEFUL_WORDS.any { low.contains(it) }) return true
        if (Build.VERSION.SDK_INT < 26) return false
        return try {
            val cat = c.packageManager.getApplicationInfo(pkg, 0).category
            cat == ApplicationInfo.CATEGORY_PRODUCTIVITY || cat == ApplicationInfo.CATEGORY_MAPS
        } catch (_: Exception) { false }
    }

    // ---------- Opening social apps ----------

    /** Social sessions a day that need nothing typed. From the next one, a sentence is typed first. */
    const val FREE_OPENS = 1

    /** Social sessions started today. Switching apps inside a running session doesn't count. */
    fun opensToday(c: Context): Int {
        val p = prefs(c)
        return if (p.getLong("opens_day", 0) == startOfDay(System.currentTimeMillis())) p.getInt("opens_n", 0) else 0
    }

    fun countOpen(c: Context) {
        val n = opensToday(c) + 1
        prefs(c).edit().putLong("opens_day", startOfDay(System.currentTimeMillis())).putInt("opens_n", n).apply()
    }

    // ---------- Extending time ----------

    /** A sentence to type before getting more time. [shown] may carry an emoji that isn't typed. */
    class Line(val typed: String, val shown: String = typed, val note: String? = null)

    val SENTENCES = listOf(
        "I choose to keep scrolling",
        "This is a choice, not a habit",
        "I know what I'm giving up right now",
        "My time is worth more than this feed",
        "I am choosing this on purpose",
        "Nothing here will matter tomorrow",
        "I could be doing something real",
        "The feed will still be here later",
        "I'm trading my focus for this",
        "I am in control of my phone"
    ).map { Line(it) }

    val ROASTS = listOf(
        Line("I'm a loser who can't get his shit together"),
        Line("I'm a disgrace to my family"),
        Line("I'm a damaged semen"),
        Line("My thumb gets more exercise than I do"),
        Line("I'm watching strangers live their lives instead of mine"),
        Line("Professional scroller, amateur human"),
        Line("I'll start tomorrow. I won't."),
        Line("Even my phone is tired of me"),
        Line("The only greens I consume are from Uber Eats"),
        Line("I'm such a little Jeffrey", note = "this one's for Hamza"),
        Line("My ancestors are laughing at me right now"),
        Line("I drink matcha and wear quarter zips", "I drink matcha and wear quarter zips \uD83E\uDD40"),
        Line("Fuck me and my granny"),
        Line("I refresh the feed more than I refresh my life"),
        Line("My screen time report is my longest relationship"),
        Line("I've watched 400 videos and learned nothing"),
        Line("I'm one more scroll away from greatness. I'm not."),
        Line("My battery dies before my excuses do"),
        Line("I scroll like it's a paid job"),
        Line("The algorithm knows me better than I do"),
        Line("I have unread goals and I read every comment"),
        Line("Even the ads are tired of seeing me"),
        Line("I said five minutes an hour ago")
    )

    fun roastOn(c: Context) = prefs(c).getBoolean("roast_on", false)

    /** Roast mode's line under the weekly grade, aimed at the scrolling only. */
    fun gradeRoast(grade: String): String = when (grade) {
        "A+" -> "who are you and what did you do with the real you?"
        "A" -> "okay, we see you. don't let it go to your head."
        "B+" -> "almost a functioning human."
        "B" -> "the feed is winning, but barely."
        "C+" -> "mid. like your For You page."
        "C" -> "your screen time has screen time."
        "D" -> "your thumb has a six pack."
        else -> "I am a zero"
    }

    /** The list to type from now: the roasts when Roast mode is on. */
    fun lines(c: Context): List<Line> = if (prefs(c).getBoolean("roast_on", false)) ROASTS else SENTENCES

    private val rng = java.security.SecureRandom()

    /**
     * A random sentence index, never the same as the last one shown. Kotlin's default random can
     * start from the same seed each time Android restarts Mono, which picked the same sentence every time.
     */
    fun pickLineIndex(c: Context, list: List<Line>): Int {
        val key = if (list === ROASTS) "last_roast" else "last_line"
        val last = prefs(c).getInt(key, -1)
        var i = rng.nextInt(list.size)
        if (list.size > 1 && i == last) i = (i + 1 + rng.nextInt(list.size - 1)) % list.size
        prefs(c).edit().putInt(key, i).apply()
        return i
    }

    /** Same words, ignoring case, curly quotes, extra spaces and a final full stop. */
    fun sameWords(a: String, b: String): Boolean {
        fun n(s: String) = s.replace('\u2019', '\'').replace('\u2018', '\'')
            .replace(Regex("\\s+"), " ").trim().trimEnd('.', '!').lowercase(Locale.ROOT)
        return n(a) == n(b)
    }

    // ---------- Black and white ----------

    /** Android lets an app change the screen colors only with a permission granted once by adb. */
    fun canGray(c: Context): Boolean =
        c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED

    const val GRAY_CMD = "adb shell pm grant com.amit.mono android.permission.WRITE_SECURE_SETTINGS"

    private fun setGray(c: Context, on: Boolean) {
        val r = c.contentResolver
        if (on) {
            Settings.Secure.putInt(r, "accessibility_display_daltonizer", 0)
            Settings.Secure.putInt(r, "accessibility_display_daltonizer_enabled", 1)
        } else Settings.Secure.putInt(r, "accessibility_display_daltonizer_enabled", 0)
    }

    /** Black and white when the switch is on or focus hours are running. Turns off only what Mono turned on. */
    fun applyGray(c: Context) {
        if (!canGray(c)) return
        val p = prefs(c)
        val want = p.getBoolean("gray_on", false) || focusNow(c) != null
        try {
            if (want) {
                if (!p.getBoolean("gray_by_mono", false) ||
                    Settings.Secure.getInt(c.contentResolver, "accessibility_display_daltonizer_enabled", 0) != 1) {
                    setGray(c, true)
                    p.edit().putBoolean("gray_by_mono", true).apply()
                }
            } else if (p.getBoolean("gray_by_mono", false)) {
                setGray(c, false)
                p.edit().putBoolean("gray_by_mono", false).apply()
            }
        } catch (_: Exception) {}
    }

    // ---------- Focus schedule ----------

    /** Two windows of fixed hours. Minutes from midnight; days as bits, Sunday = bit 0. */
    class Window(val id: Int, val name: String, val on: Boolean, val from: Int, val to: Int, val days: Int) {
        fun covers(t: Long): Boolean {
            if (!on) return false
            val cal = Calendar.getInstance().apply { timeInMillis = t }
            val m = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
            val dow = cal.get(Calendar.DAY_OF_WEEK) - 1
            return if (from <= to) m in from until to && dayOn(dow)
            // Overnight: the part after midnight belongs to the day it started.
            else (m >= from && dayOn(dow)) || (m < to && dayOn((dow + 6) % 7))
        }
        fun dayOn(d: Int) = days and (1 shl d) != 0
        /** When this window ends, if it covers [t]. */
        fun endAfter(t: Long): Long {
            val cal = Calendar.getInstance().apply {
                timeInMillis = t
                set(Calendar.HOUR_OF_DAY, to / 60); set(Calendar.MINUTE, to % 60); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }
            if (cal.timeInMillis <= t) cal.add(Calendar.DAY_OF_YEAR, 1)
            return cal.timeInMillis
        }
    }

    private val windowDefaults = listOf(
        Window(1, "School", true, 8 * 60, 14 * 60, 0b0011111),
        Window(2, "Sleep", false, 23 * 60, 7 * 60, 0b1111111)
    )

    fun windows(c: Context): List<Window> {
        val p = prefs(c)
        return windowDefaults.map { d ->
            Window(d.id, d.name, p.getBoolean("fw${d.id}_on", d.on), p.getInt("fw${d.id}_from", d.from),
                p.getInt("fw${d.id}_to", d.to), p.getInt("fw${d.id}_days", d.days))
        }
    }

    fun saveWindow(c: Context, w: Window) {
        prefs(c).edit().putBoolean("fw${w.id}_on", w.on).putInt("fw${w.id}_from", w.from)
            .putInt("fw${w.id}_to", w.to).putInt("fw${w.id}_days", w.days).apply()
    }

    fun focusOn(c: Context) = prefs(c).getBoolean("focus_on", false)

    /** The window running now, or null. */
    fun focusNow(c: Context, t: Long = System.currentTimeMillis()): Window? =
        if (!focusOn(c)) null else windows(c).firstOrNull { it.covers(t) }

    fun hm(m: Int) = String.format(Locale.US, "%02d:%02d", m / 60, m % 60)

    // ---------- Home screen ----------

    const val MAX_HOME = 4

    fun isGame(c: Context, pkg: String): Boolean = try {
        val ai = c.packageManager.getApplicationInfo(pkg, 0)
        @Suppress("DEPRECATION")
        (Build.VERSION.SDK_INT >= 26 && ai.category == ApplicationInfo.CATEGORY_GAME) ||
            (ai.flags and ApplicationInfo.FLAG_IS_GAME) != 0
    } catch (_: Exception) { false }

    // ---------- Permissions ----------

    fun hasUsage(c: Context): Boolean {
        val ops = c.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29)
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
        else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
        return if (mode == AppOpsManager.MODE_DEFAULT)
            c.checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
        else mode == AppOpsManager.MODE_ALLOWED
    }

    fun hasListener(c: Context): Boolean =
        Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners")
            ?.contains(c.packageName + "/") == true

    fun hasPostNotif(c: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            c.checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED

    fun accessibilityOn(c: Context): Boolean =
        Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.contains(c.packageName + "/") == true
}
