package io.github.shaonialife.carptocar.aap

import android.content.Context
import net.prototux.aare.aap.PinStore

/**
 * Test switch for AARE-style head-unit certificate pinning.
 *
 * OFF (default): the vendored AAP stack accepts any head-unit certificate, as today.
 * ON: only certificates explicitly trusted here are accepted. When a certificate is refused,
 * its SHA-256 is remembered so the user can trust it from AA settings and reconnect.
 *
 * The test uses one peer key for the single target head unit; a production version should key
 * by Bluetooth address / USB accessory like AARE's PinnedHeadUnits.
 */
object AapHeadUnitTrust {
    const val PEER_KEY: String = "aa-headunit"

    private const val PREFS = "aa_head_unit_trust"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_PINS = "pins"
    private const val KEY_LAST_REFUSED = "last_refused"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun pins(context: Context): PinStore =
        object : PinStore {
            override fun get(peerKey: String): Set<String> =
                prefs(context).getStringSet(KEY_PINS, emptySet())?.toSet().orEmpty()

            override fun add(peerKey: String, sha256: String) {
                val current = get(peerKey) + sha256
                prefs(context).edit().putStringSet(KEY_PINS, current).apply()
            }
        }

    fun trusted(context: Context): Set<String> = pins(context).get(PEER_KEY)

    fun noteRefusal(context: Context, sha256: String) {
        prefs(context).edit().putString(KEY_LAST_REFUSED, sha256).apply()
    }

    fun lastRefused(context: Context): String? = prefs(context).getString(KEY_LAST_REFUSED, null)

    /** Returns the fingerprint that was trusted, or null when no refusal has been recorded. */
    fun trustLastRefused(context: Context): String? {
        val sha = lastRefused(context) ?: return null
        pins(context).add(PEER_KEY, sha)
        return sha
    }
}
