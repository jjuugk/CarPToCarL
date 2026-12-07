package io.github.shaonialife.carptocar.protocol

import android.content.Context

/** SharedPreferences 实现的 [ProtocolStore]，App 启动时装进 [LinkRouter]。 */
class ProtocolPrefs(
    context: Context,
) : ProtocolStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun load(): String? = prefs.getString(KEY_PROTOCOL, null)

    override fun save(prefKey: String) {
        prefs.edit().putString(KEY_PROTOCOL, prefKey).apply()
    }

    private companion object {
        const val PREFS = "link_protocol_v1"
        const val KEY_PROTOCOL = "protocol"
    }
}
