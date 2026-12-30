package com.amit.mono

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Mono's own record of each day, kept on the phone for up to a year.
 * Android keeps usage events for only about a week, so finished days are saved here,
 * for every user (premium or not), so the history is already there on upgrade.
 *
 * Per day ("d_<day start>"): real time, weighted time, top apps, time per hour,
 * pickups, first pickup, and Mono's own counts (pauses, never minds, cooldowns).
 */
object History {
    private const val KEEP_DAYS = 400
    private const val TOP_APPS = 12

    class Rec(
        val day: Long,
        val total: Long,
        val weighted: Long,
        val apps: Map<String, Long>,
        val hours: LongArray,
        val pickups: Int,
        val firstPickup: Long,
        val pauses: Int,
        val neverMind: Int,
        val cooldowns: Int
    )

    private fun store(c: Context) = c.getSharedPreferences("history", Context.MODE_PRIVATE)

    // ---------- Mono's own counts, kept live ----------

    const val PAUSE = "ps"
    const val NEVER_MIND = "nm"
    const val COOLDOWN = "cd"

    fun bump(c: Context, what: String) {
        val day = Mono.startOfDay(System.currentTimeMillis())
        val k = "c_${day}_$what"
        val s = store(c)
        s.edit().putInt(k, s.getInt(k, 0) + 1).apply()
    }

    fun count(c: Context, day: Long, what: String): Int = store(c).getInt("c_${day}_$what", 0)

    // ---------- Days ----------

    fun get(c: Context, day: Long): Rec? {
        val raw = store(c).getString("d_$day", null) ?: return null
        return try { parse(day, JSONObject(raw), c) } catch (_: Exception) { null }
    }

    /** All saved days from [from] (inclusive) to [to] (exclusive), oldest first. */
    fun range(c: Context, from: Long, to: Long): List<Rec> {
        val out = ArrayList<Rec>()
        for ((k, v) in store(c).all) {
            if (!k.startsWith("d_")) continue
            val day = k.removePrefix("d_").toLongOrNull() ?: continue
            if (day < from || day >= to) continue
            try { out += parse(day, JSONObject(v as String), c) } catch (_: Exception) {}
        }
        return out.sortedBy { it.day }
    }

    /** The first day Mono has a record of, or today. */
    fun firstDay(c: Context): Long {
        var first = Mono.startOfDay(System.currentTimeMillis())
        for (k in store(c).all.keys) if (k.startsWith("d_")) k.removePrefix("d_").toLongOrNull()?.let { if (it < first) first = it }
        return first
    }

    fun savedDays(c: Context): Int = store(c).all.keys.count { it.startsWith("d_") }

    /** A live day from Android's events as a record, with Mono's own counts. */
    fun fromDay(c: Context, d: StatsActivity.Day): Rec {
        val top = d.apps.entries.sortedByDescending { it.value }.take(TOP_APPS).associate { it.key to it.value }
        return Rec(d.start, d.total, d.weighted, top, d.hours.copyOf(), d.pickups, d.firstPickup,
            count(c, d.start, PAUSE), count(c, d.start, NEVER_MIND), count(c, d.start, COOLDOWN))
    }

    private fun parse(day: Long, o: JSONObject, c: Context): Rec {
        val a = o.optJSONObject("a") ?: JSONObject()
        val apps = HashMap<String, Long>()
        for (k in a.keys()) apps[k] = a.getLong(k)
        val h = o.optJSONArray("h")
        val hours = LongArray(24) { if (h != null && it < h.length()) h.getLong(it) else 0L }
        return Rec(day, o.optLong("t"), o.optLong("w"), apps, hours, o.optInt("p"), o.optLong("f", -1),
            count(c, day, PAUSE), count(c, day, NEVER_MIND), count(c, day, COOLDOWN))
    }

    private fun save(c: Context, d: StatsActivity.Day, e: android.content.SharedPreferences.Editor) {
        val a = JSONObject()
        for ((p, t) in d.apps.entries.sortedByDescending { it.value }.take(TOP_APPS)) a.put(p, t)
        val h = JSONArray()
        for (v in d.hours) h.put(v)
        val o = JSONObject().put("t", d.total).put("w", d.weighted).put("a", a).put("h", h)
            .put("p", d.pickups).put("f", d.firstPickup)
        e.putString("d_${d.start}", o.toString())
    }

    private var lastSync = 0L

    /**
     * Saves every finished day that Android still has events for. Cheap enough to run on
     * each Stats visit and a few times a day from the home screen. Runs off the main thread.
     */
    fun sync(c: Context, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSync < 3 * 3600_000L) return
        lastSync = now
        if (!Mono.hasUsage(c)) return
        val today = Mono.startOfDay(now)
        val n = 10
        val start = Mono.addDays(today, -n)
        val first = LongArray(1)
        val days = StatsActivity.loadRange(c, start, n, first)
        val s = store(c)
        val e = s.edit()
        for (d in days) {
            // Only days whose events reach back to their start are complete.
            if (first[0] in 1..d.start) save(c, d, e)
        }
        // Keep about a year.
        val cutoff = Mono.addDays(today, -KEEP_DAYS)
        for (k in s.all.keys) {
            val day = when {
                k.startsWith("d_") -> k.removePrefix("d_").toLongOrNull()
                k.startsWith("c_") -> k.split("_").getOrNull(1)?.toLongOrNull()
                else -> null
            } ?: continue
            if (day < cutoff) e.remove(k)
        }
        e.apply()
    }
}
