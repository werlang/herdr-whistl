package io.github.werlang.whistl.platform

import android.content.Context
import io.github.werlang.whistl.data.SendMode
import io.github.werlang.whistl.data.SendModesStore

/**
 * Per-terminal send modes (`steer` / `queue`) stored in private SharedPreferences (SPEC §2.5).
 *
 * Stores only `machineId/address -> steer|queue` pairs; never holds terminal content or credentials.
 *
 * @param context any context; the application context is kept.
 */
class SharedPreferencesSendModesStore(context: Context) : SendModesStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun read(): Map<String, SendMode> = buildMap {
        prefs.all.forEach { (key, value) ->
            val mode = SendMode.fromWire(value as? String)
            if (mode != null) put(key, mode)
        }
    }

    override fun write(key: String, mode: SendMode) {
        prefs.edit().putString(key, mode.wire).apply()
    }

    private companion object {
        const val PREFS = "whistl-send-modes"
    }
}
