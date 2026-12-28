package com.gemmavillage.app.world

import android.content.Context
import com.gemmavillage.core.config.WorldThingDefaults

/**
 * Stores one user-saved thing-card catalog as the default for new worlds. The saved catalog is
 * plain JSON in app-private preferences. Factory reset clears it. Each world still stores its
 * own copy of thing settings in world state, so later default changes do not change existing
 * worlds.
 */
object ThingDefaultsStore {
    private const val PREFS = "gemma_village_things"
    private const val KEY = "default_thing_catalog"

    fun load(context: Context): WorldThingDefaults {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return WorldThingDefaults.fromJsonOrFactory(prefs.getString(KEY, null))
    }

    fun save(context: Context, defaults: WorldThingDefaults) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, defaults.toJson())
            .apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }

    fun hasSaved(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(KEY)
}
