package com.amit.mono

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.roundToInt

class VolumeService : AccessibilityService() {

    private val media = AudioManager.STREAM_MUSIC

    /** In a phone or app call the keys change the call's volume; otherwise the media volume. */
    private fun inCall(): Boolean {
        val m = am.mode
        return m == AudioManager.MODE_IN_CALL || m == AudioManager.MODE_IN_COMMUNICATION
    }
    private val keyStream get() = if (inCall()) AudioManager.STREAM_VOICE_CALL else media
    /** The stream the open panel was built for. */
    private var panelStream = media
    private val allStreams = linkedMapOf(
        AudioManager.STREAM_SYSTEM to "SYSTEM",
        AudioManager.STREAM_NOTIFICATION to "NOTIF",
        AudioManager.STREAM_RING to "RING",
        AudioManager.STREAM_MUSIC to "MEDIA"
    )

    /** Rough loudness at the ear (dB SPL) at full volume. Estimates, ±5-10 dB. */
    private data class Brand(val label: String, val words: List<String>, val maxSpl: Int)
    private val brandList = listOf(
        Brand("APPLE", listOf("airpods", "beats", "powerbeats", "studio buds"), 100),
        Brand("SONY", listOf("sony", "wh-", "wf-", "linkbuds", "ult wear"), 100),
        Brand("BOSE", listOf("bose", "quietcomfort"), 98),
        Brand("GALAXY BUDS", listOf("galaxy buds", "buds3", "buds2", "buds fe", "buds pro", "buds live"), 98),
        Brand("JBL", listOf("jbl"), 102),
        Brand("SKULLCANDY", listOf("skullcandy", "crusher", "indy", "dime", "sesh", "hesh", "rail", "push active", "method"), 103)
    )
    /** Portable speakers: loudness at 1 m instead of at the ear. */
    private val speakerWords = listOf("flip", "charge", "clip", "xtreme", "boombox", "partybox", "soundlink", "srs-", "ult field", "go 4", "go 3")
    private val btTypes = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER)

    private lateinit var am: AudioManager
    private lateinit var wm: WindowManager
    private lateinit var nm: NotificationManager

    private var panel: View? = null
    private var panelLp: WindowManager.LayoutParams? = null
    private var expanded = false
    private val bars = linkedMapOf<Int, Bar>()
    private var mediaLabel: TextView? = null
    private val handler = Handler(Looper.getMainLooper())
    private val hide = Runnable { removePanel() }

    private var compactRoot: View? = null
    private val compactLoc = IntArray(2)
    private var closing = false
    private var content: View? = null
    private val columns = mutableListOf<Pair<Int, View>>()

    private var dndText: TextView? = null
    private var dndPill: LinearLayout? = null
    private var dndIcon: DndIcon? = null
    private var dndAnimating = false
    /** The state just asked for, until Android confirms it. Keeps the button from flicking back. */
    private var dndPending: Boolean? = null
    private val dndChanged = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) = onDndChanged()
    }
    private var slideAnim: ValueAnimator? = null
    private var backdropAnim: ValueAnimator? = null
    private var scrim: View? = null

    /** Darker when Android can't blur behind the panel. */
    private fun scrimMax(): Float =
        if (Build.VERSION.SDK_INT >= 31 && wm.isCrossWindowBlurEnabled) 0.45f else 0.7f

    private val offX get() = -dp(60)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    /** The whole screen as it is now (turned sideways in a full-screen video too), bars and cutout included. */
    private fun screen(): android.graphics.Rect {
        // Read from the display itself: a background service's own window metrics can stay
        // portrait while a video is turned sideways, which pushed the panel off center (1.61).
        val pt = android.graphics.Point()
        @Suppress("DEPRECATION") wm.defaultDisplay.getRealSize(pt)
        return android.graphics.Rect(0, 0, pt.x, pt.y)
    }

    /**
     * Lays an overlay over the whole screen, ignoring the status bar, navigation bar and camera cutout.
     * Without this a full-screen video pushed Mono's panel off center.
     */
    private fun fullScreen(lp: WindowManager.LayoutParams) {
        if (Build.VERSION.SDK_INT >= 30) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            lp.fitInsetsTypes = 0
        } else {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    /** Height of the big bars: shorter when the screen is turned sideways. */
    private var barH = 0

    private val font: Typeface by lazy { resources.getFont(R.font.assistant_bold) }

    override fun onServiceConnected() {
        super.onServiceConnected()
        am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        guard = SocialGuard(this).also { it.start() }
        try {
            val f = IntentFilter(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(dndChanged, f, Context.RECEIVER_NOT_EXPORTED)
            else registerReceiver(dndChanged, f)
        } catch (_: Exception) {}
    }

    private var guard: SocialGuard? = null

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event != null) guard?.onEvent(event)
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        try { unregisterReceiver(dndChanged) } catch (_: Exception) {}
        stopRepeat()
        guard?.destroy()
        guard = null
        super.onDestroy()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        // While it rings, the keys silence the ringtone: that stays Android's.
        // In a call Mono shows its own bar for the call's volume (before 1.63 Android's bar showed).
        if (am.mode == AudioManager.MODE_RINGTONE) return false
        val dir = if (code == KeyEvent.KEYCODE_VOLUME_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                // Android's own key repeats are ignored; Mono runs its own steady repeat.
                if (event.repeatCount > 0) return true
                if (closing && expanded) return true
                // Answer Android right away and do the work just after. If the answer is slow
                // (building the panel over a full-screen video), Android gives the key to the
                // phone's own volume bar, which is why Samsung's bar sometimes showed up instead.
                handler.post {
                    step(dir)
                    startRepeat(dir)
                }
            }
            KeyEvent.ACTION_UP -> handler.post { stopRepeat() }
        }
        return true
    }

    // ---------- Holding a volume key ----------

    private var repeatDir = 0
    private var repeatStarted = 0L
    private val repeater = object : Runnable {
        override fun run() {
            if (repeatDir == 0) return
            // Safety: stop if the key-up never arrives.
            if (System.currentTimeMillis() - repeatStarted > 6000) { stopRepeat(); return }
            step(repeatDir)
            handler.postDelayed(this, 70)
        }
    }

    private fun step(dir: Int) {
        am.adjustStreamVolume(keyStream, dir, 0)
        show()
    }

    private fun startRepeat(dir: Int) {
        handler.removeCallbacks(repeater)
        repeatDir = dir
        repeatStarted = System.currentTimeMillis()
        handler.postDelayed(repeater, 380)
    }

    private fun stopRepeat() {
        repeatDir = 0
        handler.removeCallbacks(repeater)
    }

    // ---------- Panel ----------

    private fun show() {
        handler.removeCallbacks(hide)
        // A call started or ended while the panel was open: build it again for the other stream.
        if (panel != null && panelStream != keyStream) removeWindow()
        if (panel == null) {
            panelStream = keyStream
            if (panelStream != media) expanded = false
            if (expanded) buildExpanded() else buildCompact()
        } else if (!expanded) {
            val anim = slideAnim
            val v = panel
            val lp = panelLp
            if (anim != null && anim.isRunning && v != null && lp != null) {
                anim.cancel()
                slideWindow(v, lp, lp.x, dp(8), 160, DecelerateInterpolator()) {}
            }
        }
        refresh()
        handler.postDelayed(hide, if (expanded) 4000 else 2500)
    }

    private fun overlayType() = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY

    @SuppressLint("ClickableViewAccessibility")
    private fun buildCompact() {
        bars.clear()
        columns.clear()
        val root = LinearLayout(this).apply {
            setPadding(dp(6), dp(6), dp(6), dp(6))
            setOnTouchListener { _, e ->
                if (e.action == MotionEvent.ACTION_OUTSIDE) { removePanel(); true } else false
            }
        }
        val stream = panelStream
        val bar = Bar(this, stream).apply { onTap = { if (stream == media) expand() } }
        bars[stream] = bar
        root.addView(bar, LinearLayout.LayoutParams(dp(38), dp(150)))
        compactRoot = bar

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            // Level with the volume keys, which sit in the upper part of the right edge.
            // Sideways (full-screen video) the screen is short, so the bar is kept on it.
            gravity = Gravity.END or Gravity.TOP
            x = offX
            val h = screen().height()
            y = ((h * 0.27f).roundToInt() - dp(81)).coerceIn(dp(8), (h - dp(170)).coerceAtLeast(dp(8)))
            fullScreen(this)
        }
        wm.addView(root, lp)
        panel = root
        panelLp = lp
        slideWindow(root, lp, offX, dp(8), 240, OvershootInterpolator(0.6f)) {}
    }

    private fun slideWindow(
        v: View, lp: WindowManager.LayoutParams, from: Int, to: Int, ms: Long,
        interp: TimeInterpolator, end: () -> Unit
    ) {
        slideAnim?.cancel()
        var cancelled = false
        val a = ValueAnimator.ofInt(from, to).apply {
            duration = ms
            interpolator = interp
            addUpdateListener {
                lp.x = it.animatedValue as Int
                try { wm.updateViewLayout(v, lp) } catch (_: Exception) {}
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) { if (!cancelled) end() }
            })
        }
        slideAnim = a
        a.start()
    }

    private fun buildExpanded() {
        bars.clear()
        columns.clear()
        val root = FrameLayout(this).apply {
            clipChildren = false
            setOnClickListener { removePanel() }
        }
        // Black layer that fades in behind the bars, so the labels stay readable
        // even where Android doesn't blur what's behind the window.
        val sc = View(this).apply { setBackgroundColor(Color.BLACK); alpha = 0f }
        root.addView(sc, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        scrim = sc
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }
        // Fixed-width columns so all four bars always fit and stay centered
        val scr = screen()
        val colW = minOf(dp(70), (scr.width() - dp(24)) / allStreams.size)
        // The bars, label and Do Not Disturb button take about 110dp besides the bars themselves.
        barH = minOf(dp(230), (scr.height() - dp(150)).coerceAtLeast(dp(120)))
        val barW = minOf(dp(50), colW - dp(12))
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_HORIZONTAL
            isBaselineAligned = false
            clipChildren = false
        }
        for ((stream, name) in allStreams) {
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                clipChildren = false
                isClickable = true
            }
            val bar = Bar(this, stream)
            bars[stream] = bar
            c.addView(bar, LinearLayout.LayoutParams(barW, barH))
            val label = TextView(this).apply {
                text = name
                textSize = 9f
                setTextColor(Color.rgb(170, 170, 170))
                typeface = font
                letterSpacing = 0.15f
                gravity = Gravity.CENTER
                isSingleLine = true
            }
            if (stream == media) mediaLabel = label
            c.addView(label, LinearLayout.LayoutParams(colW, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            })
            row.addView(c, LinearLayout.LayoutParams(colW, ViewGroup.LayoutParams.WRAP_CONTENT))
            columns += stream to c
        }
        col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        val icon = DndIcon(this)
        dndIcon = icon
        val text = TextView(this).apply {
            text = "DO NOT DISTURB"
            textSize = 10f
            typeface = font
            letterSpacing = 0.15f
        }
        dndText = text
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(18), dp(10))
            addView(icon, LinearLayout.LayoutParams(dp(16), dp(16)).apply { rightMargin = dp(8) })
            addView(text)
            setOnClickListener { toggleDnd() }
        }
        dndPill = pill
        icon.progress = if (dndShown()) 1f else 0f
        styleDnd()
        col.addView(pill, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(26) })

        root.addView(col, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ))
        content = col

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_DIM_BEHIND,
            PixelFormat.TRANSLUCENT
        ).apply {
            // Fills the whole screen whichever way it is turned; the bars are centered inside it.
            fullScreen(this)
            dimAmount = 0f
            if (Build.VERSION.SDK_INT >= 31) {
                flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                blurBehindRadius = 0
            }
        }
        wm.addView(root, lp)
        panel = root
        panelLp = lp

        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                root.viewTreeObserver.removeOnPreDrawListener(this)
                morphIn()
                return true
            }
        })
    }

    private fun morphIn() {
        val m = columns.firstOrNull { it.first == media }?.second
        val mediaBar = bars[media]
        if (m != null && mediaBar != null && compactLoc[0] != 0) {
            val loc = IntArray(2)
            mediaBar.getLocationOnScreen(loc)
            val sx = dp(38).toFloat() / mediaBar.width.coerceAtLeast(1)
            val sy = dp(150).toFloat() / barH.coerceAtLeast(1)
            val dx = compactLoc[0] - loc[0] + (dp(38) - mediaBar.width) / 2f
            val dy = compactLoc[1] - loc[1] + (dp(150) - barH) / 2f
            columns.forEachIndexed { i, (stream, c) ->
                c.pivotX = c.width / 2f
                c.pivotY = mediaBar.height / 2f
                c.translationX = dx
                c.translationY = dy
                c.scaleX = sx
                c.scaleY = sy
                if (stream != media) c.alpha = 0f
                c.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
                    .setStartDelay((columns.size - 1 - i) * 40L)
                    .setDuration(420)
                    .setInterpolator(OvershootInterpolator(0.8f))
                    .start()
            }
        } else {
            content?.alpha = 0f
            content?.animate()?.alpha(1f)?.setDuration(200)?.start()
        }
        dndPill?.alpha = 0f
        dndPill?.animate()?.alpha(1f)?.setStartDelay(160)?.setDuration(260)?.start()
        animateBackdrop(0f, 1f, 320) {}
    }

    private fun animateBackdrop(from: Float, to: Float, ms: Long, end: () -> Unit) {
        backdropAnim?.cancel()
        val v = panel ?: return
        val lp = panelLp ?: return
        var cancelled = false
        val a = ValueAnimator.ofFloat(from, to).apply {
            duration = ms
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val f = it.animatedValue as Float
                lp.dimAmount = 0.35f * f
                scrim?.alpha = scrimMax() * f
                if (Build.VERSION.SDK_INT >= 31) lp.blurBehindRadius = (dp(40) * f).roundToInt()
                try { wm.updateViewLayout(v, lp) } catch (_: Exception) {}
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) { if (!cancelled) end() }
            })
        }
        backdropAnim = a
        a.start()
    }

    // ---------- Do not disturb ----------

    private fun dndOn(): Boolean {
        val f = nm.currentInterruptionFilter
        return f != NotificationManager.INTERRUPTION_FILTER_ALL &&
            f != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
    }

    private fun dndShown(): Boolean = dndPending ?: dndOn()

    /** Do Not Disturb changed, from Mono or anywhere else (quick settings, a schedule). */
    private fun onDndChanged() {
        val actual = dndOn()
        if (dndPending == actual) dndPending = null
        if (dndPending != null || dndAnimating) return
        val icon = dndIcon
        val target = if (actual) 1f else 0f
        styleDnd(actual)
        if (icon != null && icon.progress != target) {
            dndAnimating = true
            icon.animateTo(target) { dndAnimating = false; styleDnd() }
        }
    }

    private fun styleDnd(on: Boolean = dndShown()) {
        val fg = if (on) Color.BLACK else Color.WHITE
        dndText?.setTextColor(fg)
        dndIcon?.color = fg
        if (!dndAnimating) dndIcon?.progress = if (on) 1f else 0f
        dndIcon?.invalidate()
        dndPill?.background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            if (on) setColor(Color.WHITE)
            else {
                setColor(Color.TRANSPARENT)
                setStroke(dp(1), Color.rgb(90, 90, 90))
            }
        }
    }

    private fun toggleDnd() {
        if (dndAnimating || closing) return
        if (!nm.isNotificationPolicyAccessGranted) {
            removePanel()
            try {
                startActivity(
                    Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {}
            Toast.makeText(this, "Allow Mono, then tap Do Not Disturb again", Toast.LENGTH_LONG).show()
            return
        }
        val turnOn = !dndShown()
        dndPending = turnOn
        try {
            nm.setInterruptionFilter(
                if (turnOn) NotificationManager.INTERRUPTION_FILTER_PRIORITY
                else NotificationManager.INTERRUPTION_FILTER_ALL
            )
        } catch (_: Exception) {}
        handler.removeCallbacks(hide)
        dndAnimating = true
        styleDnd(turnOn)
        val icon = dndIcon
        if (icon == null) { dndAnimating = false; return }
        icon.animateTo(if (turnOn) 1f else 0f) {
            dndAnimating = false
            checkDnd(turnOn, 0)
        }
    }

    /** Closes the panel once Android really changed it; if it didn't, puts the button back. */
    private fun checkDnd(wanted: Boolean, tries: Int) {
        if (!expanded || closing) { dndPending = null; return }
        val actual = dndOn()
        if (actual == wanted) {
            dndPending = null
            styleDnd(actual)
            handler.postDelayed({ morphOut() }, 120)
            return
        }
        if (tries < 6) { handler.postDelayed({ checkDnd(wanted, tries + 1) }, 150); return }
        // Something else holds it (a Samsung mode or a schedule): show the real state.
        dndPending = null
        dndAnimating = true
        styleDnd(actual)
        dndIcon?.animateTo(if (actual) 1f else 0f) { dndAnimating = false; styleDnd() }
        Toast.makeText(this,
            if (actual) "Do Not Disturb is held on by a mode or schedule. Turn it off there."
            else "Android didn't turn on Do Not Disturb.",
            Toast.LENGTH_LONG).show()
        handler.postDelayed(hide, 4000)
    }

    private fun morphOut() {
        if (closing || !expanded) return
        closing = true
        handler.removeCallbacks(hide)
        val m = columns.firstOrNull { it.first == media }?.second
        val mediaBar = bars[media]
        if (m != null && mediaBar != null && compactLoc[0] != 0) {
            val loc = IntArray(2)
            mediaBar.getLocationOnScreen(loc)
            val sx = dp(38).toFloat() / mediaBar.width.coerceAtLeast(1)
            val sy = dp(150).toFloat() / barH.coerceAtLeast(1)
            val dx = compactLoc[0] - loc[0] + (dp(38) - mediaBar.width) / 2f
            val dy = compactLoc[1] - loc[1] + (dp(150) - barH) / 2f
            columns.forEach { (stream, c) ->
                c.pivotX = c.width / 2f
                c.pivotY = mediaBar.height / 2f
                c.animate().translationX(dx).translationY(dy).scaleX(sx).scaleY(sy)
                    .alpha(if (stream == media) 1f else 0f)
                    .setStartDelay(0)
                    .setDuration(340)
                    .setInterpolator(AccelerateDecelerateInterpolator())
                    .start()
            }
            dndPill?.animate()?.alpha(0f)?.setStartDelay(0)?.setDuration(200)?.start()
            animateBackdrop(1f, 0f, 360) {
                m.animate().translationXBy(dp(90).toFloat()).setDuration(200)
                    .setInterpolator(AccelerateInterpolator())
                    .withEndAction { finishExpanded() }
                    .start()
            }
        } else {
            content?.animate()?.alpha(0f)?.setDuration(200)?.start()
            animateBackdrop(1f, 0f, 220) { finishExpanded() }
        }
    }

    private fun finishExpanded() {
        removeWindow()
        closing = false
        expanded = false
    }

    // ---------- Expand / remove ----------

    private fun expand() {
        slideAnim?.cancel()
        closing = false
        compactRoot?.getLocationOnScreen(compactLoc)
        removeWindow()
        expanded = true
        show()
    }

    private fun removeWindow() {
        slideAnim?.cancel()
        backdropAnim?.cancel()
        panel?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        panel = null
        panelLp = null
        compactRoot = null
        content = null
        scrim = null
        mediaLabel = null
        dndText = null
        dndPill = null
        dndIcon = null
        dndAnimating = false
        dndPending = null
        bars.clear()
        columns.clear()
    }

    private fun removePanel() {
        handler.removeCallbacks(hide)
        val v = panel ?: return
        val lp = panelLp ?: return
        if (expanded) {
            if (closing) return
            closing = true
            content?.animate()?.alpha(0f)?.setStartDelay(0)?.setDuration(200)?.start()
            animateBackdrop(1f, 0f, 200) { finishExpanded() }
        } else {
            slideWindow(v, lp, lp.x, offX, 200, AccelerateInterpolator()) { removeWindow() }
        }
    }

    // ---------- Values ----------

    private fun minVol(s: Int) = if (Build.VERSION.SDK_INT >= 28) am.getStreamMinVolume(s) else 0

    private fun fraction(s: Int): Float {
        val mn = minVol(s)
        val mx = am.getStreamMaxVolume(s)
        if (mx <= mn) return 0f
        return (am.getStreamVolume(s) - mn).toFloat() / (mx - mn)
    }

    private fun setFraction(s: Int, f: Float) {
        val mn = minVol(s)
        val mx = am.getStreamMaxVolume(s)
        val v = (mn + f.coerceIn(0f, 1f) * (mx - mn)).roundToInt()
        if (v != am.getStreamVolume(s)) {
            try { am.setStreamVolume(s, v, 0) } catch (_: Exception) {}
        }
        handler.removeCallbacks(hide)
        handler.postDelayed(hide, if (expanded) 4000 else 2500)
        refresh()
    }

    private fun refresh() {
        styleDnd()
        for ((stream, bar) in bars) {
            val min = minVol(stream); val max = am.getStreamMaxVolume(stream); val idx = am.getStreamVolume(stream)
            bar.target((idx - min).toFloat() / (max - min).coerceAtLeast(1))
            bar.text = if (stream == media) mediaText(idx, max) else
                if (stream == AudioManager.STREAM_VOICE_CALL) "CALL\n${((idx - min) * 100 / (max - min).coerceAtLeast(1))}%" else
                if (idx <= min) "MUTE" else "${dbfs(stream, idx, max, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER).roundToInt()}\ndB"
            bar.invalidate()
        }
    }

    private fun mediaText(idx: Int, max: Int): String {
        val dev = outputDevice()
        val name = dev?.productName?.toString()?.lowercase() ?: ""
        val bt = dev != null && dev.type in btTypes
        val brand = if (bt) brandList.firstOrNull { b -> b.words.any { it in name } } else null
        val speaker = bt && speakerWords.any { it in name }
        mediaLabel?.text = when {
            brand != null && speaker -> "${brand.label} · 1 M"
            brand != null -> brand.label
            bt -> "BLUETOOTH"
            else -> "MEDIA"
        }
        if (idx <= minVol(media)) return "MUTE"
        val db = dbfs(media, idx, max, dev?.type ?: AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        return if (brand != null) {
            val maxSpl = if (speaker) 88 else brand.maxSpl
            "≈${(maxSpl + db).roundToInt().coerceAtLeast(0)}\ndB"
        } else "${db.roundToInt()}\ndB"
    }

    /**
     * Attenuation relative to full volume (0 dB = max), as Android computes it.
     * Some phones (Samsung) return a broken scale from getStreamVolumeDb, so the
     * system value is used only if it looks like real dB; otherwise Android's
     * default volume curve is used (1% = -58 dB, 20% = -40, 60% = -17, 100% = 0).
     */
    private fun dbfs(stream: Int, idx: Int, max: Int, type: Int): Float {
        val min = minVol(stream)
        val sys = sysDb(stream, idx, type)
        val sysMax = sysDb(stream, max, type)
        val sysLow = sysDb(stream, (min + 1).coerceAtMost(max), type)
        val plausible = sys != null && sysMax != null && sysLow != null &&
            sysMax in -3f..0.5f && sys in -100f..0.5f && sysMax - sysLow >= 15f
        return if (plausible) sys!! - sysMax!! else curveDb(idx - min, max - min)
    }

    private fun sysDb(stream: Int, idx: Int, type: Int): Float? {
        if (Build.VERSION.SDK_INT < 28) return null
        return try {
            am.getStreamVolumeDb(stream, idx, type).takeIf { !it.isNaN() && !it.isInfinite() }
        } catch (_: Exception) { null }
    }

    private val curve = floatArrayOf(1f, -58f, 20f, -40f, 60f, -17f, 100f, 0f)

    private fun curveDb(step: Int, steps: Int): Float {
        if (steps <= 0 || step <= 0) return -96f
        val pct = 100f * step / steps
        if (pct <= curve[0]) return curve[1]
        var i = 0
        while (i + 2 < curve.size) {
            val x0 = curve[i]; val y0 = curve[i + 1]; val x1 = curve[i + 2]; val y1 = curve[i + 3]
            if (pct <= x1) return y0 + (pct - x0) / (x1 - x0) * (y1 - y0)
            i += 2
        }
        return 0f
    }

    private fun outputDevice(): AudioDeviceInfo? {
        val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val prio = btTypes + listOf(
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET
        )
        for (t in prio) outs.firstOrNull { it.type == t }?.let { return it }
        return outs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
    }

    // ---------- Views ----------

    inner class DndIcon(ctx: Context) : View(ctx) {
        var progress = 0f
        var color = Color.WHITE
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val r = RectF()
        private var anim: ValueAnimator? = null

        fun animateTo(target: Float, end: () -> Unit) {
            anim?.cancel()
            anim = ValueAnimator.ofFloat(progress, target).apply {
                duration = 380
                interpolator = AccelerateDecelerateInterpolator()
                addUpdateListener { progress = it.animatedValue as Float; invalidate() }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) { end() }
                })
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val sw = w * 0.12f
            p.strokeWidth = sw
            p.color = color
            r.set(sw, sw, w - sw, h - sw)
            val sweep = 200f + 160f * progress
            canvas.drawArc(r, -90f + (360f - sweep) / 2f, sweep, false, p)
            val half = w * 0.2f
            canvas.drawLine(w / 2 - half, h / 2, w / 2 + half, h / 2, p)
        }
    }

    @SuppressLint("ViewConstructor", "ClickableViewAccessibility")
    inner class Bar(ctx: Context, private val stream: Int) : View(ctx) {
        var fraction = 0f
        var text = ""
        var onTap: (() -> Unit)? = null
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(38, 38, 38) }
        private val fg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = font
            textSize = 11 * ctx.resources.displayMetrics.scaledDensity
        }
        private val r = RectF()
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var downY = 0f
        private var downFraction = 0f
        private var dragging = false
        private var anim: ValueAnimator? = null
        private var first = true

        /** Moves the fill to the real level: follows the finger while dragging, glides otherwise. */
        fun target(f: Float) {
            if (dragging) return
            if (first) { first = false; fraction = f; return }
            if (abs(f - fraction) < 0.001f) return
            anim?.cancel()
            anim = ValueAnimator.ofFloat(fraction, f).apply {
                duration = 140
                interpolator = DecelerateInterpolator()
                addUpdateListener { fraction = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val rad = w / 2f
            r.set(0f, 0f, w, h)
            canvas.drawRoundRect(r, rad, rad, bg)
            val top = h * (1f - fraction)
            canvas.save()
            canvas.clipRect(0f, top, w, h)
            canvas.drawRoundRect(r, rad, rad, fg)
            canvas.restore()

            val lines = text.split("\n")
            val lh = tp.fontSpacing * 0.9f
            var y = h - 10 * resources.displayMetrics.density - lh * (lines.size - 1)
            for (line in lines) {
                tp.color = Color.WHITE
                canvas.save(); canvas.clipRect(0f, 0f, w, top); canvas.drawText(line, w / 2f, y, tp); canvas.restore()
                tp.color = Color.BLACK
                canvas.save(); canvas.clipRect(0f, top, w, h); canvas.drawText(line, w / 2f, y, tp); canvas.restore()
                y += lh
            }
        }

        private fun setFrom(y: Float) {
            val f = 1f - (y / height).coerceIn(0f, 1f)
            setFraction(stream, f)
        }

        /** Drag moves the level from where it was, by how far the finger moved, with no jump. */
        private fun dragTo(y: Float) {
            val f = (downFraction - (y - downY) / height.coerceAtLeast(1)).coerceIn(0f, 1f)
            fraction = f
            invalidate()
            setFraction(stream, f)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    anim?.cancel()
                    downY = e.y
                    downFraction = fraction
                    dragging = false
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && abs(e.y - downY) > slop) {
                        dragging = true
                        downY = e.y
                    }
                    if (dragging) dragTo(e.y)
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging) {
                        val t = onTap
                        if (t != null) t() else setFrom(e.y)
                    } else {
                        dragging = false
                        refresh()
                    }
                    dragging = false
                }
                MotionEvent.ACTION_CANCEL -> { dragging = false; refresh() }
            }
            return true
        }
    }
}
