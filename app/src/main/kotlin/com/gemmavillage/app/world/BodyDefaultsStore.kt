package com.gemmavillage.app.world

import android.content.Context
import com.gemmavillage.core.config.BodyRuleConfig

/**
 * Stores one user-saved body parameters set as the default for new worlds. The saved set is
 * plain JSON in app-private preferences. Factory reset clears it. Each world still stores its
 * own copy of the body parameters in world state, so later default changes do not change
 * existing worlds.
 */
object BodyDefaultsStore {
    private const val PREFS = "gemma_village_body"
    private const val KEY = "default_body_config"

    fun load(context: Context): BodyRuleConfig {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return BodyRuleConfig.fromJsonOrFactory(prefs.getString(KEY, null))
    }

    fun save(context: Context, body: BodyRuleConfig) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, body.toJson())
            .apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }

    fun hasSaved(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(KEY)
}
