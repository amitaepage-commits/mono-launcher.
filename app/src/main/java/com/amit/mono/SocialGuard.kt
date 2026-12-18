package com.amit.mono

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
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
 * (from the home screen, a notification or recents), closes it when time is up
 * and blocks it during the cooldown. Runs inside the Mono volume accessibility service.
 *
 * State per app, in prefs:
 *  end_<pkg>    chosen time is up at this moment
 *  close_<pkg>  set when time ran out with the app open: it closes at this moment (5 min later)
 *  closed_<pkg> when it closed; the cooldown is counted from here with the current setting
 */
class SocialGuard(private val svc: AccessibilityService) {

    private val ui = Ui(svc)
    private val wm = svc.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val nm = svc.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private val h = Handler(Looper.getMainLooper())
    private val prefs get() = Mono.prefs(svc)
    private val grace = 5 * 60_000L

    private var fg: String? = null
    private var prompt: View? = null
    private var promptPkg: String? = null
    private var card: View? = null
    private val activities = HashMap<String, Boolean>()
    private val tickR = Runnable { tick() }
    private val hideCard = Runnable { removeCard(true) }

    private val now get() = System.currentTimeMillis()

    fun start() = tick()

    fun destroy() {
        h.removeCallbacksAndMessages(null)
        prompt?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        card?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        prompt = null; promptPkg = null; card = null
    }

    fun onEvent(e: AccessibilityEvent) {
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = e.packageName?.toString() ?: return
        val cls = e.className?.toString() ?: return
        // Only real screens count; keyboards, the notification shade and overlays don't.
        if (!isActivity(pkg, cls)) return
        fg = pkg
        onForeground(pkg)
    }

    private fun isActivity(pkg: String, cls: String): Boolean = activities.getOrPut("$pkg/$cls") {
        try {
            @Suppress("DEPRECATION")
            svc.packageManager.getActivityInfo(ComponentName(pkg, cls), 0)
            true
        } catch (_: Exception) { false }
    }

    private fun on() = prefs.getBoolean("social_on", true)

    private fun name(pkg: String) = Mono.SOCIAL[pkg] ?: pkg

    private fun onForeground(pkg: String) {
        if (promptPkg != null && pkg != promptPkg) dismissPrompt(false)
        tick()
        if (!on() || !Mono.isSocial(pkg)) return
        val p = prefs
        val closed = p.getLong("closed_$pkg", 0)
        if (closed > 0) {
            val until = Mono.cooldownEnd(svc, closed)
            if (now < until) {
                goHome()
                showCard("${name(pkg)} is on cooldown", "You can open it again at ${Mono.hhmm(until)}")
                return
            }
            p.edit().remove("closed_$pkg").apply()
        }
        if (p.getLong("end_$pkg", 0) > now || p.getLong("close_$pkg", 0) > now) return
        if (promptPkg == pkg) return
        showPrompt(pkg)
    }

    /** Moves every running session forward: time's up warning, closing, cooldown. */
    private fun tick() {
        h.removeCallbacks(tickR)
        val p = prefs
        if (!on()) {
            val e = p.edit()
            for (pkg in Mono.SOCIAL.keys) {
                e.remove("end_$pkg").remove("close_$pkg").remove("closed_$pkg")
                nm.cancel(nid(pkg))
            }
            e.apply()
            return
        }
        var next = Long.MAX_VALUE
        for (pkg in Mono.SOCIAL.keys) {
            val end = p.getLong("end_$pkg", 0)
            if (end == 0L) continue
            val closeAt = p.getLong("close_$pkg", 0)
            if (closeAt == 0L) {
                if (now < end) { next = minOf(next, end); continue }
                if (fg == pkg) {
                    p.edit().putLong("close_$pkg", now + grace).apply()
                    notifyTimeUp(pkg)
                    next = minOf(next, now + grace)
                } else finish(pkg, end)
            } else {
                if (now < closeAt) { next = minOf(next, closeAt); continue }
                finish(pkg, closeAt)
                if (fg == pkg) {
                    goHome()
                    showCard("Time's up on ${name(pkg)}", "You can open it again at ${Mono.hhmm(Mono.cooldownEnd(svc, closeAt))}")
                }
            }
        }
        if (next != Long.MAX_VALUE) h.postDelayed(tickR, (next - now).coerceIn(500L, 30_000L))
    }

    private fun finish(pkg: String, at: Long) {
        prefs.edit().remove("end_$pkg").remove("close_$pkg").putLong("closed_$pkg", at).apply()
        nm.cancel(nid(pkg))
    }

    private fun start(pkg: String, minutes: Int) {
        prefs.edit().putLong("end_$pkg", now + minutes * 60_000L)
            .remove("close_$pkg").remove("closed_$pkg").apply()
        tick()
    }

    private fun goHome() = svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME)

    // ---------- Notification ----------

    private fun nid(pkg: String) = 2000 + (pkg.hashCode() and 0xfff)

    private fun notifyTimeUp(pkg: String) {
        try {
            if (nm.getNotificationChannel("limits") == null) {
                nm.createNotificationChannel(NotificationChannel("limits", "Social app timer", NotificationManager.IMPORTANCE_HIGH))
            }
            val n = Notification.Builder(svc, "limits")
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Time's up on ${name(pkg)}")
                .setContentText("It closes in 5 minutes.")
                .setColor(Color.WHITE)
                .setAutoCancel(true)
                .build()
            nm.notify(nid(pkg), n)
        } catch (_: Exception) {}
    }

    // ---------- "How long are you staying?" ----------

    private fun navBarHeight(): Int {
        val id = svc.resources.getIdentifier("navigation_bar_height", "dimen", "android")
        return if (id > 0) svc.resources.getDimensionPixelSize(id) else 0
    }

    private fun showPrompt(pkg: String) {
        dismissPrompt(false)
        promptPkg = pkg
        val root = object : FrameLayout(svc) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.action == KeyEvent.ACTION_UP) neverMind()
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }
        val dimView = View(svc).apply {
            setBackgroundColor(Color.BLACK)
            alpha = 0f
            isClickable = true
        }
        root.addView(dimView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val sheet = LinearLayout(svc).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            setPadding(ui.dp(28), ui.dp(14), ui.dp(28), ui.dp(26) + navBarHeight())
            background = GradientDrawable().apply {
                val r = ui.dpf(28f)
                cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
                setColor(Color.BLACK)
                setStroke(ui.dp(1), Color.rgb(42, 42, 42))
            }
        }
        val handle = View(svc).apply {
            background = GradientDrawable().apply { cornerRadius = ui.dpf(2f); setColor(Color.rgb(58, 58, 58)) }
        }
        sheet.addView(handle, LinearLayout.LayoutParams(ui.dp(36), ui.dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL })
        sheet.addView(ui.tv(name(pkg).uppercase(), 11f, ui.gray).apply { letterSpacing = 0.25f },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(20) })
        sheet.addView(ui.tv("How long are you staying?", 25f, ui.white),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(4) })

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
                    start(pkg, m)
                    dismissPrompt(true)
                }
            }
            row.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (i > 0) leftMargin = ui.dp(10)
            })
            chips += chip
        }
        sheet.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(24) })

        val never = ui.tv("never mind", 15f, ui.gray, ui.semi).apply {
            gravity = Gravity.CENTER
            setPadding(0, ui.dp(16), 0, ui.dp(4))
            setOnClickListener { neverMind() }
        }
        sheet.addView(never, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = ui.dp(8) })

        root.addView(sheet, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        try { wm.addView(root, lp) } catch (_: Exception) { promptPkg = null; return }
        prompt = root
        root.tag = arrayOf(dimView, sheet)

        sheet.visibility = View.INVISIBLE
        never.alpha = 0f
        chips.forEach { it.alpha = 0f }
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                root.viewTreeObserver.removeOnPreDrawListener(this)
                dimView.animate().alpha(0.6f).setDuration(260).start()
                sheet.translationY = sheet.height.toFloat()
                sheet.visibility = View.VISIBLE
                sheet.animate().translationY(0f).setDuration(320).setInterpolator(DecelerateInterpolator(2f)).start()
                chips.forEachIndexed { i, c ->
                    c.translationY = ui.dpf(18f)
                    c.scaleX = 0.92f; c.scaleY = 0.92f
                    c.animate().alpha(1f).translationY(0f).scaleX(1f).scaleY(1f)
                        .setStartDelay(150L + i * 70L).setDuration(300)
                        .setInterpolator(OvershootInterpolator(1.4f)).start()
                }
                never.animate().alpha(1f).setStartDelay(380).setDuration(220).start()
                return true
            }
        })
    }

    private fun neverMind() {
        dismissPrompt(true)
        goHome()
    }

    private fun dismissPrompt(animate: Boolean) {
        val root = prompt ?: return
        prompt = null
        promptPkg = null
        @Suppress("UNCHECKED_CAST")
        val parts = root.tag as? Array<View>
        if (!animate || parts == null) {
            try { wm.removeView(root) } catch (_: Exception) {}
            return
        }
        val (dimView, sheet) = parts
        dimView.animate().alpha(0f).setStartDelay(0).setDuration(220).start()
        sheet.animate().translationY(sheet.height.toFloat()).setStartDelay(0).setDuration(240)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction { try { wm.removeView(root) } catch (_: Exception) {} }
            .start()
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
