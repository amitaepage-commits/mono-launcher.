package com.amit.mono

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

/**
 * Mono's quiet inbox: notifications from a few kinds of apps are taken off the
 * system shade and kept here, in closed categories, until you go and look.
 * Everything stays on the phone.
 */
object Inbox {
    const val MESSAGES = "Messages"
    const val GAMES = "Games"
    const val EMAIL = "Email"
    const val GOOGLE = "Google"
    val CATEGORIES = listOf(MESSAGES, GAMES, EMAIL, GOOGLE)

    private val messages = setOf(
        "com.whatsapp", "com.whatsapp.w4b",
        "org.telegram.messenger", "org.telegram.messenger.web", "org.thunderdog.challegram"
    )
    private val email = setOf(
        "com.google.android.gm", "com.microsoft.office.outlook", "com.samsung.android.email.provider",
        "com.yahoo.mobile.client.android.mail", "ch.protonmail.android", "com.readdle.spark"
    )
    private val google = setOf(
        "com.google.android.apps.photos", "com.google.android.googlequicksearchbox",
        "com.google.android.apps.magazines", "com.google.android.apps.googleassistant"
    )
    /** Apps whose notifications go to the inbox, for the "silence their sounds" list. */
    val KNOWN = messages + email + google + "com.instagram.android"

    class Item(val key: String, val pkg: String, val cat: String, val title: String, val text: String, val time: Long)

    /** Tap targets live only as long as the process; after that, tapping opens the app. */
    val taps = HashMap<String, PendingIntent>()

    private const val MAX = 150
    private const val KEEP_MS = 7 * 24 * 3600_000L

    /** The quiet inbox was removed in 1.62: notifications flashed on screen before Mono could take them. */
    fun on(@Suppress("UNUSED_PARAMETER") c: Context) = false

    /** Clears what 1.61 and earlier collected, once. */
    fun purge(c: Context) {
        val p = Mono.prefs(c)
        if (p.getBoolean("inbox_purged", false)) return
        store(c).edit().clear().apply()
        taps.clear()
        p.edit().putBoolean("inbox_purged", true).putBoolean("inbox_on", false).apply()
    }

    private fun store(c: Context) = c.getSharedPreferences("inbox", Context.MODE_PRIVATE)

    /** Which category a notification belongs to, or null to leave it alone. */
    fun categorize(c: Context, sbn: StatusBarNotification): String? {
        val n = sbn.notification
        val pkg = sbn.packageName
        if (pkg == c.packageName || !sbn.isClearable) return null
        if (n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE) != 0) return null
        when (n.category) {
            Notification.CATEGORY_CALL, Notification.CATEGORY_ALARM, Notification.CATEGORY_NAVIGATION,
            Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_STOPWATCH, Notification.CATEGORY_REMINDER,
            Notification.CATEGORY_EVENT, Notification.CATEGORY_SYSTEM, Notification.CATEGORY_SERVICE,
            Notification.CATEGORY_PROGRESS, Notification.CATEGORY_ERROR -> return null
        }
        if (n.fullScreenIntent != null) return null
        val template = n.extras?.getString(Notification.EXTRA_TEMPLATE) ?: ""
        if (template.contains("MediaStyle") || template.contains("CallStyle")) return null
        val (title, text) = texts(n)
        if (isCode("$title $text")) return null
        return when {
            pkg in messages -> MESSAGES
            pkg == "com.instagram.android" -> if (isInstagramDm(n)) MESSAGES else null
            pkg in email || n.category == Notification.CATEGORY_EMAIL -> EMAIL
            pkg in google -> GOOGLE
            Mono.isGame(c, pkg) -> GAMES
            else -> null
        }
    }

    private fun isInstagramDm(n: Notification): Boolean {
        val ch = (n.channelId ?: "").lowercase()
        return n.category == Notification.CATEGORY_MESSAGE || "direct" in ch || "message" in ch ||
            n.extras?.getString(Notification.EXTRA_TEMPLATE)?.contains("MessagingStyle") == true
    }

    /** Sign-in codes always come through: digits next to words like code or verification. */
    fun isCode(s: String): Boolean {
        val l = s.lowercase()
        val word = listOf("code", "otp", "verif", "passcode", "one-time", "2fa", "login", "sign in", "קוד", "אימות", "סיסמה")
            .any { it in l }
        return word && Regex("(?<![0-9])[0-9]{4,8}(?![0-9])|[0-9]{3}[- ][0-9]{3}").containsMatchIn(l)
    }

    fun texts(n: Notification): Pair<String, String> {
        val e = n.extras
        val title = e?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            ?: e?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString() ?: ""
        val text = e?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            ?: e?.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        return title to text
    }

    @Synchronized
    fun load(c: Context): MutableList<Item> {
        val out = mutableListOf<Item>()
        try {
            val a = JSONArray(store(c).getString("items", "[]"))
            val cutoff = System.currentTimeMillis() - KEEP_MS
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val t = o.getLong("t")
                if (t < cutoff) continue
                out += Item(o.getString("k"), o.getString("p"), o.getString("c"), o.optString("ti"), o.optString("tx"), t)
            }
        } catch (_: Exception) {}
        return out
    }

    @Synchronized
    private fun save(c: Context, items: List<Item>) {
        val a = JSONArray()
        for (it in items.sortedByDescending { it.time }.take(MAX)) {
            a.put(JSONObject().put("k", it.key).put("p", it.pkg).put("c", it.cat).put("ti", it.title).put("tx", it.text).put("t", it.time))
        }
        store(c).edit().putString("items", a.toString()).apply()
    }

    /** A new notification replaces the one with the same key (a chat that got another message). */
    fun add(c: Context, item: Item) {
        val l = load(c)
        l.removeAll { it.key == item.key }
        l += item
        save(c, l)
    }

    fun remove(c: Context, key: String) {
        val l = load(c)
        if (l.removeAll { it.key == key }) save(c, l)
        taps.remove(key)
    }

    fun clear(c: Context, cat: String?) {
        val l = load(c)
        l.removeAll { cat == null || it.cat == cat }
        save(c, l)
    }

    /** A category shows a small dot when something arrived since you last opened it. No counts. */
    fun hasNew(c: Context, cat: String, items: List<Item>): Boolean {
        val seen = store(c).getLong("seen_$cat", 0)
        return items.any { it.cat == cat && it.time > seen }
    }

    fun markSeen(c: Context, cat: String) {
        store(c).edit().putLong("seen_$cat", System.currentTimeMillis()).apply()
    }

    fun listen(c: Context, l: android.content.SharedPreferences.OnSharedPreferenceChangeListener) =
        store(c).registerOnSharedPreferenceChangeListener(l)

    fun unlisten(c: Context, l: android.content.SharedPreferences.OnSharedPreferenceChangeListener) =
        store(c).unregisterOnSharedPreferenceChangeListener(l)
}
