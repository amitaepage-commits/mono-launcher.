package com.amit.mono

import android.annotation.SuppressLint
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.MediaStore
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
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
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class MainActivity : Activity() {

    data class App(val label: String, val pkg: String)

    private val white = Color.WHITE
    private val gray = Color.rgb(140, 140, 140)
    private val dark = Color.rgb(60, 60, 60)
    private val maxFavs = Mono.MAX_HOME

    private lateinit var prefs: SharedPreferences
    private lateinit var root: FrameLayout
    private lateinit var home: FrameLayout
    private lateinit var drawer: LinearLayout
    private lateinit var clock: TextView
    private lateinit var analog: AnalogClock
    private lateinit var date: TextView
    private lateinit var todayTv: TextView
    private lateinit var quote: TextView
    private lateinit var favBox: LinearLayout
    private lateinit var search: EditText
    private lateinit var list: ListView
    private lateinit var adapter: BaseAdapter
    private lateinit var gestures: GestureDetector

    private var apps = listOf<App>()
    private var filtered = listOf<App>()
    private val handler = Handler(Looper.getMainLooper())
    private var resumed = false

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
        resumed = true
        todayAt = 0L
        registerReceiver(tick, IntentFilter(Intent.ACTION_TIME_TICK))
        if (Sync.takeNew(this)) renderFavs()
        applySettings()
        updateClock()
        refreshWeather()
        handler.postDelayed(weatherLoop, 5 * 60_000L)
        startMusic()
        Mono.applyGray(this)
        Inbox.listen(this, inboxChanged)
        renderInbox()
        if (!askInboxOnce()) askNotificationsOnce()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        try { unregisterReceiver(tick) } catch (_: Exception) {}
        handler.removeCallbacks(weatherLoop)
        stopMusic()
        Inbox.unlisten(this, inboxChanged)
        Sync.push(this)
    }

    override fun onStop() {
        super.onStop()
        if (drawer.visibility == View.VISIBLE || inbox.visibility == View.VISIBLE) showHome()
    }

    override fun onDestroy() {
        try { unregisterReceiver(pkgChange) } catch (_: Exception) {}
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        showHome()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (inbox.visibility == View.VISIBLE) closeInbox()
        else if (drawer.visibility == View.VISIBLE) showHome()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (home.visibility == View.VISIBLE && inbox.visibility != View.VISIBLE) gestures.onTouchEvent(ev)
        else if (inbox.visibility == View.VISIBLE) inboxGestures.onTouchEvent(ev)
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
        home = FrameLayout(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(32), dp(48), dp(32), dp(24))
        }
        clock = tv("", 76f, white).apply { setOnClickListener { openClock() } }
        analog = AnalogClock(this).apply {
            visibility = View.GONE
            setOnClickListener { openClock() }
        }
        date = tv("", 13f, gray).apply {
            letterSpacing = 0.25f
            setOnClickListener { openCalendar() }
        }
        todayTv = tv("", 12f, gray).apply {
            typeface = appFont
            letterSpacing = 0.08f
            visibility = View.GONE
            setOnClickListener { startActivity(Intent(this@MainActivity, StatsActivity::class.java)) }
        }
        favBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        quote = tv("", 15f, Color.rgb(95, 95, 95)).apply {
            typeface = resources.getFont(R.font.assistant_light)
            setPadding(0, dp(28), dp(24), 0)
            setLineSpacing(0f, 1.3f)
        }
        buildMusic()
        val centered = { LinearLayout.LayoutParams(wrap, wrap).apply { gravity = Gravity.CENTER_HORIZONTAL } }
        col.addView(clock, centered())
        col.addView(analog, LinearLayout.LayoutParams(dp(150), dp(150)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            bottomMargin = dp(14)
        })
        col.addView(todayTv, centered().apply { bottomMargin = dp(10) })
        col.addView(date, centered())
        col.addView(quote)
        col.addView(music, LinearLayout.LayoutParams(match, wrap).apply { topMargin = dp(28) })
        col.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        col.addView(favBox, LinearLayout.LayoutParams(match, wrap))
        col.addView(View(this), LinearLayout.LayoutParams(1, 0, 1f))
        home.addView(col, FrameLayout.LayoutParams(match, match))

        val gear = GearIcon(this).apply {
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
        home.addView(gear, FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END).apply {
            topMargin = dp(8); rightMargin = dp(14)
        })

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
                override fun afterTextChanged(s: Editable?) { filter(s?.toString() ?: "") }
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

        buildInbox()
        root.addView(home, FrameLayout.LayoutParams(match, match))
        root.addView(drawer, FrameLayout.LayoutParams(match, match))
        root.addView(inbox, FrameLayout.LayoutParams(match, match))

        gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null) return false
                val dx = e2.x - e1.x
                val dy = e2.y - e1.y
                if (abs(dx) > abs(dy)) {
                    if (abs(dx) < dp(80) || abs(vx) < 600) return false
                    if (dx > 0) { if (prefs.getBoolean("swipe_camera", true)) openCamera() }
                    else startActivity(Intent(this@MainActivity, StatsActivity::class.java))
                    return true
                }
                if (abs(dy) < dp(80) || abs(vy) < 600) return false
                if (dy < 0) showDrawer()
                else if (Inbox.on(this@MainActivity) && Mono.hasListener(this@MainActivity)) openInbox()
                else expandNotifications()
                return true
            }
        })
    }

    private fun applySettings() {
        val analogOn = prefs.getBoolean("clock_analog", false)
        clock.visibility = if (analogOn) View.GONE else View.VISIBLE
        analog.visibility = if (analogOn) View.VISIBLE else View.GONE
        val q = prefs.getString("quote", Mono.DEFAULT_QUOTE) ?: ""
        quote.text = q
        quote.visibility = if (q.isBlank()) View.GONE else View.VISIBLE
    }

    private var todayAt = 0L

    /** Screen time today under the clock; it changes color once the daily goal is passed. */
    private fun refreshToday(force: Boolean = true) {
        if (!Mono.hasUsage(this)) { todayTv.visibility = View.GONE; return }
        if (!force && SystemClock.elapsedRealtime() - todayAt < 5 * 60_000L) return
        todayAt = SystemClock.elapsedRealtime()
        Thread {
            val d = StatsActivity.today(this)
            runOnUiThread {
                val over = d.weighted > Mono.goalMin(this) * 60_000L
                todayTv.text = "${Mono.dur(d.total)} today"
                todayTv.setTextColor(if (over) Color.rgb(235, 80, 80) else gray)
                todayTv.visibility = View.VISIBLE
            }
        }.start()
    }

    private fun updateClock() {
        if (::todayTv.isInitialized && resumed) refreshToday(force = false)
        val now = Date()
        clock.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(now)
        analog.time = now.time
        val d = SimpleDateFormat("EEEE  d MMMM", Locale.ENGLISH).format(now).uppercase(Locale.ENGLISH)
        val t = tempText()
        date.text = if (t != null) "$d  ·  $t" else d
    }

    private fun showDrawer() {
        search.setText("")
        filter("")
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
        inbox.visibility = View.GONE
        home.visibility = View.VISIBLE
    }

    private fun openCalendar() {
        val at = ContentUris.withAppendedId(CalendarContract.CONTENT_URI.buildUpon().appendPath("time").build(), System.currentTimeMillis())
        val tries = listOf(
            Intent(Intent.ACTION_VIEW).setData(at),
            packageManager.getLaunchIntentForPackage("com.samsung.android.calendar"),
            packageManager.getLaunchIntentForPackage("com.google.android.calendar"),
            Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR)
        )
        for (i in tries) {
            if (i == null) continue
            try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Exception) {}
        }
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

    private fun openCamera() {
        val tries = listOf(
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
            packageManager.getLaunchIntentForPackage("com.sec.android.app.camera"),
            packageManager.getLaunchIntentForPackage("com.google.android.GoogleCamera")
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

    /** One-time ask on Android 13+, so the "time's up" notification can show. */
    private fun askNotificationsOnce() {
        if (Build.VERSION.SDK_INT < 33 || Mono.hasPostNotif(this)) return
        if (!prefs.getBoolean("social_on", true) || prefs.getBoolean("asked_notif", false)) return
        prefs.edit().putBoolean("asked_notif", true).apply()
        MonoSheet.ask(this, "Focus", "Allow notifications",
            "One notification when your time on a social app is up, 5 minutes before it closes. Nothing else."
        ) { requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 3) }
    }

    // ---------- Temperature ----------

    private var weatherBusy = false
    private val weatherLoop = object : Runnable {
        override fun run() {
            refreshWeather()
            if (resumed) handler.postDelayed(this, 5 * 60_000L)
        }
    }

    private fun tempText(): String? {
        if (!prefs.getBoolean("temp_on", false) || !Mono.hasLocation(this)) return null
        val at = prefs.getLong("temp_at", 0)
        if (at == 0L || System.currentTimeMillis() - at > 60 * 60_000L) return null
        val c = prefs.getFloat("temp_c", 0f)
        return when (prefs.getString("temp_unit", "C")) {
            "F" -> "${(c * 9f / 5f + 32f).roundToInt()}°F"
            "K" -> "${(c + 273.15f).roundToInt()} K"
            else -> "${c.roundToInt()}°"
        }
    }

    /** Gets the temperature from Open-Meteo at most every 15 minutes (how often it updates). */
    private fun refreshWeather() {
        if (!prefs.getBoolean("temp_on", false) || !Mono.hasLocation(this)) return
        if (System.currentTimeMillis() - prefs.getLong("temp_at", 0) < 15 * 60_000L) return
        if (weatherBusy) return
        weatherBusy = true
        approxLocation { loc ->
            if (loc == null) { weatherBusy = false; return@approxLocation }
            Thread {
                val t = fetchTemp(loc.latitude, loc.longitude)
                runOnUiThread {
                    weatherBusy = false
                    if (t != null) {
                        prefs.edit().putFloat("temp_c", t).putLong("temp_at", System.currentTimeMillis()).apply()
                        updateClock()
                    }
                }
            }.start()
        }
    }

    @SuppressLint("MissingPermission")
    private fun approxLocation(cb: (Location?) -> Unit) {
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = mutableListOf(LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER, LocationManager.GPS_PROVIDER)
        if (Build.VERSION.SDK_INT >= 31) providers.add(0, LocationManager.FUSED_PROVIDER)
        val last = providers.mapNotNull { try { lm.getLastKnownLocation(it) } catch (_: Exception) { null } }
            .maxByOrNull { it.time }
        // A stale fix (another city, hours ago) was why the number could be off: only use a fresh one.
        if (last != null && System.currentTimeMillis() - last.time < 20 * 60_000L) { cb(last); return }
        val live = providers.filter { it != LocationManager.PASSIVE_PROVIDER }
            .firstOrNull { try { lm.isProviderEnabled(it) } catch (_: Exception) { false } }
        if (live == null) { cb(last?.takeIf { System.currentTimeMillis() - it.time < 3 * 3600_000L }); return }
        var done = false
        val usable = last?.takeIf { System.currentTimeMillis() - it.time < 3 * 3600_000L }
        val finish = { l: Location? -> if (!done) { done = true; cb(l ?: usable) } }
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                lm.getCurrentLocation(live, null, mainExecutor) { l -> finish(l) }
            } else {
                @Suppress("DEPRECATION")
                lm.requestSingleUpdate(live, object : LocationListener {
                    override fun onLocationChanged(l: Location) { finish(l) }
                    @Deprecated("Deprecated in Java")
                    override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
                    override fun onProviderEnabled(p: String) {}
                    override fun onProviderDisabled(p: String) { finish(null) }
                }, Looper.getMainLooper())
            }
            handler.postDelayed({ finish(null) }, 20_000L)
        } catch (_: Exception) { finish(null) }
    }

    private fun fetchTemp(lat: Double, lon: Double): Float? = try {
        val url = URL(String.format(Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f&current=temperature_2m&timezone=auto", lat, lon))
        val c = url.openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 10_000
        val body = c.inputStream.bufferedReader().use { it.readText() }
        c.disconnect()
        JSONObject(body).getJSONObject("current").getDouble("temperature_2m").toFloat()
    } catch (_: Exception) { null }

    // ---------- Music ----------

    private lateinit var music: LinearLayout
    private lateinit var mSource: TextView
    private lateinit var mTitle: TextView
    private lateinit var mArtist: TextView
    private lateinit var mProgress: ThinLine
    private lateinit var mPlay: Glyph
    private var msm: MediaSessionManager? = null
    private var controller: MediaController? = null
    private var lastPlaying = 0L

    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { l -> pick(l) }
    private val ctrlCb = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = renderMusic()
        override fun onMetadataChanged(metadata: MediaMetadata?) = renderMusic()
        override fun onSessionDestroyed() { setController(null); refreshSessions() }
    }
    private val progressLoop = object : Runnable {
        override fun run() {
            updateProgress()
            handler.postDelayed(this, 500)
        }
    }
    private val musicRecheck = Runnable { renderMusic() }

    private fun buildMusic() {
        music = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        mSource = tv("", 10f, Color.rgb(95, 95, 95)).apply { letterSpacing = 0.25f }
        mTitle = tv("", 18f, white).apply {
            typeface = appFont
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        mArtist = tv("", 13f, gray).apply {
            typeface = appFont
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        mProgress = ThinLine(this)
        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val prev = Glyph(this, Glyph.PREV).apply { setOnClickListener { controller?.transportControls?.skipToPrevious() } }
        mPlay = Glyph(this, Glyph.PAUSE).apply {
            setOnClickListener {
                val c = controller ?: return@setOnClickListener
                if (isPlaying(c)) c.transportControls.pause() else c.transportControls.play()
            }
        }
        val next = Glyph(this, Glyph.NEXT).apply { setOnClickListener { controller?.transportControls?.skipToNext() } }
        controls.addView(prev, LinearLayout.LayoutParams(dp(40), dp(40)))
        controls.addView(mPlay, LinearLayout.LayoutParams(dp(48), dp(40)).apply { leftMargin = dp(10); rightMargin = dp(10) })
        controls.addView(next, LinearLayout.LayoutParams(dp(40), dp(40)))

        music.addView(mSource)
        music.addView(mTitle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        music.addView(mArtist)
        music.addView(mProgress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(2)).apply { topMargin = dp(12) })
        music.addView(controls, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(6); leftMargin = -dp(10)
        })
    }

    private fun isPlaying(c: MediaController): Boolean {
        val s = c.playbackState?.state
        return s == PlaybackState.STATE_PLAYING || s == PlaybackState.STATE_BUFFERING
    }

    private fun startMusic() {
        if (!prefs.getBoolean("music_on", false) || !Mono.hasListener(this)) { setController(null); return }
        val m = getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
        msm = m
        try {
            m.addOnActiveSessionsChangedListener(sessions, ComponentName(this, MediaListener::class.java))
        } catch (_: Exception) {}
        refreshSessions()
    }

    private fun stopMusic() {
        try { msm?.removeOnActiveSessionsChangedListener(sessions) } catch (_: Exception) {}
        msm = null
        setController(null)
        handler.removeCallbacks(progressLoop)
        handler.removeCallbacks(musicRecheck)
    }

    private fun refreshSessions() {
        val m = msm ?: return
        try { pick(m.getActiveSessions(ComponentName(this, MediaListener::class.java))) } catch (_: Exception) { setController(null) }
    }

    private fun pick(list: List<MediaController>?) {
        val l = list ?: emptyList()
        val c = l.firstOrNull { isPlaying(it) } ?: l.firstOrNull { it.metadata != null }
        if (c?.sessionToken != controller?.sessionToken || c == null) setController(c) else renderMusic()
    }

    private fun setController(c: MediaController?) {
        controller?.let { try { it.unregisterCallback(ctrlCb) } catch (_: Exception) {} }
        controller = c
        c?.registerCallback(ctrlCb, handler)
        renderMusic()
    }

    private fun renderMusic() {
        val c = controller
        val md = c?.metadata
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        val playing = c != null && isPlaying(c)
        val now = System.currentTimeMillis()
        if (playing) lastPlaying = now
        val paused = c?.playbackState?.state == PlaybackState.STATE_PAUSED
        // Shown while something plays, and for 5 minutes after a pause so it can be resumed.
        val show = prefs.getBoolean("music_on", false) && c != null && !title.isNullOrBlank() &&
            (playing || (paused && now - lastPlaying < 5 * 60_000L))
        handler.removeCallbacks(musicRecheck)
        if (!show) {
            if (music.visibility == View.VISIBLE) {
                music.animate().alpha(0f).setDuration(180).withEndAction { music.visibility = View.GONE }.start()
            }
            handler.removeCallbacks(progressLoop)
            return
        }
        if (paused) handler.postDelayed(musicRecheck, 5 * 60_000L - (now - lastPlaying) + 500)
        val artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: ""
        mTitle.text = title
        mArtist.text = artist
        mArtist.visibility = if (artist.isBlank()) View.GONE else View.VISIBLE
        mSource.text = appLabel(c!!.packageName).uppercase(Locale.ENGLISH)
        mPlay.kind = if (playing) Glyph.PAUSE else Glyph.PLAY
        mPlay.invalidate()
        if (music.visibility != View.VISIBLE) {
            music.alpha = 0f
            music.visibility = View.VISIBLE
            music.animate().alpha(1f).setDuration(220).start()
        }
        updateProgress()
        handler.removeCallbacks(progressLoop)
        if (playing) handler.postDelayed(progressLoop, 500)
    }

    private fun updateProgress() {
        val c = controller ?: return
        val dur = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val st = c.playbackState
        if (dur <= 0L || st == null) { mProgress.visibility = View.INVISIBLE; return }
        mProgress.visibility = View.VISIBLE
        var pos = st.position
        if (st.state == PlaybackState.STATE_PLAYING && st.lastPositionUpdateTime > 0) {
            pos += ((SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong()
        }
        mProgress.fraction = pos.toFloat() / dur
    }

    private fun appLabel(pkg: String): String =
        apps.find { it.pkg == pkg }?.label ?: try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        } catch (_: Exception) { pkg }

    // ---------- Quiet inbox ----------

    private lateinit var inbox: LinearLayout
    private lateinit var inboxList: LinearLayout
    private lateinit var inboxGestures: GestureDetector
    private val openCats = HashSet<String>()
    private val inboxChanged = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        handler.post { renderInbox() }
    }

    private fun buildInbox() {
        inbox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(32), dp(40), dp(32), dp(16))
            visibility = View.GONE
            isClickable = true
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(tv("INBOX", 11f, gray).apply { letterSpacing = 0.25f }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(tv("clear all", 13f, dark).apply {
            typeface = appFont
            setPadding(dp(12), dp(8), 0, dp(8))
            setOnClickListener {
                MonoSheet(this@MainActivity).title("Clear the inbox?", "Inbox")
                    .text("Everything in every category goes.")
                    .primary("Clear all") { Inbox.clear(this@MainActivity, null) }
                    .quiet("Cancel" to {}).show()
            }
        })
        inbox.addView(top)
        val sc = android.widget.ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        inboxList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        sc.addView(inboxList, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        inbox.addView(sc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(18) })
        inbox.addView(tv("swipe up to close", 11f, dark).apply { gravity = Gravity.CENTER; typeface = appFont },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        inboxGestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (e1 == null) return false
                val dy = e2.y - e1.y
                if (dy < -dp(100) && abs(dy) > abs(e2.x - e1.x) && sc.scrollY + sc.height >= inboxList.height - dp(4)) {
                    closeInbox(); return true
                }
                return false
            }
        })
    }

    private fun openInbox() {
        openCats.clear()
        renderInbox()
        inbox.visibility = View.VISIBLE
        inbox.translationY = -root.height * 0.08f
        inbox.alpha = 0f
        inbox.animate().translationY(0f).alpha(1f).setDuration(240)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f)).start()
    }

    private fun closeInbox() {
        inbox.animate().translationY(-root.height * 0.06f).alpha(0f).setDuration(180).withEndAction {
            inbox.visibility = View.GONE
            inbox.translationY = 0f
        }.start()
    }

    /** Closed categories with a small gray dot for anything new. No counts, no previews until opened. */
    private fun renderInbox() {
        if (!::inboxList.isInitialized) return
        inboxList.removeAllViews()
        val items = Inbox.load(this)
        for (cat in Inbox.CATEGORIES) {
            val inCat = items.filter { it.cat == cat }.sortedByDescending { it.time }
            val open = cat in openCats
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(16), 0, dp(16))
                setOnClickListener {
                    if (open) openCats.remove(cat) else { openCats.add(cat); Inbox.markSeen(this@MainActivity, cat) }
                    renderInbox()
                }
            }
            row.addView(tv(cat, 26f, if (inCat.isEmpty()) dark else white).apply { typeface = appFont })
            if (!open && Inbox.hasNew(this, cat, inCat)) {
                row.addView(View(this).apply {
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(Color.rgb(110, 110, 110))
                    }
                }, LinearLayout.LayoutParams(dp(6), dp(6)).apply { leftMargin = dp(12) })
            }
            inboxList.addView(row)
            if (!open) continue
            if (inCat.isEmpty()) {
                inboxList.addView(tv("Nothing here.", 14f, dark).apply { typeface = resources.getFont(R.font.assistant_light) })
            }
            for (it in inCat.take(40)) inboxList.addView(inboxItem(it))
            if (inCat.isNotEmpty()) inboxList.addView(tv("clear ${cat.lowercase()}", 13f, dark).apply {
                typeface = appFont
                setPadding(0, dp(10), 0, dp(14))
                setOnClickListener { Inbox.clear(this@MainActivity, cat) }
            })
        }
    }

    private fun inboxItem(it: Inbox.Item): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), 0, dp(10))
            setOnClickListener { _ -> openItem(it) }
        }
        val ago = android.text.format.DateUtils.getRelativeTimeSpanString(it.time, System.currentTimeMillis(),
            android.text.format.DateUtils.MINUTE_IN_MILLIS, android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE)
        box.addView(tv("${appLabel(it.pkg).uppercase(Locale.ENGLISH)}  ·  $ago", 10f, Color.rgb(95, 95, 95)).apply { letterSpacing = 0.15f })
        if (it.title.isNotBlank()) box.addView(tv(it.title, 16f, white).apply {
            typeface = appFont
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        if (it.text.isNotBlank()) box.addView(tv(it.text, 14f, gray).apply {
            typeface = resources.getFont(R.font.assistant_light)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        })
        return box
    }

    private fun openItem(it: Inbox.Item) {
        val pi = Inbox.taps[it.key]
        Inbox.remove(this, it.key)
        var opened = false
        if (pi != null) try {
            if (Build.VERSION.SDK_INT >= 34) {
                val o = android.app.ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                pi.send(this, 0, null, null, null, null, o.toBundle())
            } else pi.send()
            opened = true
        } catch (_: Exception) {}
        if (!opened) packageManager.getLaunchIntentForPackage(it.pkg)?.let {
            try { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
        }
    }

    /** Offered once: notifications from these apps go quietly to Mono's inbox. */
    private fun askInboxOnce(): Boolean {
        if (prefs.getBoolean("asked_inbox", false) || Inbox.on(this)) return false
        prefs.edit().putBoolean("asked_inbox", true).apply()
        handler.postDelayed({
            if (!resumed) return@postDelayed
            MonoSheet(this).title("A quiet inbox", "New in Mono")
                .text("Messages, games, email and Google notifications leave the notification shade and wait in Mono. " +
                    "Swipe down on home to see them. No counts, no previews until you open a category. " +
                    "Calls, alarms and sign-in codes still come through as usual.")
                .hint("Needs notification access. Android may still play a sound before Mono takes a notification; " +
                    "set those apps to Silent once to make it fully quiet.")
                .primary("Turn on") {
                    prefs.edit().putBoolean("inbox_on", true).apply()
                    if (!Mono.hasListener(this)) openListenerSettings()
                }
                .quiet("Not now" to {}).show()
        }, 600)
        return true
    }

    private fun openListenerSettings() {
        val comp = ComponentName(this, MediaListener::class.java).flattenToString()
        val tries = listOfNotNull(
            if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, comp) else null,
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        )
        for (i in tries) { try { startActivity(i); return } catch (_: Exception) {} }
    }

    // ---------- Apps ----------

    private fun loadApps() {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        apps = packageManager.queryIntentActivities(i, 0)
            .map { App(it.loadLabel(packageManager).toString(), it.activityInfo.packageName) }
            .filter { it.pkg != packageName }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
        if (::search.isInitialized) filter(search.text.toString())
    }

    /** Filters the list as you type. Nothing opens until you tap it. */
    private fun filter(q: String) {
        filtered = if (q.isBlank()) apps else apps.filter { it.label.contains(q.trim(), ignoreCase = true) }
        adapter.notifyDataSetChanged()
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
        // Social apps open only from search, and home holds 4 at most.
        val shown = favs().filter { !Mono.isSocial(it) }.mapNotNull { p -> apps.find { it.pkg == p } }.take(maxFavs)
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

    private fun pickReplace(app: App, f: List<String>) {
        val sheet = MonoSheet(this).title("Replace which app?", app.label)
        for ((i, p) in f.withIndex()) {
            val label = apps.find { it.pkg == p }?.label ?: continue
            sheet.item(label) { saveFavs(f.toMutableList().also { it[i] = app.pkg }) }
        }
        sheet.quiet("Cancel" to {}).show()
    }

    private fun appMenu(app: App) {
        val f = favs().filter { !Mono.isSocial(it) }.take(maxFavs)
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
                when {
                    Mono.isSocial(app.pkg) -> MonoSheet(this).title("Search only", app.label)
                        .text("Social apps can't go on the home screen. Open them by typing their name, so it's always on purpose.")
                        .primary("OK") {}.show()
                    f.size >= maxFavs -> MonoSheet(this).title("Home is full", app.label)
                        .text("Home holds $maxFavs apps. Replace one with ${app.label}?")
                        .primary("Replace an app") { pickReplace(app, f) }
                        .quiet("Cancel" to {}).show()
                    else -> saveFavs(f + app.pkg)
                }
            }
        }
        options += "App info" to {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${app.pkg}")))
        }
        options += "Uninstall" to {
            startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.pkg}")))
        }
        val sheet = MonoSheet(this).title(app.label)
        for ((label, act) in options) sheet.item(label, act)
        sheet.show()
    }
}
