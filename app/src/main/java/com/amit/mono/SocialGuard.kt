package com.amit.mono

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.session.MediaSessionManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Asks "How long are you staying?" whenever a social app comes to the front
 * (from the home screen, a notification or recents), after a 5-second pause.
 * Counts only the time actually spent in the app (on screen, or in a floating
 * picture-in-picture window), closes it when time is up and blocks it during
 * the cooldown and during focus hours. Runs inside the Mono volume accessibility service.
 *
 * One session is shared by all social apps (from 1.61). State in prefs:
 *  left_social   time left in the session, in ms, as of the last time a social app went out of view
 *  sday_social   the day the session started (leftovers don't carry over to the next day)
 *  close_social  set when time ran out with a social app open: they close at this moment (5 min later)
 *  closed_social when it closed; the cooldown, for all social apps, counts from here
 */
class SocialGuard(private val svc: AccessibilityService) {

    private val ui = Ui(svc)
    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val nm = svc.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val am = svc.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val h = Handler(Looper.getMainLooper())
    private val power = svc.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val keyguard = svc.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

    /** Screen off, on or unlocked: the clock stops or starts again right away. */
    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { tick() }
    }
    private val prefs get() = Mono.prefs(svc)
    private val grace = 5 * 60_000L
    private val LEFT = Mono.LEFT
    private val SDAY = Mono.SDAY
    private val CLOSE = Mono.CLOSE
    private val CLOSED = Mono.CLOSED
    private val NID = Mono.LIMIT_NID

    private var fg: String? = null
    private var fgClass: String? = null
    private var pip: String? = null
    /** The social app being counted right now, and since when. */
    private var active: String? = null
    private var activeSince = 0L

    private var prompt: View? = null
    private var promptPkg: String? = null
    private var timeUp: View? = null
    private var card: View? = null
    private var lastNeverMind = 0L
    private var sendTries = 0
    private val activities = HashMap<String, Boolean>()
    private val tickR = Runnable { tick() }
    private val hideCard = Runnable { removeCard(true) }

    private val now get() = System.currentTimeMillis()

    fun start() {
        // 1.2 kept a wall-clock end time, and up to 1.5 each app had its own session.
        // Now one session is shared by all social apps; a cooldown running on any app carries over.
        val p = prefs
        val e = p.edit()
        var closed = p.getLong(CLOSED, 0)
        for (pkg in Mono.SOCIAL.keys) {
            closed = maxOf(closed, p.getLong("closed_$pkg", 0))
            e.remove("end_$pkg").remove("left_$pkg").remove("sday_$pkg").remove("close_$pkg").remove("closed_$pkg")
            nm.cancel(2000 + (pkg.hashCode() and 0xfff))
        }
        if (closed > 0) e.putLong(CLOSED, closed)
        e.apply()
        try {
            val f = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
            if (Build.VERSION.SDK_INT >= 33) svc.registerReceiver(screen, f, Context.RECEIVER_EXPORTED)
            else svc.registerReceiver(screen, f)
        } catch (_: Exception) {}
        tick()
    }

    fun destroy() {
        commit()
        try { svc.unregisterReceiver(screen) } catch (_: Exception) {}
        h.removeCallbacksAndMessages(null)
        for (v in listOf(prompt, card, timeUp)) v?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        prompt = null; promptPkg = null; card = null; timeUp = null
    }

    fun onEvent(e: AccessibilityEvent) {
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val pkg = e.packageName?.toString() ?: return
                val cls = e.className?.toString() ?: return
                // Only real screens count; keyboards, the notification shade and overlays don't.
                if (!isActivity(pkg, cls)) return
                fg = pkg
                fgClass = cls
                pip = findPip()
                onForeground(pkg)
            }
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                val p = findPip()
                if (p != pip) {
                    pip = p
                    if (p != null) onPip(p) else tick()
                }
            }
        }
    }

    private fun isActivity(pkg: String, cls: String): Boolean = activities.getOrPut("$pkg/$cls") {
        try {
            @Suppress("DEPRECATION")
            svc.packageManager.getActivityInfo(ComponentName(pkg, cls), 0)
            true
        } catch (_: Exception) { false }
    }

    /** The social app showing in a floating picture-in-picture window, if any. */
    private fun findPip(): String? {
        if (Build.VERSION.SDK_INT < 26) return null
        return try {
            for (w in svc.windows) {
                if (!w.isInPictureInPictureMode) continue
                val root = w.root
                val p = root?.packageName?.toString()
                @Suppress("DEPRECATION") root?.recycle()
                if (Mono.isSocial(p)) return p
            }
            null
        } catch (_: Exception) { null }
    }

    private fun on() = prefs.getBoolean("social_on", true)

    private fun name(pkg: String) = Mono.SOCIAL[pkg] ?: pkg

    /** A shared session is running (any social app may be open). */
    @Suppress("UNUSED_PARAMETER")
    private fun hasSession(pkg: String) = prefs.contains(LEFT) || prefs.getLong(CLOSE, 0) > 0

    /** A reason the app can't be open now (cooldown or focus hours), as a card title and line. */
    private fun blocked(pkg: String): Pair<String, String>? {
        val f = Mono.focusNow(svc)
        if (f != null) return "Focus hours" to "Social apps open again at ${Mono.hhmm(f.endAfter(now))}"
        val closed = prefs.getLong(CLOSED, 0)
        if (closed > 0) {
            val until = Mono.cooldownEnd(svc, closed)
            if (now < until) return "Social apps are on cooldown" to "You can open them again at ${Mono.hhmm(until)}"
            prefs.edit().remove(CLOSED).apply()
        }
        return null
    }

    private fun onForeground(pkg: String) {
        if (promptPkg != null && pkg != promptPkg) dismissPrompt(false)
        if (timeUp != null && pkg != svc.packageName && !Mono.isSocial(pkg)) dismissTimeUp()
        val was = active
        tick()
        if (!on() || !Mono.isSocial(pkg)) return
        val b = blocked(pkg)
        if (b != null) {
            dismissPrompt(false)
            evict(pkg)
            showCard(b.first, b.second)
            return
        }
        if (hasSession(pkg)) {
            // Back in an app with time left: no question, just how much is left.
            if (was != pkg && prefs.getLong(CLOSE, 0) == 0L) {
                val m = ((remaining() + 59_999) / 60_000).coerceAtLeast(1)
                showCard("$m min left on social apps", "Shared by all social apps. Only time in them counts")
            }
            return
        }
        if (promptPkg == pkg) return
        showPrompt(pkg)
    }

    /** A social app went into a floating window. It may only stay there with time on the clock. */
    private fun onPip(pkg: String) {
        tick()
        if (!on()) return
        val b = blocked(pkg)
        if (b != null) { evict(pkg); showCard(b.first, b.second); return }
        // On the sentence screen before opening: just keep it quiet, don't bring it back.
        if (!hasSession(pkg) && fg == svc.packageName && fgClass == ExtendActivity::class.java.name) {
            pauseMedia(pkg)
            return
        }
        // No session (for example "never mind" while a video played): bring it back to ask.
        // Right after "never mind" it only gets paused, so it can't bounce back and forth.
        if (!hasSession(pkg)) {
            if (SystemClock.elapsedRealtime() - lastNeverMind < 5000) pauseMedia(pkg) else evict(pkg)
        }
    }

    // ---------- Counting time in the app ----------

    private fun currentActive(): String? {
        // With the screen off or locked nothing is in view, even if the app is still "on top".
        // Before 1.63 the time kept running here (reported Dec 31).
        if (!power.isInteractive || keyguard.isKeyguardLocked) return null
        val f = fg
        if (f != null && Mono.isSocial(f)) return f
        val p = pip
        if (p != null && Mono.isSocial(p)) return p
        return null
    }

    /** Takes the time since [activeSince] off the session of the app being counted. */
    private fun commit() {
        val a = active ?: return
        val p = prefs
        if (p.contains(LEFT) && p.getLong(CLOSE, 0) == 0L) {
            val left = p.getLong(LEFT, 0) - (now - activeSince)
            p.edit().putLong(LEFT, left).apply()
        }
        activeSince = now
    }

    private fun updateActive() {
        val a = currentActive()
        if (a == active) return
        commit()
        active = a
        activeSince = now
    }

    private fun remaining(): Long {
        val left = prefs.getLong(LEFT, 0)
        return if (active != null) left - (now - activeSince) else left
    }

    /** Moves every running session forward: time's up, closing, cooldown, focus hours. */
    private fun tick() {
        h.removeCallbacks(tickR)
        Mono.applyGray(svc)
        val p = prefs
        if (!on()) {
            p.edit().remove(LEFT).remove(SDAY).remove(CLOSE).remove(CLOSED).apply()
            nm.cancel(NID)
            active = null
            return
        }
        // The floating window is looked up again here: an event about it can be missed.
        pip = findPip()
        updateActive()
        val today = Mono.startOfDay(now)
        var next = Long.MAX_VALUE
        // One session shared by all social apps: time on any of them comes off the same pool.
        val cur = active
        val closeAt = p.getLong(CLOSE, 0)
        if (closeAt > 0) {
            val inExtend = fg == svc.packageName && fgClass == ExtendActivity::class.java.name
            when {
                now >= closeAt -> {
                    finish(closeAt)
                    if (cur != null) {
                        evict(cur)
                        showCard("Time's up on social apps", "You can open them again at ${Mono.hhmm(Mono.cooldownEnd(svc, closeAt))}")
                    }
                }
                // Left the social apps during the last 5 minutes: it counts as closed now.
                cur == null && !inExtend -> finish(now)
                else -> next = minOf(next, closeAt)
            }
        } else if (p.contains(LEFT)) {
            if (p.getLong(SDAY, today) != today && cur == null) {
                p.edit().remove(LEFT).remove(SDAY).apply()
            } else if (cur != null) {
                val rem = remaining()
                if (rem <= 0) {
                    commit()
                    p.edit().putLong(CLOSE, now + grace).apply()
                    notifyTimeUp(cur)
                    showTimeUp(cur)
                    next = minOf(next, now + grace)
                } else next = minOf(next, now + rem)
            }
        }
        // An app that may not be open (cooldown, focus hours) is sent away again every 2 seconds
        // for as long as it is still on screen or in a floating window.
        // Gives up the 2-second rechecks after about a minute, so a wrong guess can't loop forever.
        if (stillThere()) {
            if (++sendTries <= 30) next = minOf(next, now + 2_000L)
        } else sendTries = 0
        // Focus hours can start while a social app is open, and the screen color follows them.
        val a = active
        if (a != null) {
            val f = Mono.focusNow(svc)
            if (f != null) {
                evict(a)
                showCard("Focus hours", "Social apps open again at ${Mono.hhmm(f.endAfter(now))}")
            }
            next = minOf(next, now + 30_000L)
        }
        if (Mono.focusOn(svc) || p.getBoolean("gray_by_mono", false)) next = minOf(next, now + 30_000L)
        if (next != Long.MAX_VALUE) h.postDelayed(tickR, (next - now).coerceIn(500L, 30_000L))
    }

    /** Sends away a social app that shouldn't be open now. True while one is still there. */
    private fun stillThere(): Boolean {
        val onSentence = fg == svc.packageName && fgClass == ExtendActivity::class.java.name
        var found = false
        for (s in listOfNotNull(fg?.takeIf { Mono.isSocial(it) }, pip).distinct()) {
            val noSession = s == pip && s != fg && !hasSession(s) && promptPkg == null && !onSentence &&
                SystemClock.elapsedRealtime() - lastNeverMind >= 5000
            if (blocked(s) != null || noSession) {
                evict(s)
                found = true
            }
        }
        return found
    }

    /** Ends the shared session; the cooldown, for all social apps, counts from [at]. */
    private fun finish(at: Long) {
        History.bump(svc, History.COOLDOWN)
        prefs.edit().remove(LEFT).remove(SDAY).remove(CLOSE).putLong(CLOSED, at).apply()
        nm.cancel(NID)
        dismissTimeUp()
    }

    @Suppress("UNUSED_PARAMETER")
    private fun startSession(pkg: String, minutes: Int) {
        prefs.edit().putLong(LEFT, minutes * 60_000L).putLong(SDAY, Mono.startOfDay(now))
            .remove(CLOSE).remove(CLOSED).apply()
        Mono.countOpen(svc)
        active = null
        tick()
    }

    // ---------- Sending an app away ----------

    /**
     * Pauses its video first, so it doesn't jump into a floating window on the way out.
     * A floating window is brought back to full screen, where the usual rules send it home.
     */
    private fun evict(pkg: String) {
        // No ignore window: a floating window can open right after the app is sent home, and
        // it has to be caught too. tick() repeats this every 2 seconds while the app is still there.
        pauseMedia(pkg)
        if (fg == pkg) {
            h.postDelayed({ goHome() }, 250)
        } else if (pip == pkg) {
            h.postDelayed({
                val i = svc.packageManager.getLaunchIntentForPackage(pkg)
                if (i != null) try { svc.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            }, 250)
        }
    }

    private fun pauseMedia(pkg: String) {
        var done = false
        if (Mono.hasListener(svc)) try {
            val msm = svc.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            for (c in msm.getActiveSessions(ComponentName(svc, MediaListener::class.java))) {
                if (c.packageName == pkg) { c.transportControls.pause(); done = true }
            }
        } catch (_: Exception) {}
        if (!done && am.isMusicActive) try {
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE))
        } catch (_: Exception) {}
    }

    private fun goHome() = svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)

    // ---------- Notification ----------


    private fun notifyTimeUp(pkg: String) {
        try {
            if (nm.getNotificationChannel("limits") == null) {
                nm.createNotificationChannel(NotificationChannel("limits", "Social app timer", NotificationManager.IMPORTANCE_HIGH))
            }
            // A countdown timer to the moment the app closes, shown by Android itself.
            val closeAt = prefs.getLong(CLOSE, 0).takeIf { it > 0 } ?: (now + grace)
            val n = Notification.Builder(svc, "limits")
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Time's up on social apps")
                .setContentText("${name(pkg)} and the other social apps close when the timer ends.")
                .setColor(Color.WHITE)
                .setWhen(closeAt)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setTimeoutAfter((closeAt - now).coerceAtLeast(1000L))
                .setAutoCancel(true)
                .build()
            nm.notify(NID, n)
        } catch (_: Exception) {}
    }

    // ---------- Overlays ----------

    private fun navBarHeight(): Int {
        val id = svc.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (id > 0) svc.resources.getDimensionPixelSize(id) else 0
    }

    /**
     * Covers the whole screen, status bar and navigation bar areas included, so no touch
     * reaches the app behind (before, the bars' strips were left open and touches leaked through).
     */
    private fun overlayLp() = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    ).apply {
        if (Build.VERSION.SDK_INT >= 30) {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            fitInsetsTypes = 0
        } else {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    // While the pause is up, Mono holds the audio, so a video behind it stops. Apps like YouTube
    // carry on by themselves when Mono lets go after a time is picked.
    private var focus: AudioFocusRequest? = null

    private fun holdAudio() {
        if (focus != null) return
        try {
            val r = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                .setOnAudioFocusChangeListener { }
                .build()
            if (am.requestAudioFocus(r) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) focus = r
        } catch (_: Exception) {}
    }

    private fun releaseAudio() {
        val r = focus ?: return
        focus = null
        try { am.abandonAudioFocusRequest(r) } catch (_: Exception) {}
    }

    private fun sheetView(): LinearLayout = LinearLayout(svc).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        setPadding(ui.dp(28), ui.dp(14), ui.dp(28), ui.dp(26) + navBarHeight())
        background = GradientDrawable().apply {
            val r = ui.dpf(28f)
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            setColor(Color.BLACK)
            setStroke(ui.dp(1), Color.rgb(42, 42, 42))
        }
        val handle = View(svc).apply {
            background = GradientDrawable().apply { cornerRadius = ui.dpf(2f); setColor(Color.rgb(58, 58, 58)) }
        }
        addView(handle, LinearLayout.LayoutParams(ui.dp(36), ui.dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL })
    }

    private fun wrapLp(top: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(top) }
    private fun matchLp(top: Int) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(top) }

    /** A root that turns the back key into [onBack]. */
    private fun backRoot(onBack: () -> Unit) = object : FrameLayout(svc) {
        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.action == KeyEvent.ACTION_UP) onBack()
                return true
            }
            return super.dispatchKeyEvent(event)
        }
    }

    // ---------- Pause, then "How long are you staying?" ----------

    private fun showPrompt(pkg: String) {
        dismissPrompt(false)
        promptPkg = pkg
        // From the second social session of the day, a sentence is typed before the app opens.
        val opens = Mono.opensToday(svc)
        val gate = opens >= Mono.FREE_OPENS
        History.bump(svc, History.PAUSE)
        val root = backRoot { neverMind() }
        // Every touch stops here; nothing behind the pause can be used.
        root.isClickable = true
        root.isFocusable = true
        holdAudio()
        val dimView = View(svc).apply {
            setBackgroundColor(Color.BLACK)
            alpha = 0f
            isClickable = true
        }
        root.addView(dimView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Stage 1: five seconds to breathe.
        val pause = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val breath = BreathCircle(svc)
        pause.addView(breath, LinearLayout.LayoutParams(ui.dp(190), ui.dp(190)))
        val breatheText = if (Mono.roastOn(svc)) "breathe. or don't, we don't care." else "Breathe in, breathe out."
        pause.addView(ui.tv(breatheText, 15f, ui.gray, ui.semi).apply { gravity = Gravity.CENTER }, wrapLp(30))
        root.addView(pause, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        val why = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(ui.dp(40), 0, ui.dp(40), ui.dp(34) + navBarHeight())
        }
        val whyText = if (gate) "Social session number ${opens + 1} today. After the pause, type a sentence to open ${name(pkg)}."
            else "A short pause before ${name(pkg)}, so opening it is a choice and not a reflex."
        why.addView(ui.tv(whyText, 13f, ui.dim, ui.light).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.25f)
        })
        why.addView(ui.tv("never mind", 15f, ui.gray, ui.semi).apply {
            gravity = Gravity.CENTER
            setPadding(ui.dp(20), ui.dp(16), ui.dp(20), ui.dp(4))
            setOnClickListener { neverMind() }
        }, wrapLp(6))
        root.addView(why, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        // Stage 2: the sheet.
        val sheet = sheetView()
        sheet.addView(ui.tv(name(pkg).uppercase(), 11f, ui.gray).apply { letterSpacing = 0.25f }, wrapLp(20))
        sheet.addView(ui.tv("How long are you staying?", 25f, ui.white), wrapLp(4))
        sheet.addView(ui.tv("Only time in the app counts.", 13f, ui.dim, ui.light), wrapLp(4))
        val row = LinearLayout(svc).apply { orientation = LinearLayout.HORIZONTAL }
        val chips = mutableListOf<View>()
        listOf(10, 20, 40).forEachIndexed { i, m ->
            val chip = LinearLayout(svc).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(0, ui.dp(14), 0, ui.dp(12))
                background = ui.pillBg(false, 18)
                addView(ui.tv("$m", 28f, ui.white).apply { gravity = Gravity.CENTER })
                addView(ui.tv("MIN", 10f, ui.gray).apply { letterSpacing = 0.2f; gravity = Gravity.CENTER })
                setOnClickListener {
                    background = ui.pillBg(true, 18)
                    for (k in 0 until childCount) (getChildAt(k) as? TextView)?.setTextColor(Color.BLACK)
                    startSession(pkg, m)
                    dismissPrompt(true)
                }
            }
            row.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) leftMargin = ui.dp(10)
            })
            chips += chip
        }
        sheet.addView(row, matchLp(22))
        val never = ui.tv("never mind", 15f, ui.gray, ui.semi).apply {
            gravity = Gravity.CENTER
            setPadding(0, ui.dp(16), 0, ui.dp(4))
            setOnClickListener { neverMind() }
        }
        sheet.addView(never, matchLp(8))
        root.addView(sheet, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        try { wm.addView(root, overlayLp()) } catch (_: Exception) { promptPkg = null; releaseAudio(); return }
        prompt = root
        root.tag = arrayOf(dimView, sheet)

        sheet.visibility = View.INVISIBLE
        never.alpha = 0f
        chips.forEach { it.alpha = 0f }
        pause.alpha = 0f
        why.alpha = 0f
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                root.viewTreeObserver.removeOnPreDrawListener(this)
                dimView.animate().alpha(0.94f).setDuration(260).start()
                pause.animate().alpha(1f).setDuration(300).start()
                why.animate().alpha(1f).setStartDelay(200).setDuration(300).start()
                breath.run(5000) {
                    if (prompt !== root) return@run
                    if (gate) { openWithSentence(pkg, opens + 1); return@run }
                    pause.animate().alpha(0f).scaleX(0.9f).scaleY(0.9f).setDuration(220).start()
                    why.animate().alpha(0f).setStartDelay(0).setDuration(180).start()
                    dimView.animate().alpha(0.6f).setDuration(300).start()
                    sheet.translationY = sheet.height.toFloat()
                    sheet.visibility = View.VISIBLE
                    sheet.animate().translationY(0f).setStartDelay(120).setDuration(320).setInterpolator(DecelerateInterpolator(2f)).start()
                    chips.forEachIndexed { i, c ->
                        c.translationY = ui.dpf(18f)
                        c.scaleX = 0.92f; c.scaleY = 0.92f
                        c.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                            .setStartDelay(270L + i * 70L).setDuration(300)
                            .setInterpolator(OvershootInterpolator(1.4f)).start()
                    }
                    never.animate().alpha(1f).setStartDelay(500).setDuration(220).start()
                }
                return true
            }
        })
    }

    /** Hands over to the typing screen; the app opens from there once the sentence is typed. */
    private fun openWithSentence(pkg: String, n: Int) {
        pauseMedia(pkg)
        dismissPrompt(true)
        try {
            svc.startActivity(Intent(svc, ExtendActivity::class.java)
                .putExtra("pkg", pkg)
                .putExtra("open", true)
                .putExtra("n", n)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        } catch (_: Exception) { goHome() }
    }

    private fun neverMind() {
        lastNeverMind = SystemClock.elapsedRealtime()
        History.bump(svc, History.NEVER_MIND)
        val pkg = promptPkg
        dismissPrompt(true)
        if (pkg != null) evict(pkg) else goHome()
    }

    private fun dismissPrompt(animate: Boolean) {
        releaseAudio()
        val root = prompt ?: return
        prompt = null
        promptPkg = null
        @Suppress("UNCHECKED_CAST")
        val parts = root.tag as? Array<View>
        if (!animate || parts == null) {
            try { wm.removeView(root) } catch (_: Exception) {}
            return
        }
        root.animate().alpha(0f).setDuration(240).withEndAction { try { wm.removeView(root) } catch (_: Exception) {} }.start()
    }

    // ---------- Time's up ----------

    private fun showTimeUp(pkg: String) {
        dismissTimeUp()
        val root = backRoot { dismissTimeUp() }
        root.tag = pkg
        val dimView = View(svc).apply {
            setBackgroundColor(Color.BLACK)
            alpha = 0f
            setOnClickListener { dismissTimeUp() }
        }
        root.addView(dimView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val sheet = sheetView()
        sheet.addView(ui.tv(name(pkg).uppercase(), 11f, ui.gray).apply { letterSpacing = 0.25f }, wrapLp(20))
        sheet.addView(ui.tv("Time's up", 25f, ui.white), wrapLp(4))
        // A live countdown to the close, updated every second while the pop-up is up.
        val closeAt = prefs.getLong(CLOSE, 0).takeIf { it > 0 } ?: (now + grace)
        val timer = ui.tv(mmss(closeAt - now), 56f, ui.white).apply { letterSpacing = 0.02f }
        sheet.addView(timer, wrapLp(10))
        sheet.addView(ui.tv(
            if (Mono.roastOn(svc)) "5 minutes. then it's back to your actual life. scary, we know." else "until social apps close",
            15f, Color.rgb(185, 185, 185), ui.light).apply { setLineSpacing(0f, 1.2f) }, wrapLp(0))
        val countdown = object : Runnable {
            override fun run() {
                if (timeUp == null || timeUp?.tag != pkg) return
                timer.text = mmss(closeAt - System.currentTimeMillis())
                h.postDelayed(this, 1000L - System.currentTimeMillis() % 1000L)
            }
        }
        sheet.addView(ui.tv("Close now", 16f, Color.BLACK).apply {
            gravity = Gravity.CENTER
            setPadding(0, ui.dp(15), 0, ui.dp(15))
            background = ui.pillBg(true, 26)
            setOnClickListener {
                dismissTimeUp()
                finish(now)
                evict(pkg)
            }
        }, matchLp(26))
        sheet.addView(ui.tv("I need more time", 15f, ui.gray, ui.semi).apply {
            gravity = Gravity.CENTER
            setPadding(0, ui.dp(16), 0, ui.dp(4))
            setOnClickListener {
                dismissTimeUp()
                try {
                    svc.startActivity(Intent(svc, ExtendActivity::class.java)
                        .putExtra("pkg", pkg)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                } catch (_: Exception) {}
            }
        }, matchLp(6))
        root.addView(sheet, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        try { wm.addView(root, overlayLp()) } catch (_: Exception) { return }
        timeUp = root
        h.post(countdown)
        sheet.visibility = View.INVISIBLE
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                root.viewTreeObserver.removeOnPreDrawListener(this)
                dimView.animate().alpha(0.6f).setDuration(260).start()
                sheet.translationY = sheet.height.toFloat()
                sheet.visibility = View.VISIBLE
                sheet.animate().translationY(0f).setDuration(320).setInterpolator(DecelerateInterpolator(2f)).start()
                return true
            }
        })
    }

    private fun mmss(ms: Long): String {
        val s = ((ms + 999) / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    private fun dismissTimeUp() {
        val root = timeUp ?: return
        timeUp = null
        root.animate().alpha(0f).setDuration(200).withEndAction { try { wm.removeView(root) } catch (_: Exception) {} }.start()
    }

    // ---------- Small card at the bottom ----------

    private fun showCard(title: String, sub: String) {
        removeCard(false)
        val box = FrameLayout(svc)
        val c = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(22), ui.dp(16), ui.dp(22), ui.dp(16))
            background = GradientDrawable().apply {
                cornerRadius = ui.dpf(22f)
                setColor(Color.BLACK)
                setStroke(ui.dp(1), Color.rgb(70, 70, 70))
            }
            addView(ui.tv(title, 17f, ui.white))
            addView(ui.tv(sub, 13f, ui.gray, ui.semi))
        }
        box.addView(c, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(ui.dp(20), 0, ui.dp(20), ui.dp(28) + navBarHeight())
        })
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.BOTTOM }
        try { wm.addView(box, lp) } catch (_: Exception) { return }
        card = box
        c.alpha = 0f
        c.translationY = ui.dpf(40f)
        c.animate().alpha(1f).translationY(0f).setDuration(260).setInterpolator(DecelerateInterpolator()).start()
        h.postDelayed(hideCard, 3200)
    }

    private fun removeCard(animate: Boolean) {
        h.removeCallbacks(hideCard)
        val v = card ?: return
        card = null
        if (!animate) { try { wm.removeView(v) } catch (_: Exception) {}; return }
        val c = (v as FrameLayout).getChildAt(0)
        c.animate().alpha(0f).translationY(ui.dpf(40f)).setDuration(220)
            .withEndAction { try { wm.removeView(v) } catch (_: Exception) {} }.start()
    }
}

/** A ring that swells and settles once, with the seconds left in the middle. */
class BreathCircle(ctx: Context) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val sd = ctx.resources.displayMetrics.scaledDensity
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.rgb(120, 120, 120) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.rgb(28, 28, 28) }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = ctx.resources.getFont(R.font.assistant_bold)
    }
    private var t = 0f
    private var total = 5000L

    fun run(ms: Long, done: () -> Unit) {
        total = ms
        android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { t = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) = done()
            })
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val maxR = minOf(width, height) / 2f - 2 * d
        // In for the first half, out for the second.
        val k = if (t < 0.5f) t / 0.5f else 1f - (t - 0.5f) / 0.5f
        val ease = (1 - Math.cos(Math.PI * k).toFloat()) / 2f
        val r = maxR * (0.55f + 0.45f * ease)
        canvas.drawCircle(cx, cy, r, fill)
        ring.strokeWidth = 1.5f * d
        canvas.drawCircle(cx, cy, r, ring)
        val left = kotlin.math.ceil((1f - t) * total / 1000f).toInt().coerceAtLeast(1)
        txt.textSize = 44 * sd
        canvas.drawText("$left", cx, cy - (txt.descent() + txt.ascent()) / 2f, txt)
    }
}
