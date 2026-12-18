package com.amit.mono

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Shared settings, social app list and permission checks. */
object Mono {
    const val DEFAULT_QUOTE = "Do the hard work, especially when you don't feel like it."

    /** Apps that get the "how long are you staying?" question and count double in Stats. */
    val SOCIAL = linkedMapOf(
        "com.instagram.android" to "Instagram",
        "com.instagram.barcelona" to "Threads",
        "com.zhiliaoapp.musically" to "TikTok",
        "com.ss.android.ugc.trill" to "TikTok",
        "com.zhiliaoapp.musically.go" to "TikTok Lite",
        "com.twitter.android" to "X",
        "com.facebook.katana" to "Facebook",
        "com.facebook.lite" to "Facebook Lite",
        "com.snapchat.android" to "Snapchat",
        "com.reddit.frontpage" to "Reddit",
        "com.google.android.youtube" to "YouTube",
        "com.pinterest" to "Pinterest",
        "com.tumblr" to "Tumblr",
        "com.bereal.ft" to "BeReal",
        "tv.twitch.android.app" to "Twitch"
    )

    fun isSocial(pkg: String?) = pkg != null && SOCIAL.containsKey(pkg)

    fun prefs(c: Context): SharedPreferences = c.getSharedPreferences("mono", Context.MODE_PRIVATE)

    // ---------- Settings ----------

    /** Cooldown choices in minutes; -1 means until the end of the day. Minimum is 15. */
    val COOLDOWNS = listOf(15, 30, 60, 120, 300, -1)
    val GOALS = listOf(60, 90, 120, 180, 240, 300)

    fun cooldownLabel(m: Int) = when {
        m == -1 -> "END OF DAY"
        m < 60 -> "$m MIN"
        else -> "${m / 60} H"
    }

    fun goalLabel(m: Int) = if (m % 60 == 0) "${m / 60}H" else "${m / 60}H${m % 60}"

    fun cooldownMin(c: Context): Int {
        val m = prefs(c).getInt("cooldown_min", 30)
        return if (m == -1) -1 else m.coerceAtLeast(15)
    }

    fun goalMin(c: Context): Int = prefs(c).getInt("goal_min", 120).coerceAtLeast(15)

    /** When an app that closed at [closedAt] can be opened again. Reads the setting live. */
    fun cooldownEnd(c: Context, closedAt: Long): Long {
        val m = cooldownMin(c)
        return if (m == -1) maxOf(endOfDay(closedAt), closedAt + 15 * 60_000L) else closedAt + m * 60_000L
    }

    fun startOfDay(t: Long): Long = Calendar.getInstance().apply {
        timeInMillis = t
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun addDays(t: Long, n: Int): Long = Calendar.getInstance().apply {
        timeInMillis = t
        add(Calendar.DAY_OF_YEAR, n)
    }.timeInMillis

    fun endOfDay(t: Long): Long = addDays(startOfDay(t), 1)

    fun hhmm(t: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(t))

    fun dur(ms: Long): String {
        val m = ms / 60_000
        val h = m / 60
        return if (h > 0) "${h}h ${m % 60}m" else "${m}m"
    }

    /** Grade from weighted screen time divided by the daily goal. Under the goal is an A. */
    fun grade(ratio: Double): String = when {
        ratio <= 0.6 -> "A+"
        ratio <= 1.0 -> "A"
        ratio <= 1.2 -> "B+"
        ratio <= 1.4 -> "B"
        ratio <= 1.6 -> "C+"
        ratio <= 1.8 -> "C"
        ratio <= 2.2 -> "D"
        else -> "F"
    }

    // ---------- Permissions ----------

    fun hasUsage(c: Context): Boolean {
        val ops = c.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29)
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
        else ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), c.packageName)
        return if (mode == AppOpsManager.MODE_DEFAULT)
            c.checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
        else mode == AppOpsManager.MODE_ALLOWED
    }

    fun hasListener(c: Context): Boolean =
        Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners")
            ?.contains(c.packageName + "/") == true

    fun hasLocation(c: Context): Boolean =
        c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun hasPostNotif(c: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            c.checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED

    fun accessibilityOn(c: Context): Boolean =
        Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.contains(c.packageName + "/") == true
}
