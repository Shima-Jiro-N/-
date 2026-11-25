package com.hoshinotsubasa.bgm.data

import android.content.Context

object AppPreferences {
    private const val PREFS_NAME = "hoshino_bgm_prefs"
    private const val KEY_AUTO_LAUNCH_GAME = "auto_launch_game"

    fun isAutoLaunchGameEnabled(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_LAUNCH_GAME, true)
    }

    fun setAutoLaunchGameEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_LAUNCH_GAME, enabled)
            .apply()
    }
}
