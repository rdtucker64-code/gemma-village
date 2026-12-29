package com.gemmavillage.app.world

import android.content.Context
import com.gemmavillage.core.config.PromptConfig

/**
 * Stores one user-saved prompt set as the default for new worlds. The saved set is plain JSON
 * in app-private preferences. "Reset to factory defaults" clears it. Each world still stores
 * its own copy of the prompt settings in world state, so later default changes do not change
 * existing worlds.
 */
object PromptDefaultsStore {
    private const val PREFS = "gemma_village_prompts"
    private const val KEY = "default_prompt_config"

    fun load(context: Context): PromptConfig {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY, null) ?: return PromptConfig()
        val migrated = PromptConfig.fromJsonOrFactory(raw)
        val cleaned = migrated.toJson()
        if (cleaned != raw) {
            prefs.edit().putString(KEY, cleaned).apply()
        }
        return migrated
    }

    fun save(context: Context, prompts: PromptConfig) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, prompts.normalized().toJson())
            .apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }

    fun hasSaved(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(KEY)
}
