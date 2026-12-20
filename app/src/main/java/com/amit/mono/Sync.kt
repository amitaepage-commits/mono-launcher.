package com.amit.mono

import android.content.Context
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore

/**
 * Keeps Mono's settings in the account, so they come back on a new phone.
 * One Firestore document per account: users/{uid} = { settings: {...}, updatedAt }.
 * Only the settings you choose are synced: no stats, no timers, no inbox.
 *
 * Signing in: if the account already has settings they replace this phone's,
 * otherwise this phone's go up. After that every change goes up.
 */
object Sync {
    private val BOOLS = listOf(
        "clock_analog", "temp_on", "music_on", "swipe_camera", "social_on", "roast_on",
        "gray_on", "focus_on", "inbox_on", "fw1_on", "fw2_on"
    )
    private val INTS = listOf(
        "cooldown_min", "goal_min",
        "fw1_from", "fw1_to", "fw1_days", "fw2_from", "fw2_to", "fw2_days"
    )
    private val STRINGS = listOf("quote", "temp_unit", "favs")

    private fun doc(uid: String) = FirebaseFirestore.getInstance().collection("users").document(uid)

    /** The account to sync with, if someone is signed in. */
    private fun uid(c: Context): String? = Account.user(c)?.uid

    /** This phone's synced settings. Only keys that were ever set, so defaults stay defaults. */
    private fun local(c: Context): Map<String, Any> {
        val p = Mono.prefs(c)
        val m = sortedMapOf<String, Any>()
        for (k in BOOLS) if (p.contains(k)) m[k] = p.getBoolean(k, false)
        for (k in INTS) if (p.contains(k)) m[k] = p.getInt(k, 0).toLong()
        for (k in STRINGS) if (p.contains(k)) p.getString(k, null)?.let { m[k] = it }
        return m
    }

    private fun stamp(m: Map<String, Any>) = m.toString().hashCode().toString()

    /** Uploads this phone's settings when they changed since the last sync. Cheap to call often. */
    fun push(c: Context) {
        val uid = uid(c) ?: return
        // Never upload before the account's own settings came down, or a new phone would wipe them.
        if (Mono.prefs(c).getString("sync_uid", null) != uid) return pull(c)
        val m = local(c)
        val s = stamp(m)
        val p = Mono.prefs(c)
        if (p.getString("sync_stamp", null) == s) return
        doc(uid).set(mapOf("settings" to m, "updatedAt" to FieldValue.serverTimestamp()))
            .addOnSuccessListener { p.edit().putString("sync_stamp", s).apply() }
    }

    /** Right after signing in: take the account's settings, or upload this phone's if it has none. */
    @Volatile private var pulling = false

    fun pull(c: Context) {
        val uid = uid(c) ?: return
        if (pulling) return
        pulling = true
        doc(uid).get().addOnCompleteListener { t ->
            pulling = false
            if (!t.isSuccessful) return@addOnCompleteListener
            Mono.prefs(c).edit().putString("sync_uid", uid).apply()
            @Suppress("UNCHECKED_CAST")
            val remote = t.result?.get("settings") as? Map<String, Any?>
            if (remote.isNullOrEmpty()) { push(c); return@addOnCompleteListener }
            val e = Mono.prefs(c).edit()
            for ((k, v) in remote) when {
                k in BOOLS && v is Boolean -> e.putBoolean(k, v)
                k in INTS && v is Number -> e.putInt(k, v.toInt())
                k in STRINGS && v is String -> e.putString(k, v)
            }
            e.putBoolean("sync_new", true).apply()
            Mono.prefs(c).edit().putString("sync_stamp", stamp(local(c))).apply()
            Mono.applyGray(c)
        }
    }

    /** True once after settings came down from the account, so the home screen redraws its apps. */
    fun takeNew(c: Context): Boolean {
        val p = Mono.prefs(c)
        if (!p.getBoolean("sync_new", false)) return false
        p.edit().putBoolean("sync_new", false).apply()
        return true
    }

    /** Removes the account's data. Called before the account itself is deleted. */
    fun deleteRemote(uid: String, done: (Exception?) -> Unit) {
        doc(uid).delete().addOnCompleteListener { t -> done(if (t.isSuccessful) null else t.exception) }
    }

    fun forget(c: Context) {
        Mono.prefs(c).edit().remove("sync_stamp").remove("sync_new").remove("sync_uid").apply()
    }
}
