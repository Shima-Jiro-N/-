package com.hoshinotsubasa.bgm.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

object GameLauncher {
    const val GAME_PACKAGE = "com.xjpstyx.xzy"

    fun launchGame(context: Context): Boolean {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(GAME_PACKAGE)
            ?: Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setPackage(GAME_PACKAGE)
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        return try {
            context.startActivity(launchIntent)
            true
        } catch (_: ActivityNotFoundException) {
            openStorePage(context)
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun openStorePage(context: Context) {
        val urls = listOf(
            "market://details?id=$GAME_PACKAGE",
            "https://play.google.com/store/apps/details?id=$GAME_PACKAGE"
        )
        for (url in urls) {
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                return
            } catch (_: Exception) {
                // 次の方法を試す
            }
        }
    }
}
