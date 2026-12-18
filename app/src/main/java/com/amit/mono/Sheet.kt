package com.amit.mono

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.LinearLayout

/**
 * Mono's own dialog: a black sheet that slides up from the bottom over a
 * dimmed (and, where the phone allows, blurred) screen. Replaces AlertDialog.
 */
class MonoSheet(private val act: Activity) {
    private val ui = Ui(act)
    private val dialog = Dialog(act, android.R.style.Theme_Translucent_NoTitleBar)
    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
    private val match = ViewGroup.LayoutParams.MATCH_PARENT
    private var closing = false

    val body: LinearLayout = LinearLayout(act).apply {
        orientation = LinearLayout.VERTICAL
        isClickable = true
        setPadding(ui.dp(28), ui.dp(14), ui.dp(28), ui.dp(24))
        background = GradientDrawable().apply {
            val r = ui.dpf(28f)
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
            setColor(Color.BLACK)
            setStroke(ui.dp(1), Color.rgb(42, 42, 42))
        }
        val handle = View(act).apply {
            background = GradientDrawable().apply { cornerRadius = ui.dpf(2f); setColor(Color.rgb(58, 58, 58)) }
        }
        addView(handle, LinearLayout.LayoutParams(ui.dp(36), ui.dp(4)).apply { gravity = Gravity.CENTER_HORIZONTAL })
    }

    private fun lp(top: Int) = LinearLayout.LayoutParams(match, wrap).apply { topMargin = ui.dp(top) }

    /** Small gray caps line, then the big white title. */
    fun title(big: String, small: String? = null): MonoSheet {
        if (small != null) body.addView(ui.tv(small.uppercase(), 11f, ui.gray).apply { letterSpacing = 0.25f }, lp(20))
        body.addView(ui.tv(big, 25f, ui.white), lp(if (small != null) 4 else 20))
        return this
    }

    fun text(msg: String): MonoSheet {
        body.addView(ui.tv(msg, 15f, Color.rgb(185, 185, 185), ui.light).apply { setLineSpacing(0f, 1.3f) }, lp(10))
        return this
    }

    /** A quieter footnote, for the "if it's greyed out" kind of tip. */
    fun hint(msg: String): MonoSheet {
        body.addView(ui.tv(msg, 12f, ui.dim, ui.light).apply { setLineSpacing(0f, 1.25f) }, lp(12))
        return this
    }

    fun view(v: View, top: Int = 18): MonoSheet {
        body.addView(v, lp(top))
        return this
    }

    /** The one white button. */
    fun primary(label: String, onTap: () -> Unit): MonoSheet {
        val b = ui.tv(label, 16f, Color.BLACK).apply {
            gravity = Gravity.CENTER
            setPadding(0, ui.dp(15), 0, ui.dp(15))
            background = ui.pillBg(true, 26)
            setOnClickListener { close(onTap) }
        }
        body.addView(b, lp(26))
        return this
    }

    /** Quiet gray text buttons under the main one. */
    fun quiet(vararg actions: Pair<String, () -> Unit>): MonoSheet {
        val row = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
        for ((label, onTap) in actions) {
            row.addView(ui.tv(label, 15f, ui.gray, ui.semi).apply {
                gravity = Gravity.CENTER
                setPadding(0, ui.dp(14), 0, ui.dp(4))
                setOnClickListener { close(onTap) }
            }, LinearLayout.LayoutParams(0, wrap, 1f))
        }
        body.addView(row, lp(6))
        return this
    }

    /** A plain list row, for menus. */
    private var items = 0
    fun item(label: String, onTap: () -> Unit): MonoSheet {
        if (items++ > 0) {
            body.addView(View(act).apply { setBackgroundColor(Color.rgb(34, 34, 34)) },
                LinearLayout.LayoutParams(match, 1))
        }
        body.addView(ui.tv(label, 18f, ui.white, ui.semi).apply {
            setPadding(0, ui.dp(15), 0, ui.dp(15))
            setOnClickListener { close(onTap) }
        }, lp(if (items == 1) 14 else 0))
        return this
    }

    fun show(): MonoSheet {
        dialog.setContentView(body)
        dialog.setCanceledOnTouchOutside(true)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(match, wrap)
            setGravity(Gravity.BOTTOM)
            setWindowAnimations(0)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            var dim = 0.7f
            if (Build.VERSION.SDK_INT >= 31 && windowManager.isCrossWindowBlurEnabled) {
                addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                attributes = attributes.apply { blurBehindRadius = ui.dp(24) }
                dim = 0.55f
            }
            setDimAmount(dim)
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        body.alpha = 0f
        dialog.show()
        body.post {
            body.translationY = body.height.toFloat()
            body.alpha = 1f
            body.animate().translationY(0f).setDuration(260).setInterpolator(DecelerateInterpolator(2f)).start()
            // Buttons and rows settle in one after another.
            for (i in 1 until body.childCount) {
                val v = body.getChildAt(i)
                v.translationY = ui.dpf(14f)
                v.animate().translationY(0f).setStartDelay(40L + 25L * i).setDuration(320)
                    .setInterpolator(OvershootInterpolator(1.2f)).start()
            }
        }
        return this
    }

    fun close(after: () -> Unit = {}) {
        if (closing) return
        closing = true
        body.animate().translationY(body.height.toFloat()).setDuration(180)
            .setInterpolator(DecelerateInterpolator()).withEndAction {
                try { dialog.dismiss() } catch (_: Exception) {}
                after()
            }.start()
    }

    /** Explains a permission before Android's own screen. */
    companion object {
        fun ask(act: Activity, small: String, title: String, msg: String, hint: String? = null, go: () -> Unit) {
            MonoSheet(act).title(title, small).text(msg).apply { if (hint != null) hint(hint) }
                .primary("Continue", go).quiet("Not now" to {}).show()
        }
    }
}
