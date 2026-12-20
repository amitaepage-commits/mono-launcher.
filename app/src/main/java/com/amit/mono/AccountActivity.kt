package com.amit.mono

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.util.Patterns
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Settings › Account. Signing in is optional: Mono works the same without it.
 * Signed out: Google or email. Email accounts confirm by a link before they count.
 * Signed in: who you are, your user id (for premium), sign out, delete account.
 */
class AccountActivity : Activity() {

    private lateinit var ui: Ui
    private lateinit var col: LinearLayout
    private lateinit var scroll: ScrollView

    private var emailForm = false
    private var creating = false
    private var busy = false
    private var error: String? = null
    private var typedEmail = ""

    private val match = ViewGroup.LayoutParams.MATCH_PARENT
    private val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
    private val divider = Color.rgb(36, 36, 36)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = Ui(this)
        emailForm = savedInstanceState?.getBoolean("email_form") ?: false
        creating = savedInstanceState?.getBoolean("creating") ?: false
        typedEmail = savedInstanceState?.getString("email") ?: ""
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
        out.putBoolean("email_form", emailForm)
        out.putBoolean("creating", creating)
        out.putString("email", typedEmail)
    }

    override fun onResume() {
        super.onResume()
        render()
        // Back from the mail app: check whether the link was opened.
        val u = Account.user(this)
        if (u != null && !Account.verified(u)) Account.refresh { render() }
    }

    @Deprecated("Back closes the email form before leaving.")
    override fun onBackPressed() {
        if (emailForm && Account.user(this) == null) { emailForm = false; error = null; render() }
        else @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun render() {
        col.removeAllViews()
        title()
        val u = Account.user(this)
        when {
            !Account.ready(this) -> notSetUp()
            u == null && emailForm -> emailScreen()
            u == null -> signedOut()
            !Account.verified(u) -> verify(u.email ?: "")
            else -> signedIn()
        }
    }

    /** Runs an account action with the buttons dimmed, then shows its error, if any. */
    private fun perform(action: (Account.Done) -> Unit, after: () -> Unit = {}) {
        if (busy) return
        busy = true
        error = null
        render()
        action(Account.Done { err ->
            busy = false
            error = err?.takeIf { it.isNotEmpty() }
            if (err == null) after()
            if (!isFinishing && !isDestroyed) render()
        })
    }

    // ---------- Screens ----------

    private fun notSetUp() {
        col.addView(ui.tv("Accounts aren't switched on in this version of Mono yet.", 15f, ui.gray, ui.light).apply {
            setLineSpacing(0f, 1.3f)
        }, lp(top = 14))
    }

    private fun signedOut() {
        col.addView(ui.tv("Optional. Mono works the same without an account. Signed in, your settings and premium come with you to a new phone.",
            15f, ui.gray, ui.light).apply { setLineSpacing(0f, 1.3f) }, lp(top = 14))
        showError()
        if (Account.googleReady(this)) {
            col.addView(button("Continue with Google", filled = true) {
                perform({ Account.signInGoogle(this, it) })
            }, lp(top = 30))
        }
        col.addView(button("Continue with email", filled = !Account.googleReady(this)) {
            emailForm = true; error = null; render()
        }, lp(top = 12))
    }

    private fun emailScreen() {
        col.addView(ui.chipRows(listOf("SIGN IN", "NEW ACCOUNT"), if (creating) 1 else 0, 2) {
            creating = it == 1; error = null; render()
        }, lp(top = 22))

        val email = field("Email", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS).apply {
            setText(typedEmail)
        }
        val pass = field(if (creating) "Password, 8 or more characters" else "Password",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD).apply {
            imeOptions = EditorInfo.IME_ACTION_DONE
        }
        col.addView(email, lp(top = 22))
        col.addView(pass, lp(top = 10))
        showError()

        val go = {
            typedEmail = email.text.toString().trim()
            val pw = pass.text.toString()
            when {
                !Patterns.EMAIL_ADDRESS.matcher(typedEmail).matches() -> { error = "That email doesn't look right."; render() }
                creating && pw.length < 8 -> { error = "Use at least 8 characters."; render() }
                pw.isEmpty() -> { error = "Enter your password."; render() }
                creating -> perform({ Account.createEmail(this, typedEmail, pw, it) })
                else -> perform({ Account.signInEmail(this, typedEmail, pw, it) })
            }
        }
        pass.setOnEditorActionListener { _, id, _ -> if (id == EditorInfo.IME_ACTION_DONE) { go(); true } else false }
        col.addView(button(if (creating) "Create account" else "Sign in", filled = true) { go() }, lp(top = 26))

        if (!creating) col.addView(quiet("Forgot password?") {
            typedEmail = email.text.toString().trim()
            if (!Patterns.EMAIL_ADDRESS.matcher(typedEmail).matches()) { error = "Write your email first."; render() }
            else perform({ Account.resetPassword(typedEmail, it) }) {
                Toast.makeText(this, "Sent. Check $typedEmail", Toast.LENGTH_LONG).show()
            }
        }, lp(top = 8))
        if (creating) col.addView(ui.tv("We'll send a link to confirm the email is yours.", 12f, ui.dim, ui.light), lp(top = 12))
    }

    private fun verify(email: String) {
        col.addView(ui.tv("Check your email", 22f, ui.white, ui.semi), lp(top = 18))
        col.addView(ui.tv("We sent a link to $email. Open it, then come back here.", 15f, ui.gray, ui.light).apply {
            setLineSpacing(0f, 1.3f)
        }, lp(top = 8))
        showError()
        col.addView(button("I opened the link", filled = true) {
            perform({ Account.refresh(it) }) {
                val u = Account.user(this)
                if (u != null && !Account.verified(u)) error = "Not confirmed yet. Open the link in the email."
            }
        }, lp(top = 28))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(quiet("Send again") {
            perform({ Account.resendVerification(it) }) { Toast.makeText(this, "Sent again", Toast.LENGTH_SHORT).show() }
        }, LinearLayout.LayoutParams(0, wrap, 1f))
        row.addView(quiet("Use another email") { Account.signOut(this); emailForm = true; render() },
            LinearLayout.LayoutParams(0, wrap, 1f))
        col.addView(row, lp(top = 6))
    }

    private fun signedIn() {
        val u = Account.user(this) ?: return
        val name = u.displayName?.takeIf { it.isNotBlank() } ?: u.email?.substringBefore('@') ?: "You"
        col.addView(ui.tv(name, 24f, ui.white, ui.semi), lp(top = 18))
        u.email?.let { col.addView(ui.tv(it, 14f, ui.gray, ui.light), lp(top = 2)) }
        showError()

        group("DETAILS")
        info("Signed in with", if (Account.isGoogle(u)) "Google" else "Email")
        val since = u.metadata?.creationTimestamp ?: 0L
        if (since > 0) info("Member since", SimpleDateFormat("d MMM yyyy", Locale.US).format(Date(since)))

        // The id a friend sends you so you can give them premium by hand.
        val idRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, ui.dp(12), 0, ui.dp(12))
        }
        val idText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        idText.addView(ui.tv("User ID", 15f, ui.white, ui.semi))
        idText.addView(ui.tv(u.uid, 12f, ui.dim, ui.light).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
        idRow.addView(idText, LinearLayout.LayoutParams(0, wrap, 1f).apply { rightMargin = ui.dp(12) })
        idRow.addView(ui.chip("COPY", false) {
            (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Mono user ID", u.uid))
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
        })
        col.addView(idRow, lp())

        col.addView(ui.tv("Your settings and home apps sync to this account. Stats stay on the phone.",
            12f, ui.dim, ui.light).apply { setLineSpacing(0f, 1.25f) }, lp(top = 4))

        group("ACCOUNT")
        action("Sign out") {
            MonoSheet(this).title("Sign out?", "Account")
                .text("Mono keeps working and your settings stay on this phone.")
                .primary("Sign out") { Account.signOut(this); emailForm = false; render() }
                .quiet("Cancel" to {}).show()
        }
        action("Delete account") { confirmDelete() }
        col.addView(ui.tv("Deletes your Mono account and its saved settings for good. Settings and stats on this phone stay.",
            12f, ui.dim, ui.light).apply { setLineSpacing(0f, 1.25f) }, lp(top = 2))
    }

    private fun confirmDelete() {
        val u = Account.user(this) ?: return
        val google = Account.isGoogle(u)
        val pass = if (google) null else field("Password", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val sheet = MonoSheet(this).title("Delete your account?", "Account")
            .text("This can't be undone. " + if (google) "Pick your Google account once more to confirm." else "Enter your password to confirm.")
        if (pass != null) sheet.view(pass)
        sheet.primary("Delete account") {
            perform({ Account.delete(this, pass?.text?.toString(), it) }) {
                emailForm = false
                Toast.makeText(this, "Account deleted", Toast.LENGTH_LONG).show()
            }
        }.quiet("Cancel" to {}).show()
    }

    // ---------- Building blocks ----------

    private fun lp(top: Int = 0) = LinearLayout.LayoutParams(match, wrap).apply { topMargin = ui.dp(top) }

    private fun title() {
        val arrow = ImageView(this).apply {
            setImageResource(R.drawable.ic_back)
            setPadding(ui.dp(10), ui.dp(10), ui.dp(10), ui.dp(10))
            setOnClickListener { @Suppress("DEPRECATION") onBackPressed() }
        }
        col.addView(arrow, LinearLayout.LayoutParams(ui.dp(44), ui.dp(44)).apply { leftMargin = -ui.dp(12) })
        col.addView(ui.tv("Account", 34f, ui.white), lp(top = 6))
    }

    private fun group(name: String) {
        col.addView(View(this).apply { setBackgroundColor(divider) },
            LinearLayout.LayoutParams(match, 1).apply { topMargin = ui.dp(28) })
        col.addView(ui.header(name), lp(top = 22))
    }

    private fun showError() {
        val e = error ?: return
        col.addView(ui.tv(e, 13f, ui.white, ui.semi), lp(top = 14))
    }

    private fun info(label: String, value: String) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, ui.dp(12), 0, ui.dp(12))
        }
        r.addView(ui.tv(label, 15f, ui.white, ui.semi), LinearLayout.LayoutParams(0, wrap, 1f))
        r.addView(ui.tv(value, 15f, ui.gray, ui.light))
        col.addView(r, lp())
    }

    private fun action(label: String, onTap: () -> Unit) {
        col.addView(ui.tv(label, 17f, ui.white, ui.semi).apply {
            setPadding(0, ui.dp(14), 0, ui.dp(14))
            alpha = if (busy) 0.4f else 1f
            setOnClickListener { if (!busy) onTap() }
        }, lp())
    }

    /** Full-width pill: white for the main action, outlined for the other. */
    private fun button(label: String, filled: Boolean, onTap: () -> Unit): TextView =
        ui.tv(if (busy && filled) "One moment…" else label, 16f, if (filled) Color.BLACK else ui.white).apply {
            gravity = Gravity.CENTER
            setPadding(0, ui.dp(15), 0, ui.dp(15))
            background = ui.pillBg(filled, 26)
            alpha = if (busy) 0.5f else 1f
            setOnClickListener { if (!busy) onTap() }
        }

    private fun quiet(label: String, onTap: () -> Unit) = ui.tv(label, 15f, ui.gray, ui.semi).apply {
        gravity = Gravity.CENTER
        setPadding(0, ui.dp(14), 0, ui.dp(4))
        setOnClickListener { if (!busy) onTap() }
    }

    private fun field(hint: String, type: Int) = EditText(this).apply {
        this.hint = hint
        setSingleLine(true)
        inputType = type
        setTextColor(Color.WHITE)
        setHintTextColor(ui.dark)
        textSize = 17f
        typeface = ui.light
        setPadding(ui.dp(16), ui.dp(14), ui.dp(16), ui.dp(14))
        background = GradientDrawable().apply { cornerRadius = ui.dpf(16f); setStroke(ui.dp(1), ui.line) }
    }
}
