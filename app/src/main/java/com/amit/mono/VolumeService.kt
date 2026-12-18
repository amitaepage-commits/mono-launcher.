package com.amit.mono

import android.accessibilityservice.AccessibilityService
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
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
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt

class VolumeService : AccessibilityService() {

    private val media = AudioManager.STREAM_MUSIC
    private val allStreams = linkedMapOf(
        AudioManager.STREAM_SYSTEM to "SYSTEM",
        AudioManager.STREAM_NOTIFICATION to "NOTIF",
        AudioManager.STREAM_RING to "RING",
        AudioManager.STREAM_MUSIC to "MEDIA"
    )

    private data class Brand(val name: String, val maxSpl: Int, val words: List<String>)

    private val brands = listOf(
        Brand("APPLE", 100, listOf("airpods", "beats")),
        Brand("SONY", 100, listOf("sony", "wh-1000", "wf-1000")),
        Brand("BOSE", 98, listOf("bose", "quietcomfort")),
        Brand("GALAXY BUDS", 98, listOf("galaxy buds", "buds3", "buds2", "buds fe", "buds pro", "buds live")),
        Brand("JBL", 102, listOf("jbl")),
        Brand("SKULLCANDY", 103, listOf("skullcandy"))
    )
    private val speakerWords = listOf("speaker", "flip", "charge", "boom", "soundlink", "soundcore", "go ")
    private val btTypes = setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER
    )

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
    private var slideAnim: ValueAnimator? = null
    private var backdropAnim: ValueAnimator? = null

    private val offX get() = -dp(60)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).roundToInt()

    private val font: Typeface by lazy { resources.getFont(R.font.assistant_bold) }

    override fun onServiceConnected() {
        super.onServiceConnected()
        am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code != KeyEvent.KEYCODE_VOLUME_UP && code != KeyEvent.KEYCODE_VOLUME_DOWN) return false
        val mode = am.mode
        if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
        ) return false
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (closing && expanded) return true
            val dir = if (code == KeyEvent.KEYCODE_VOLUME_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
            am.adjustStreamVolume(media, dir, 0)
            show()
        }
        return true
    }

    // ---------- Panel ----------

    private fun show() {
        handler.removeCallbacks(hide)
        if (panel == null) {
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
        val bar = Bar(this, media).apply { onTap = { expand() } }
        bars[media] = bar
        root.addView(bar, LinearLayout.LayoutParams(dp(38), dp(150)))
        compactRoot = bar

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            x = offX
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
        val root = FrameLayout(this).apply { setOnClickListener { removePanel() } }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
        }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for ((stream, name) in allStreams) {
            val c = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            val bar = Bar(this, stream)
            bars[stream] = bar
            c.addView(bar, LinearLayout.LayoutParams(dp(50), dp(230)))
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
            c.addView(label, LinearLayout.LayoutParams(dp(70), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            })
            row.addView(c)
            columns += stream to c
        }
        col.addView(row)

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
        icon.progress = if (dndOn()) 1f else 0f
        styleDnd()
        col.addView(pill, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(26) })

        root.addView(col, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER
        ))
        content = col

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_DIM_BEHIND,
            PixelFormat.TRANSLUCENT
        ).apply {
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
            val sx = dp(38).toFloat() / dp(50)
            val sy = dp(150).toFloat() / dp(230)
            val dx = compactLoc[0] - loc[0] + (dp(38) - dp(50)) / 2f
            val dy = compactLoc[1] - loc[1] + (dp(150) - dp(230)) / 2f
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
                lp.dimAmount = 0.5f * f
                if (Build.VERSION.SDK_INT >= 31) lp.blurBehindRadius = (dp(30) * f).roundToInt()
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

    private fun styleDnd(on: Boolean = dndOn()) {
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
        val turnOn = !dndOn()
        nm.setInterruptionFilter(
            if (turnOn) NotificationManager.INTERRUPTION_FILTER_PRIORITY
            else NotificationManager.INTERRUPTION_FILTER_ALL
        )
        handler.removeCallbacks(hide)
        dndAnimating = true
        styleDnd(turnOn)
        dndIcon?.animateTo(if (turnOn) 1f else 0f) {
            dndAnimating = false
            handler.postDelayed({ morphOut() }, 120)
        }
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
            val sx = dp(38).toFloat() / dp(50)
            val sy = dp(150).toFloat() / dp(230)
            val dx = compactLoc[0] - loc[0] + (dp(38) - dp(50)) / 2f
            val dy = compactLoc[1] - loc[1] + (dp(150) - dp(230)) / 2f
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
        mediaLabel = null
        dndText = null
        dndPill = null
        dndIcon = null
        dndAnimating = false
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
        try { am.setStreamVolume(s, v, 0) } catch (_: Exception) {}
        handler.removeCallbacks(hide)
        handler.postDelayed(hide, if (expanded) 4000 else 2500)
        refresh()
    }

    private fun refresh() {
        styleDnd()
        val dev = outputDevice()
        for ((s, bar) in bars) {
            val f = fraction(s)
            bar.fraction = f
            bar.text = if (s == media) mediaText(f, dev) else "${(f * 100).roundToInt()}"
            bar.invalidate()
        }
        mediaLabel?.text = when {
            dev == null -> "MEDIA"
            dev.second != null && dev.third -> "${dev.second!!.name} · 1 M"
            dev.second != null -> dev.second!!.name
            else -> "BLUETOOTH"
        }
    }

    // first = device name, second = known brand, third = is speaker
    private fun outputDevice(): Triple<String, Brand?, Boolean>? {
        val out = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type in btTypes } ?: return null
        val name = out.productName?.toString()?.lowercase() ?: ""
        val brand = brands.firstOrNull { b -> b.words.any { name.contains(it) } }
        val speaker = out.type == AudioDeviceInfo.TYPE_BLE_SPEAKER || speakerWords.any { name.contains(it) }
        return Triple(name, brand, speaker)
    }

    private fun dbfs(f: Float): Float {
        if (f <= 0f) return -96f
        return max(-96f, 20f * log10(f * f))
    }

    private fun mediaText(f: Float, dev: Triple<String, Brand?, Boolean>?): String {
        if (am.getStreamVolume(media) <= minVol(media) || f <= 0f) return "MUTE"
        val brand = dev?.second
        val maxSpl = when {
            brand != null && dev?.third == true -> 88
            brand != null -> brand.maxSpl
            dev != null && dev.third -> 88
            else -> null
        }
        return if (maxSpl != null) {
            val db = max(0f, maxSpl + dbfs(f)).roundToInt()
            if (brand != null) "≈$db\ndB" else "$db\ndB"
        } else "${(f * 100).roundToInt()}"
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
        }
        private val r = RectF()
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var downY = 0f
        private var dragging = false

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

            tp.textSize = w * 0.26f
            val lines = text.split("\n")
            val lh = tp.textSize * 1.1f
            var y = h - w * 0.45f - lh * (lines.size - 1)
            for (line in lines) {
                tp.color = if (y - tp.textSize / 2 > top) Color.BLACK else Color.WHITE
                canvas.drawText(line, w / 2f, y, tp)
                y += lh
            }
        }

        private fun setFrom(y: Float) {
            val f = 1f - (y / height).coerceIn(0f, 1f)
            setFraction(stream, f)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downY = e.y
                    dragging = false
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging && abs(e.y - downY) > slop) dragging = true
                    if (dragging) setFrom(e.y)
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging) {
                        val t = onTap
                        if (t != null) t() else setFrom(e.y)
                    }
                    dragging = false
                }
                MotionEvent.ACTION_CANCEL -> dragging = false
            }
            return true
        }
    }
}
