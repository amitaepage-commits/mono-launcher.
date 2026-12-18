package com.amit.mono

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class SettingsActivity : Activity() {

    private lateinit var ui: Ui
    private lateinit var prefs: SharedPreferences
    private lateinit var col: LinearLayout
    private var scrollY = 0
    private lateinit var scroll: ScrollView

    private val match = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        prefs = Mono.prefs(this)
        scroll = ScrollView(this).apply {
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
        render()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    /** Rebuilds the screen so every toggle and permission shows its current state. */
    private fun render() {
        scrollY = scroll.scrollY
        col.removeAllViews()
        col.addView(ui.tv("Settings", 34f, ui.white))

        // Stats
        col.addView(row("Stats", "›") { startActivity(Intent(this, StatsActivity::class.java)) }, lp(top = 22))

        // Clock
        section("CLOCK")
        val analog = prefs.getBoolean("clock_analog", false)
        col.addView(ui.chipRows(listOf("DIGITAL", "ANALOG"), if (analog) 1 else 0, 3) {
            prefs.edit().putBoolean("clock_analog", it == 1).apply(); render()
        }, lp(top = 12))

        // Quote
        section("QUOTE")
        val q = prefs.getString("quote", Mono.DEFAULT_QUOTE) ?: ""
        col.addView(ui.tv(if (q.isBlank()) "No quote. Tap to add one." else q, 16f, if (q.isBlank()) ui.dark else ui.gray, ui.light).apply {
            setLineSpacing(0f, 1.3f)
            setPadding(0, ui.dp(10), 0, ui.dp(4))
            setOnClickListener { editQuote() }
        }, lp(top = 4))
        col.addView(ui.tv("tap to edit", 11f, ui.dark))

        // Temperature
        section("TEMPERATURE")
        col.addView(toggleRow("Show next to the date", "temp_on", false) { on ->
            if (on && !Mono.hasLocation(this)) askLocation()
        }, lp(top = 8))
        val units = listOf("C", "F", "K")
        val unit = units.indexOf(prefs.getString("temp_unit", "C")).coerceAtLeast(0)
        col.addView(ui.chipRows(listOf("°C", "°F", "K"), unit, 3) {
            prefs.edit().putString("temp_unit", units[it]).apply(); render()
        }, lp(top = 12))

        // Music
        section("MUSIC")
        col.addView(toggleRow("Show what's playing", "music_on", false) { on ->
            if (on && !Mono.hasListener(this)) askListener()
        }, lp(top = 8))

        // Camera
        section("CAMERA")
        col.addView(toggleRow("Swipe right for camera", "swipe_camera", true) {}, lp(top = 8))

        // Social apps
        section("SOCIAL APPS")
        col.addView(toggleRow("Ask how long I'm staying", "social_on", true) { on ->
            if (on && !Mono.accessibilityOn(this)) askAccessibility()
        }, lp(top = 8))
        col.addView(ui.tv("Instagram, TikTok, X, Facebook, Snapchat, Reddit, YouTube and more. 10, 20 or 40 minutes, then the app closes.", 12f, ui.dim, ui.light).apply {
            setLineSpacing(0f, 1.25f)
        }, lp(top = 4))
        col.addView(ui.tv("COOLDOWN AFTER", 10f, ui.dim).apply { letterSpacing = 0.2f }, lp(top = 16))
        val cd = Mono.COOLDOWNS.indexOf(Mono.cooldownMin(this)).let { if (it < 0) 1 else it }
        col.addView(ui.chipRows(Mono.COOLDOWNS.map { Mono.cooldownLabel(it) }, cd, 3) {
            prefs.edit().putInt("cooldown_min", Mono.COOLDOWNS[it]).apply(); render()
        }, lp(top = 10))

        // Daily goal
        section("DAILY GOAL")
        val g = Mono.GOALS.indexOf(Mono.goalMin(this)).let { if (it < 0) 2 else it }
        col.addView(ui.chipRows(Mono.GOALS.map { Mono.goalLabel(it) }, g, 3) {
            prefs.edit().putInt("goal_min", Mono.GOALS[it]).apply(); render()
        }, lp(top = 12))
        col.addView(ui.tv("Screen time per day. Social apps count double.", 12f, ui.dim, ui.light), lp(top = 8))

        // Permissions
        section("PERMISSIONS")
        perm("Mono volume", "Accessibility", Mono.accessibilityOn(this)) { askAccessibility() }
        perm("Usage access", "For Stats", Mono.hasUsage(this)) { askUsage() }
        perm("Notification access", "For the music panel", Mono.hasListener(this)) { askListener() }
        perm("Location", "For the temperature", Mono.hasLocation(this)) { askLocation() }
        if (Build.VERSION.SDK_INT >= 33) perm("Notifications", "For \"time's up\"", Mono.hasPostNotif(this)) { askPostNotif() }

        col.addView(ui.tv("MONO 1.2", 10f, ui.dark).apply { letterSpacing = 0.25f }, lp(top = 40))
        scroll.post { scroll.scrollTo(0, scrollY) }
    }

    // ---------- Building blocks ----------

    private fun lp(top: Int = 0) = LinearLayout.LayoutParams(match, wrap).apply { topMargin = ui.dp(top) }

    private fun section(title: String) = col.addView(ui.header(title), lp(top = 36))

    private fun row(label: String, right: String, onTap: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, ui.dp(10), 0, ui.dp(10))
        addView(ui.tv(label, 22f, ui.white, ui.semi), LinearLayout.LayoutParams(0, wrap, 1f))
        addView(ui.tv(right, 26f, ui.gray, ui.light))
        setOnClickListener { onTap() }
    }

    private fun toggleRow(label: String, key: String, def: Boolean, after: (Boolean) -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, ui.dp(6), 0, ui.dp(6))
        val sw = MonoSwitch(this@SettingsActivity).apply {
            checked = prefs.getBoolean(key, def)
            onChange = { on -> prefs.edit().putBoolean(key, on).apply(); after(on) }
        }
        addView(ui.tv(label, 17f, ui.white, ui.semi), LinearLayout.LayoutParams(0, wrap, 1f))
        addView(sw)
        setOnClickListener { sw.toggle() }
    }

    private fun perm(name: String, why: String, granted: Boolean, ask: () -> Unit) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, ui.dp(10), 0, ui.dp(10))
        }
        val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        text.addView(ui.tv(name, 16f, ui.white, ui.semi))
        text.addView(ui.tv(why, 12f, ui.dim, ui.light))
        r.addView(text, LinearLayout.LayoutParams(0, wrap, 1f))
        if (granted) {
            r.addView(ui.tv("ON", 11f, ui.gray).apply { letterSpacing = 0.2f })
        } else {
            r.addView(ui.chip("ALLOW", false) { ask() })
            r.setOnClickListener { ask() }
        }
        col.addView(r, lp(top = 4))
    }

    // ---------- Quote ----------

    private fun editQuote() {
        val input = EditText(this).apply {
            setText(prefs.getString("quote", Mono.DEFAULT_QUOTE))
            setSelection(text.length)
            setTextColor(Color.WHITE)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 5
        }
        val box = FrameLayout(this).apply {
            setPadding(ui.dp(22), ui.dp(8), ui.dp(22), 0)
            addView(input)
        }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Quote")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                prefs.edit().putString("quote", input.text.toString().trim()).apply(); render()
            }
            .setNeutralButton("Default") { _, _ ->
                prefs.edit().putString("quote", Mono.DEFAULT_QUOTE).apply(); render()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    // ---------- Permission requests, each with a short explanation first ----------

    private fun explain(title: String, msg: String, go: () -> Unit) {
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(title)
            .setMessage(msg)
            .setPositiveButton("Continue") { _, _ -> go() }
            .setNegativeButton("Not now", null)
            .show()
    }

    private fun open(vararg intents: Intent) {
        for (i in intents) {
            try { startActivity(i); return } catch (_: Exception) {}
        }
    }

    private fun askLocation() = explain(
        "Location for the temperature",
        "Mono uses only your approximate location (city level) to get the outdoor temperature from Open-Meteo every 30 minutes. Nothing else is sent."
    ) { requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), 1) }

    private fun askListener() = explain(
        "Notification access for music",
        "Android shows what's playing only to apps with notification access. Mono uses it just to show the song and the play buttons on the home screen. It doesn't read your messages.\n\nOn the next screen, turn on Mono. If Android says the setting is restricted, open Mono's App info, tap ⋮ and choose \"Allow restricted settings\", then try again."
    ) {
        val comp = ComponentName(this, MediaListener::class.java).flattenToString()
        val detail = if (Build.VERSION.SDK_INT >= 30)
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, comp)
        else null
        open(*listOfNotNull(detail, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)).toTypedArray())
    }

    private fun askUsage() = explain(
        "Usage access for Stats",
        "Stats needs to know how long each app was open. Android calls this Usage access. The numbers stay on your phone.\n\nOn the next screen, find Mono and turn it on."
    ) {
        open(
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.parse("package:$packageName")),
            Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
        )
    }

    private fun askAccessibility() = explain(
        "Turn on Mono volume",
        "Mono volume is an accessibility service. It shows the volume panel, and it's how Mono sees that a social app opened, so it can ask how long you're staying and close it when time is up. It doesn't read what's on your screen.\n\nOn the next screen, open Installed apps (or Downloaded apps), choose Mono volume and turn it on. If it's greyed out, open Mono's App info, tap ⋮ and choose \"Allow restricted settings\"."
    ) { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }

    private fun askPostNotif() = explain(
        "Notifications",
        "Mono sends one notification when your time on a social app is up, 5 minutes before it closes."
    ) {
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 2)
    }
}
