package com.amit.mono

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Settings in five parts: a short top list (Account, Stats, Home screen,
 * Focus, Permissions), each part on its own screen with a title and a back arrow.
 */
class SettingsActivity : Activity() {

    private enum class Screen { ROOT, HOME, FOCUS, PERMS }

    private lateinit var ui: Ui
    private lateinit var prefs: SharedPreferences
    private lateinit var col: LinearLayout
    private lateinit var scroll: ScrollView
    private var screen = Screen.ROOT

    private val match = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
    private val divider = Color.rgb(36, 36, 36)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        prefs = Mono.prefs(this)
        screen = savedInstanceState?.getString("screen")?.let { runCatching { Screen.valueOf(it) }.getOrNull() } ?: Screen.ROOT
        scroll = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            fitsSystemWindows = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(28), ui.dp(26), ui.dp(28), ui.dp(48))
        }
        scroll.addView(col, FrameLayout.LayoutParams(match, wrap))
        setContentView(scroll)
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString("screen", screen.name)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onPause() {
        super.onPause()
        Sync.push(this)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    @Deprecated("Back goes up one level before leaving.")
    override fun onBackPressed() {
        if (screen != Screen.ROOT) go(Screen.ROOT, forward = false)
        else @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun go(to: Screen, forward: Boolean) {
        screen = to
        render()
        scroll.post { scroll.scrollTo(0, 0) }
        col.alpha = 0f
        col.translationX = ui.dpf(if (forward) 28f else -28f)
        col.animate().alpha(1f).translationX(0f).setDuration(200).start()
    }

    /** Rebuilds the current screen so every value shows its live state. */
    private fun render() {
        val y = scroll.scrollY
        col.removeAllViews()
        when (screen) {
            Screen.ROOT -> root()
            Screen.HOME -> home()
            Screen.FOCUS -> focus()
            Screen.PERMS -> perms()
        }
        scroll.post { scroll.scrollTo(0, y) }
    }

    // ---------- Top list ----------

    private fun root() {
        title("Settings")
        col.addView(line(), lp(top = 22))
        category(R.drawable.ic_account, "Account", Account.summary(this), false) {
            startActivity(Intent(this, AccountActivity::class.java))
        }
        category(R.drawable.ic_stats, "Stats",
            if (Mono.hasUsage(this)) "Your week, graded, and where the time went" else "Needs usage access",
            false) { startActivity(Intent(this, StatsActivity::class.java)) }
        category(R.drawable.ic_home, "Home screen", homeSummary(), false) { go(Screen.HOME, true) }
        category(R.drawable.ic_focus, "Focus", focusSummary(), false) { go(Screen.FOCUS, true) }
        val missing = permList().count { !it.granted }
        category(R.drawable.ic_shield, "Permissions",
            if (missing == 0) "All allowed" else if (missing == 1) "1 needs you" else "$missing need you",
            missing > 0) { go(Screen.PERMS, true) }
        col.addView(ui.tv("MONO 1.3", 10f, ui.dark).apply { letterSpacing = 0.25f }, lp(top = 44))
    }

    private fun homeSummary(): String {
        val parts = mutableListOf(if (prefs.getBoolean("clock_analog", false)) "Analog clock" else "Digital clock")
        if (prefs.getBoolean("temp_on", false)) {
            parts += when (prefs.getString("temp_unit", "C")) { "F" -> "Temperature °F"; "K" -> "Temperature K"; else -> "Temperature °C" }
        }
        if (prefs.getBoolean("music_on", false)) parts += "Music"
        if (prefs.getBoolean("swipe_camera", true)) parts += "Camera swipe"
        return parts.joinToString("  ·  ")
    }

    private fun focusSummary(): String {
        val goal = "Goal ${Mono.goalLabel(Mono.goalMin(this)).lowercase()}"
        val parts = mutableListOf(
            if (prefs.getBoolean("social_on", true))
                "App limits on  ·  ${Mono.cooldownLabel(Mono.cooldownMin(this)).lowercase()} cooldown"
            else "App limits off",
            goal
        )
        if (Mono.focusOn(this)) parts += "Schedule"
        if (prefs.getBoolean("gray_on", false)) parts += "Black and white"
        if (Inbox.on(this)) parts += "Quiet inbox"
        return parts.joinToString("  ·  ")
    }

    private fun category(icon: Int, name: String, summary: String, alert: Boolean, onTap: () -> Unit) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, ui.dp(18), 0, ui.dp(18))
            setOnClickListener { onTap() }
        }
        r.addView(ImageView(this).apply { setImageResource(icon) }, LinearLayout.LayoutParams(ui.dp(24), ui.dp(24)))
        val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        text.addView(ui.tv(name, 20f, ui.white, ui.semi))
        text.addView(ui.tv(summary, 13f, if (alert) ui.white else ui.gray, ui.light).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        r.addView(text, LinearLayout.LayoutParams(0, wrap, 1f).apply { leftMargin = ui.dp(18); rightMargin = ui.dp(10) })
        if (alert) r.addView(View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE) }
        }, LinearLayout.LayoutParams(ui.dp(6), ui.dp(6)).apply { rightMargin = ui.dp(10) })
        r.addView(ImageView(this).apply { setImageResource(R.drawable.ic_chevron) }, LinearLayout.LayoutParams(ui.dp(18), ui.dp(18)))
        col.addView(r, lp())
        col.addView(line(), lp())
    }

    // ---------- Home screen ----------

    private fun home() {
        title("Home screen", back = true)

        group("CLOCK", first = true)
        val analog = prefs.getBoolean("clock_analog", false)
        col.addView(ui.chipRows(listOf("DIGITAL", "ANALOG"), if (analog) 1 else 0, 3) {
            prefs.edit().putBoolean("clock_analog", it == 1).apply(); render()
        }, lp(top = 14))

        group("QUOTE")
        val q = prefs.getString("quote", Mono.DEFAULT_QUOTE) ?: ""
        col.addView(ui.tv(if (q.isBlank()) "No quote. Tap to add one." else q, 16f, if (q.isBlank()) ui.dark else ui.gray, ui.light).apply {
            setLineSpacing(0f, 1.3f)
            setPadding(0, ui.dp(10), 0, ui.dp(4))
            setOnClickListener { editQuote() }
        }, lp(top = 4))
        col.addView(ui.tv("tap to edit", 11f, ui.dark))

        group("TEMPERATURE")
        col.addView(toggleRow("Show next to the date", "temp_on", false) { on ->
            if (on && !Mono.hasLocation(this)) askLocation()
        }, lp(top = 8))
        needs(prefs.getBoolean("temp_on", false) && !Mono.hasLocation(this), "Needs location. Tap to allow.") { askLocation() }
        val units = listOf("C", "F", "K")
        val unit = units.indexOf(prefs.getString("temp_unit", "C")).coerceAtLeast(0)
        col.addView(ui.chipRows(listOf("°C", "°F", "K"), unit, 3) {
            prefs.edit().putString("temp_unit", units[it]).apply(); render()
        }, lp(top = 12))

        group("MUSIC")
        col.addView(toggleRow("Show what's playing", "music_on", false) { on ->
            if (on && !Mono.hasListener(this)) askListener()
        }, lp(top = 8))
        needs(prefs.getBoolean("music_on", false) && !Mono.hasListener(this), "Needs notification access. Tap to allow.") { askListener() }
        col.addView(ui.tv("Shows while something plays, and for 5 minutes after you pause.", 12f, ui.dim, ui.light), lp(top = 4))

        group("CAMERA")
        col.addView(toggleRow("Swipe right for camera", "swipe_camera", true) {}, lp(top = 8))
    }

    // ---------- Focus ----------

    private fun focus() {
        title("Focus", back = true)

        group("SOCIAL APPS", first = true)
        col.addView(toggleRow("Ask how long I'm staying", "social_on", true) { on ->
            if (on && !Mono.accessibilityOn(this)) askAccessibility()
        }, lp(top = 8))
        needs(prefs.getBoolean("social_on", true) && !Mono.accessibilityOn(this), "Needs Mono volume. Tap to turn it on.") { askAccessibility() }
        col.addView(ui.tv("Instagram, TikTok, X, Facebook, Snapchat, Reddit, YouTube and more. 10, 20 or 40 minutes of time actually in the app, after a 5-second pause. Then it closes. They can't go on the home screen.", 12f, ui.dim, ui.light).apply {
            setLineSpacing(0f, 1.25f)
        }, lp(top = 4))

        group("COOLDOWN AFTER")
        val cd = Mono.COOLDOWNS.indexOf(Mono.cooldownMin(this)).let { if (it < 0) 1 else it }
        col.addView(ui.chipRows(Mono.COOLDOWNS.map { Mono.cooldownLabel(it) }, cd, 3) {
            prefs.edit().putInt("cooldown_min", Mono.COOLDOWNS[it]).apply(); render()
        }, lp(top = 14))

        group("DAILY GOAL")
        val g = Mono.GOALS.indexOf(Mono.goalMin(this)).let { if (it < 0) 2 else it }
        col.addView(ui.chipRows(Mono.GOALS.map { Mono.goalLabel(it) }, g, 3) {
            prefs.edit().putInt("goal_min", Mono.GOALS[it]).apply(); render()
        }, lp(top = 14))
        col.addView(ui.tv("Screen time per day. Social apps count double.", 12f, ui.dim, ui.light), lp(top = 10))

        group("MORE TIME")
        col.addView(toggleRow("Roast mode", "roast_on", false) {}, lp(top = 8))
        col.addView(ui.tv("To get more time when it's up, you type a sentence. Roast mode picks it from the roasts.", 12f, ui.dim, ui.light).apply {
            setLineSpacing(0f, 1.25f)
        }, lp(top = 4))

        group("SCREEN")
        col.addView(toggleRow("Black and white", "gray_on", false) { on ->
            if (on && !Mono.canGray(this)) graySetup() else Mono.applyGray(this)
        }, lp(top = 8))
        needs(prefs.getBoolean("gray_on", false) && !Mono.canGray(this), "Needs a one-time setup. Tap to see how.") { graySetup() }
        col.addView(ui.tv("Color is a big part of what makes apps hard to put down.", 12f, ui.dim, ui.light), lp(top = 4))

        group("FOCUS SCHEDULE  ·  PREMIUM")
        col.addView(toggleRow("Lock social apps on a schedule", "focus_on", false) { on ->
            if (on && !Mono.accessibilityOn(this)) askAccessibility()
            Mono.applyGray(this)
        }, lp(top = 8))
        needs(Mono.focusOn(this) && !Mono.accessibilityOn(this), "Needs Mono volume. Tap to turn it on.") { askAccessibility() }
        needs(Mono.focusOn(this) && !Mono.canGray(this), "Black and white needs a one-time setup. Tap to see how.") { graySetup() }
        col.addView(ui.tv("During these hours social apps don't open at all and the screen goes black and white.", 12f, ui.dim, ui.light).apply {
            setLineSpacing(0f, 1.25f)
        }, lp(top = 4))
        if (Mono.focusOn(this)) for (w in Mono.windows(this)) windowRow(w)

        group("NOTIFICATIONS")
        col.addView(toggleRow("Quiet inbox", "inbox_on", false) { on ->
            if (on && !Mono.hasListener(this)) askListener()
        }, lp(top = 8))
        needs(Inbox.on(this) && !Mono.hasListener(this), "Needs notification access. Tap to allow.") { askListener() }
        col.addView(ui.tv("Messages, games, email and Google notifications leave the shade and wait in Mono. Swipe down on home to see them. Calls, alarms and sign-in codes still come through.", 12f, ui.dim, ui.light).apply {
            setLineSpacing(0f, 1.25f)
        }, lp(top = 4))
        if (Inbox.on(this)) col.addView(ui.tv("Silence their sounds", 15f, ui.white, ui.semi).apply {
            setPadding(0, ui.dp(12), 0, ui.dp(4))
            setOnClickListener { silenceList() }
        }, lp(top = 4))
    }

    // ---------- Focus schedule ----------

    private val dayNames = listOf("S", "M", "T", "W", "T", "F", "S")

    private fun daysText(d: Int): String = when (d) {
        0b1111111 -> "Every day"
        0 -> "No days"
        else -> (0 until 7).filter { d and (1 shl it) != 0 }
            .joinToString(" ") { listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")[it] }
    }

    private fun windowRow(w: Mono.Window) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, ui.dp(12), 0, ui.dp(6))
        }
        val text = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setOnClickListener { editWindow(w) }
        }
        text.addView(ui.tv("${w.name}  ${Mono.hm(w.from)}–${Mono.hm(w.to)}", 17f, if (w.on) ui.white else ui.gray, ui.semi))
        text.addView(ui.tv("${daysText(w.days)}  ·  tap to change", 12f, ui.dim, ui.light))
        r.addView(text, LinearLayout.LayoutParams(0, wrap, 1f))
        r.addView(MonoSwitch(this).apply {
            checked = w.on
            onChange = { on ->
                Mono.saveWindow(this@SettingsActivity, Mono.Window(w.id, w.name, on, w.from, w.to, w.days))
                Mono.applyGray(this@SettingsActivity)
                col.postDelayed({ render() }, 180)
            }
        })
        col.addView(r, lp())
    }

    private fun editWindow(w: Mono.Window) {
        var from = w.from
        var to = w.to
        var days = w.days
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun stepper(label: String, get: () -> Int, set: (Int) -> Unit): View {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, ui.dp(8), 0, ui.dp(8))
            }
            val value = ui.tv(Mono.hm(get()), 26f, ui.white)
            row.addView(ui.tv(label, 15f, ui.gray, ui.semi), LinearLayout.LayoutParams(ui.dp(64), wrap))
            row.addView(ui.chip("−", false) { set((get() + 1440 - 30) % 1440); value.text = Mono.hm(get()) })
            row.addView(value, LinearLayout.LayoutParams(0, wrap, 1f).apply { leftMargin = ui.dp(14) }.also { value.gravity = Gravity.CENTER })
            row.addView(ui.chip("+", false) { set((get() + 30) % 1440); value.text = Mono.hm(get()) })
            return row
        }
        body.addView(stepper("From", { from }, { from = it }))
        body.addView(stepper("To", { to }, { to = it }))
        val dayRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun drawDays() {
            dayRow.removeAllViews()
            for (i in 0 until 7) {
                val on = days and (1 shl i) != 0
                dayRow.addView(ui.chip(dayNames[i], on) { days = days xor (1 shl i); drawDays() }.apply {
                    setPadding(0, ui.dp(9), 0, ui.dp(9))
                }, LinearLayout.LayoutParams(0, wrap, 1f).apply { if (i > 0) leftMargin = ui.dp(5) })
            }
        }
        drawDays()
        body.addView(dayRow, LinearLayout.LayoutParams(match, wrap).apply { topMargin = ui.dp(14) })
        MonoSheet(this).title(w.name, "Focus schedule").view(body)
            .primary("Save") {
                Mono.saveWindow(this, Mono.Window(w.id, w.name, true, from, to, days))
                Mono.applyGray(this)
                render()
            }
            .quiet("Cancel" to {}).show()
    }

    // ---------- Black and white ----------

    private fun graySetup() {
        val cmd = ui.tv(Mono.GRAY_CMD, 13f, ui.white, ui.semi).apply {
            setPadding(ui.dp(14), ui.dp(12), ui.dp(14), ui.dp(12))
            setTextIsSelectable(true)
            background = GradientDrawable().apply {
                cornerRadius = ui.dpf(14f)
                setColor(Color.rgb(16, 16, 16))
                setStroke(ui.dp(1), Color.rgb(42, 42, 42))
            }
        }
        MonoSheet(this).title("One-time setup", "Black and white")
            .text("Android lets an app turn the screen black and white only after you allow it once from a computer. " +
                "Turn on USB debugging, plug the phone into your PC and run:")
            .view(cmd, 14)
            .hint("After that Mono can switch it on and off by itself, including during focus hours.")
            .primary("Copy the command") {
                (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("adb", Mono.GRAY_CMD))
                Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
            }
            .quiet(
                "Use Samsung's" to { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                "Not now" to {}
            ).show()
    }

    // ---------- Quiet inbox ----------

    private fun silenceList() {
        val installed = (Inbox.KNOWN.filter { pkgInstalled(it) } +
            packageManager.getInstalledApplications(0).map { it.packageName }.filter { Mono.isGame(this, it) })
            .distinct()
        val sheet = MonoSheet(this).title("Silence their sounds", "Quiet inbox")
            .text("Android plays a notification's sound before Mono can take it. Set each app to Silent once and the inbox is fully quiet.")
        for (p in installed.take(12)) {
            sheet.item(appName(p)) {
                open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, p))
            }
        }
        sheet.quiet("Done" to {}).show()
    }

    private fun pkgInstalled(p: String) = try { packageManager.getApplicationInfo(p, 0); true } catch (_: Exception) { false }

    private fun appName(p: String) = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(p, 0)).toString()
    } catch (_: Exception) { p }

    // ---------- Permissions ----------

    private class Perm(val name: String, val why: String, val granted: Boolean, val ask: () -> Unit)

    private fun permList() = listOfNotNull(
        Perm("Mono volume", "Volume panel and app limits", Mono.accessibilityOn(this)) { askAccessibility() },
        Perm("Usage access", "For Stats", Mono.hasUsage(this)) { askUsage() },
        Perm("Notification access", "For the music panel and the quiet inbox", Mono.hasListener(this)) { askListener() },
        Perm("Location", "For the temperature", Mono.hasLocation(this)) { askLocation() },
        if (Build.VERSION.SDK_INT >= 33) Perm("Notifications", "For \"time's up\"", Mono.hasPostNotif(this)) { askPostNotif() } else null,
        if (prefs.getBoolean("gray_on", false) || Mono.focusOn(this))
            Perm("Black and white", "Screen colors, set up once from a computer", Mono.canGray(this)) { graySetup() } else null
    )

    private fun perms() {
        title("Permissions", back = true)
        col.addView(ui.tv("Each one is used for one thing only.", 13f, ui.dim, ui.light), lp(top = 6))
        col.addView(line(), lp(top = 18))
        for (p in permList()) {
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, ui.dp(16), 0, ui.dp(16))
            }
            val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            text.addView(ui.tv(p.name, 17f, ui.white, ui.semi))
            text.addView(ui.tv(p.why, 12f, ui.dim, ui.light))
            r.addView(text, LinearLayout.LayoutParams(0, wrap, 1f))
            if (p.granted) {
                r.addView(ui.tv("ON", 11f, ui.gray).apply { letterSpacing = 0.2f })
            } else {
                r.addView(ui.chip("ALLOW", false) { p.ask() })
                r.setOnClickListener { p.ask() }
            }
            col.addView(r, lp())
            col.addView(line(), lp())
        }
    }

    // ---------- Building blocks ----------

    private fun lp(top: Int = 0) = LinearLayout.LayoutParams(match, wrap).apply { topMargin = ui.dp(top) }

    /** A thin divider; its height is set by the caller's params (1px). */
    private fun line() = View(this).apply { setBackgroundColor(divider); minimumHeight = 1 }

    /** Screen title, with a back arrow on the inner screens. */
    private fun title(text: String, back: Boolean = false) {
        if (back) {
            val arrow = ImageView(this).apply {
                setImageResource(R.drawable.ic_back)
                setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10))
                setOnClickListener { go(Screen.ROOT, forward = false) }
            }
            col.addView(arrow, LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)).apply { leftMargin = -ui.dp(12) })
        } else {
            col.addView(View(this), LinearLayout.LayoutParams(1, ui.dp(44)))
        }
        col.addView(ui.tv(text, 34f, ui.white), lp(top = 6))
    }

    /** A gray section name under a thin line. */
    private fun group(name: String, first: Boolean = false) {
        col.addView(View(this).apply { setBackgroundColor(divider) },
            LinearLayout.LayoutParams(match, 1).apply { topMargin = ui.dp(if (first) 22 else 28) })
        col.addView(ui.header(name), lp(top = 22))
    }

    /** A white "tap to allow" line under a switch whose permission is missing. */
    private fun needs(show: Boolean, text: String, ask: () -> Unit) {
        if (!show) return
        col.addView(ui.tv(text, 13f, ui.white, ui.semi).apply {
            setPadding(0, ui.dp(2), 0, ui.dp(6))
            setOnClickListener { ask() }
        }, lp())
    }

    private fun toggleRow(label: String, key: String, def: Boolean, after: (Boolean) -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, ui.dp(6), 0, ui.dp(6))
        val sw = MonoSwitch(this@SettingsActivity).apply {
            checked = prefs.getBoolean(key, def)
            onChange = { on -> prefs.edit().putBoolean(key, on).apply(); after(on); col.postDelayed({ render() }, 180) }
        }
        addView(ui.tv(label, 17f, ui.white, ui.semi), LinearLayout.LayoutParams(0, wrap, 1f))
        addView(sw)
        setOnClickListener { sw.toggle() }
    }

    // ---------- Quote ----------

    private fun editQuote() {
        val input = EditText(this).apply {
            setText(prefs.getString("quote", Mono.DEFAULT_QUOTE))
            setSelection(text.length)
            setTextColor(Color.WHITE)
            setHintTextColor(ui.dark)
            hint = "Write something short"
            textSize = 17f
            typeface = ui.light
            setLineSpacing(0f, 1.25f)
            setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14))
            background = GradientDrawable().apply { cornerRadius = ui.dpf(16f); setStroke(ui.dp(1), ui.line) }
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 5
        }
        MonoSheet(this).title("Quote", "Home screen").view(input)
            .primary("Save") { prefs.edit().putString("quote", input.text.toString().trim()).apply(); render() }
            .quiet(
                "Default" to { prefs.edit().putString("quote", Mono.DEFAULT_QUOTE).apply(); render() },
                "Cancel" to {}
            ).show()
        input.postDelayed({
            input.requestFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(input, 0)
        }, 320)
    }

    // ---------- Permission requests, each with a short explanation first ----------

    private fun open(vararg intents: Intent) {
        for (i in intents) {
            try { startActivity(i); return } catch (_: Exception) {}
        }
    }

    private fun askLocation() = MonoSheet.ask(this, "Temperature", "Allow location",
        "Only your rough location, once every 30 minutes, to get the outdoor temperature."
    ) { requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), 1) }

    private fun askListener() = MonoSheet.ask(this, "Music and inbox", "Allow notification access",
        "Android shows what's playing only to apps with this access, and the quiet inbox needs it to move notifications into Mono. Nothing leaves your phone.",
        "On the next screen turn on Mono. If it says restricted: App info › ⋮ › Allow restricted settings."
    ) {
        val comp = ComponentName(this, MediaListener::class.java).flattenToString()
        val detail = if (Build.VERSION.SDK_INT >= 30)
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, comp)
        else null
        open(*listOfNotNull(detail, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)).toTypedArray())
    }

    private fun askUsage() = MonoSheet.ask(this, "Stats", "Allow usage access",
        "Stats needs to know how long each app was open. It stays on your phone.",
        "On the next screen find Mono and turn it on."
    ) {
        open(
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName")),
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
        )
    }

    private fun askAccessibility() = MonoSheet.ask(this, "Volume and focus", "Turn on Mono volume",
        "It runs the volume panel and the social app timer. It checks which app is open, including floating video windows, never what's in it.",
        "Installed apps › Mono volume. If it's greyed out: App info › ⋮ › Allow restricted settings."
    ) { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }

    private fun askPostNotif() = MonoSheet.ask(this, "Focus", "Allow notifications",
        "One notification when your time on a social app is up. Nothing else."
    ) {
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 2)
    }
}
