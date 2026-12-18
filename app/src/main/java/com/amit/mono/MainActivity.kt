package com.amit.mono

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.AlarmClock
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

class MainActivity : Activity() {

    data class App(val label: String, val pkg: String)

    private val white = Color.WHITE
    private val gray = Color.rgb(140, 140, 140)
    private val dark = Color.rgb(60, 60, 60)
    private val maxFavs = 7

    private lateinit var prefs: SharedPreferences
    private lateinit var root: FrameLayout
    private lateinit var home: LinearLayout
    private lateinit var drawer: LinearLayout
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var favBox: LinearLayout
    private lateinit var search: EditText
    private lateinit var list: ListView
    private lateinit var adapter: BaseAdapter
    private lateinit var gestures: GestureDetector

    private var apps = listOf<App>()
    private var filtered = listOf<App>()

    private val tick = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) = updateClock()
    }
    private val pkgChange = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { loadApps(); renderFavs() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("mono", MODE_PRIVATE)
        buildUi()
        setContentView(root)
        loadApps()
        renderFavs()
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(pkgChange, f, Context.RECEIVER_EXPORTED)
        else registerReceiver(pkgChange, f)
    }

    override fun onResume() {
        super.onResume()
        registerReceiver(tick, IntentFilter(Intent.ACTION_TIME_TICK))
        updateClock()
    }

    override fun onPause() {
        super.onPause()
        try { unregisterReceiver(tick) } catch (_: Exception) {}
    }

    override fun onStop() {
        super.onStop()
        if (drawer.visibility == View.VISIBLE) showHome()
    }

    override fun onDestroy() {
        try { unregisterReceiver(pkgChange) } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        showHome()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (drawer.visibility == View.VISIBLE) showHome()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (home.visibility == View.VISIBLE) gestures.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    // ---------- UI ----------

    private val font: Typeface by lazy { resources.getFont(R.font.assistant_bold) }
    private val appFont: Typeface by lazy { resources.getFont(R.font.assistant_semibold) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun tv(text: String, size: Float, color: Int) = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        typeface = font
    }

    private fun buildUi() {
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

        root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            fitsSystemWindows = true
        }

        // Home
        home = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(32), dp(48), dp(32), dp(24))
        }
        clock = tv("", 76f, white).apply { setOnClickListener { openClock() } }
        date = tv("", 13f, gray).apply { letterSpacing = 0.25f }
        favBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val quote = tv("Do the hard work, especially when you don't feel like it.", 15f, Color.rgb(95, 95, 95)).apply {
            typeface = resources.getFont(R.font.assistant_light)
            setPadding(0, dp(28), dp(24), 0)
            setLineSpacing(0f, 1.3f)
        }
        val centered = { LinearLayout.LayoutParams(wrap, wrap).apply { gravity = Gravity.CENTER_HORIZONTAL } }
        home.addView(clock, centered())
        home.addView(date, centered())
        home.addView(quote)
        home.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        home.addView(favBox, LinearLayout.LayoutParams(match, wrap))
        home.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))

        // Drawer
        drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(32), dp(32), dp(32), 0)
            visibility = View.GONE
        }
        search = EditText(this).apply {
            hint = "search"
            setHintTextColor(dark)
            setTextColor(white)
            textSize = 24f
            background = null
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_GO
            typeface = font
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { filter(s?.toString() ?: "", autoLaunch = true) }
            })
            setOnEditorActionListener { _, _, _ -> filtered.firstOrNull()?.let { launch(it) }; true }
        }
        val line = View(this).apply { setBackgroundColor(dark) }
        list = ListView(this).apply {
            divider = null
            selector = ColorDrawable(Color.TRANSPARENT)
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        adapter = object : BaseAdapter() {
            override fun getCount() = filtered.size
            override fun getItem(p: Int) = filtered[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, cv: View?, parent: ViewGroup?): View {
                val t = (cv as? TextView) ?: tv("", 22f, white).apply { setPadding(0, dp(12), 0, dp(12)); typeface = appFont }
                val a = filtered[p]
                t.text = a.label
                t.setTextColor(if (a.pkg in favs()) white else gray)
                return t
            }
        }
        list.adapter = adapter
        list.setOnItemClickListener { _, _, p, _ -> launch(filtered[p]) }
        list.setOnItemLongClickListener { _, _, p, _ -> appMenu(filtered[p]); true }

        drawer.addView(search, LinearLayout.LayoutParams(match, wrap))
        drawer.addView(line, LinearLayout.LayoutParams(match, dp(1)).apply { bottomMargin = dp(8) })
        drawer.addView(list, LinearLayout.LayoutParams(match, 0, 1f))

        root.addView(home, FrameLayout.LayoutParams(match, match))
        root.addView(drawer, FrameLayout.LayoutParams(match, match))

        gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null) return false
                val dy = e2.y - e1.y
                if (abs(dy) < dp(80) || abs(vy) < 600) return false
                if (dy < 0) showDrawer() else expandNotifications()
                return true
            }
        })
    }

    private fun updateClock() {
        val now = Date()
        clock.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
        date.text = SimpleDateFormat("EEEE  d MMMM", Locale.ENGLISH).format(now).uppercase(Locale.ENGLISH)
    }

    private fun showDrawer() {
        search.setText("")
        filter("", autoLaunch = false)
        list.setSelection(0)
        home.visibility = View.GONE
        drawer.alpha = 0f
        drawer.visibility = View.VISIBLE
        drawer.animate().alpha(1f).setDuration(150).start()
        search.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .showSoftInput(search, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun showHome() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(search.windowToken, 0)
        drawer.visibility = View.GONE
        home.visibility = View.VISIBLE
    }

    private fun openClock() {
        val tries = listOf(
            Intent(AlarmClock.ACTION_SHOW_ALARMS),
            packageManager.getLaunchIntentForPackage("com.sec.android.app.clockpackage"),
            packageManager.getLaunchIntentForPackage("com.google.android.deskclock")
        )
        for (i in tries) {
            if (i == null) continue
            try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Exception) {}
        }
    }

    @SuppressLint("WrongConstant")
    private fun expandNotifications() {
        try {
            val sb = getSystemService("statusbar")
            Class.forName("android.app.StatusBarManager").getMethod("expandNotificationsPanel").invoke(sb)
        } catch (_: Exception) {}
    }

    // ---------- Apps ----------

    private fun loadApps() {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        apps = packageManager.queryIntentActivities(i, 0)
            .map { App(it.loadLabel(packageManager).toString(), it.activityInfo.packageName) }
            .filter { it.pkg != packageName }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
        if (::search.isInitialized) filter(search.text.toString(), autoLaunch = false)
    }

    private fun filter(q: String, autoLaunch: Boolean) {
        filtered = if (q.isBlank()) apps else apps.filter { it.label.contains(q.trim(), ignoreCase = true) }
        adapter.notifyDataSetChanged()
        if (autoLaunch && q.trim().length >= 2 && filtered.size == 1) launch(filtered[0])
    }

    private fun launch(app: App) {
        val intent = packageManager.getLaunchIntentForPackage(app.pkg) ?: return
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    // ---------- Favorites ----------

    private fun favs(): List<String> =
        prefs.getString("favs", "")!!.split("\n").filter { it.isNotBlank() }

    private fun saveFavs(l: List<String>) {
        prefs.edit().putString("favs", l.joinToString("\n")).apply()
        renderFavs()
        adapter.notifyDataSetChanged()
    }

    private fun renderFavs() {
        favBox.removeAllViews()
        val shown = favs().mapNotNull { p -> apps.find { it.pkg == p } }
        if (shown.isEmpty()) {
            favBox.addView(tv("swipe up · long-press an app to pin it", 13f, dark))
            return
        }
        for (a in shown) {
            favBox.addView(tv(a.label, 30f, white).apply {
                setPadding(0, dp(10), 0, dp(10))
                typeface = appFont
                setOnClickListener { launch(a) }
                setOnLongClickListener { appMenu(a); true }
            })
        }
    }

    private fun appMenu(app: App) {
        val f = favs()
        val isFav = app.pkg in f
        val options = mutableListOf<Pair<String, () -> Unit>>()
        if (isFav) {
            options += "Remove from home" to { saveFavs(f - app.pkg) }
            if (f.indexOf(app.pkg) > 0) options += "Move up" to {
                val m = f.toMutableList(); val i = m.indexOf(app.pkg)
                m[i] = m[i - 1]; m[i - 1] = app.pkg; saveFavs(m)
            }
        } else {
            options += "Pin to home" to {
                if (f.size >= maxFavs) Toast.makeText(this, "Max $maxFavs apps. Less is more.", Toast.LENGTH_SHORT).show()
                else saveFavs(f + app.pkg)
            }
        }
        options += "App info" to {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.pkg}")))
        }
        options += "Uninstall" to {
            startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.pkg}")))
        }
        AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(app.label)
            .setItems(options.map { it.first }.toTypedArray()) { _, w -> options[w].second() }
            .show()
    }
}
