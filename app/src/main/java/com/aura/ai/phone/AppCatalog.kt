/*
 * Aura AI — process-wide installed app catalogue.
 * The launcher list is loaded once and reused by every session and command. It is invalidated
 * when Android reports a package add, remove or change, so repeated PackageManager queries and
 * per-session rebuilds are avoided.
 */
package com.aura.ai.phone

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import com.aura.ai.agent.AppMatch

object AppCatalog {
    @Volatile
    private var apps: List<AppMatch.App>? = null

    /** The cached list, or null when it must be loaded. */
    fun peek(): List<AppMatch.App>? = apps

    /** Loads and caches the launcher list. Call on an IO thread. */
    @Synchronized
    fun load(context: Context): List<AppMatch.App> {
        apps?.let { return it }
        val pm = context.applicationContext.packageManager
        val list = try {
            pm.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
                PackageManager.MATCH_ALL,
            ).mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                val label = try {
                    info.loadLabel(pm).toString().trim()
                } catch (e: Exception) {
                    pkg
                }
                AppMatch.App(label.ifEmpty { pkg }, pkg)
            }.distinctBy { it.pkg }
        } catch (e: Exception) {
            emptyList()
        }
        apps = list
        return list
    }

    /** Drops the cached list after a package change. */
    fun invalidate() {
        apps = null
    }

    fun resolve(context: Context, name: String): AppMatch.Result {
        val list = apps ?: load(context)
        return AppMatch.find(name, list)
    }

    fun labelOf(context: Context, pkg: String): String {
        apps?.firstOrNull { it.pkg == pkg }?.let { return it.label }
        return try {
            val pm = context.applicationContext.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (e: Exception) {
            pkg
        }
    }
}
