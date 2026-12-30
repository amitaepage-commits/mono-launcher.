package com.amit.mono

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.ActionMode
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * More time on a social app costs a sentence, typed out by hand.
 * From the second social session of the day, starting one costs a sentence too ("open" mode).
 * The sentence is picked at random each time (from the roasts when Roast mode is on).
 */
class ExtendActivity : Activity() {

    private lateinit var ui: Ui
    private lateinit var pkg: String
    private lateinit var line: Mono.Line
    private var minutes = 10
    private var open = false
    private lateinit var go: TextView
    private lateinit var input: EditText

    private val match = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        pkg = intent.getStringExtra("pkg") ?: run { finish(); return }
        open = intent.getBooleanExtra("open", false)
        val prefs = Mono.prefs(this)
        // Keep the same sentence if the screen is rebuilt (rotation, coming back to it).
        val saved = savedInstanceState?.getInt("line", -1) ?: -1
        val list = Mono.lines(this)
        val idx = if (saved in list.indices) saved else Mono.pickLineIndex(this, list)
        line = list[idx]
        intent.putExtra("line_idx", idx)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.BLACK)
            fitsSystemWindows = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(28), ui.dp(64), ui.dp(28), ui.dp(40))
        }
        scroll.addView(col, FrameLayout.LayoutParams(match, wrap))
        setContentView(scroll)

        val name = Mono.SOCIAL[pkg] ?: pkg
        col.addView(ui.header(name.uppercase()))
        col.addView(ui.tv(if (open) "Type this to open it" else "Type this to stay longer", 28f, ui.white), lp(6))
        if (open) {
            val n = intent.getIntExtra("n", Mono.opensToday(this) + 1)
            col.addView(ui.tv("Social session number $n today. Only the first one each day opens without a sentence.", 13f, ui.dim, ui.light), lp(6))
        }

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ui.dp(18), ui.dp(16), ui.dp(18), ui.dp(18))
            background = GradientDrawable().apply {
                cornerRadius = ui.dpf(18f)
                setColor(Color.rgb(16, 16, 16))
                setStroke(ui.dp(1), Color.rgb(42, 42, 42))
            }
        }
        line.note?.let { box.addView(ui.tv(it, 11f, ui.dim, ui.light)) }
        box.addView(ui.tv(line.shown, 20f, ui.white, ui.semi).apply { setLineSpacing(0f, 1.2f) })
        col.addView(box, lp(24))

        input = EditText(this).apply {
            setTextColor(Color.WHITE)
            setHintTextColor(ui.dark)
            hint = "Type it here"
            textSize = 18f
            typeface = ui.semi
            setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14))
            background = GradientDrawable().apply { cornerRadius = ui.dpf(16f); setStroke(ui.dp(1), ui.line) }
            // Typed by hand: no suggestions, no paste.
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            isLongClickable = false
            setTextIsSelectable(false)
            customSelectionActionModeCallback = noMenu
            customInsertionActionModeCallback = noMenu
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { style() }
            })
        }
        col.addView(input, lp(14))

        col.addView(ui.header(if (open) "HOW LONG" else "HOW MUCH MORE"), lp(28))
        val opts = if (open) listOf(10, 20, 40) else listOf(5, 10, 20)
        rebuildChips(col, opts)

        go = ui.tv(goText(), 16f, Color.BLACK).apply {
            gravity = Gravity.CENTER
            setPadding(0, ui.dp(15), 0, ui.dp(15))
            setOnClickListener { extend() }
        }
        col.addView(go, lp(30))
        col.addView(ui.tv(if (open) "never mind" else "Close $name", 15f, ui.gray, ui.semi).apply {
            gravity = Gravity.CENTER
            setPadding(0, ui.dp(16), 0, ui.dp(4))
            setOnClickListener { closeApp() }
        }, lp(6))
        style()
        input.postDelayed({
            input.requestFocus()
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(input, 0)
        }, 250)
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putInt("line", intent.getIntExtra("line_idx", -1))
    }

    private var chipRow: View? = null

    private fun rebuildChips(col: LinearLayout, opts: List<Int>) {
        val idx = col.indexOfChild(chipRow).let { if (it < 0) col.childCount else it }
        chipRow?.let { col.removeView(it) }
        val row = ui.chipRows(opts.map { "$it MIN" }, opts.indexOf(minutes), 3) { i ->
            minutes = opts[i]
            rebuildChips(col, opts)
            style()
        }
        chipRow = row
        col.addView(row, idx, lp(12))
    }

    private val noMenu = object : ActionMode.Callback {
        override fun onCreateActionMode(mode: ActionMode?, menu: Menu?) = false
        override fun onPrepareActionMode(mode: ActionMode?, menu: Menu?) = false
        override fun onActionItemClicked(mode: ActionMode?, item: MenuItem?) = false
        override fun onDestroyActionMode(mode: ActionMode?) {}
    }

    private fun matches() = Mono.sameWords(input.text.toString(), line.typed)

    private fun style() {
        if (!::go.isInitialized) return
        val ok = matches()
        go.text = goText()
        go.setTextColor(if (ok) Color.BLACK else ui.dark)
        go.background = if (ok) ui.pillBg(true, 26) else GradientDrawable().apply {
            cornerRadius = ui.dpf(26f); setStroke(ui.dp(1), Color.rgb(42, 42, 42))
        }
    }

    private fun goText() = if (open) "Open for $minutes minutes" else "Stay $minutes more minutes"

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onBackPressed() {
        // Backing out of the sentence before opening means not opening.
        if (open) {
            closeApp()
        } else {
            super.onBackPressed()
        }
    }

    private fun extend() {
        if (!matches()) {
            input.animate().translationX(ui.dpf(10f)).setDuration(50).withEndAction {
                input.animate().translationX(-ui.dpf(8f)).setDuration(60).withEndAction {
                    input.animate().translationX(0f).setDuration(50).start()
                }.start()
            }.start()
            return
        }
        Mono.prefs(this).edit()
            .putLong(Mono.LEFT, minutes * 60_000L)
            .putLong(Mono.SDAY, Mono.startOfDay(System.currentTimeMillis()))
            .remove(Mono.CLOSE).remove(Mono.CLOSED)
            .apply()
        if (open) Mono.countOpen(this)
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).cancel(Mono.LIMIT_NID)
        hideKeyboard()
        packageManager.getLaunchIntentForPackage(pkg)?.let {
            try { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
        }
        finish()
    }

    private fun closeApp() {
        val p = Mono.prefs(this)
        // Backing out of the sentence before opening counts as a "never mind".
        if (open) History.bump(this, History.NEVER_MIND)
        if (p.getLong(Mono.CLOSE, 0) > 0) {
            History.bump(this, History.COOLDOWN)
            p.edit().remove(Mono.LEFT).remove(Mono.SDAY).remove(Mono.CLOSE)
                .putLong(Mono.CLOSED, System.currentTimeMillis()).apply()
        }
        hideKeyboard()
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    private fun hideKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
    }

    private fun lp(top: Int) = LinearLayout.LayoutParams(match, wrap).apply { topMargin = ui.dp(top) }
}
