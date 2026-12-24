package com.aura.ai.phone

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

object PaymentApps {
    private fun prefs(context: Context) = context.getSharedPreferences("payment_apps", Context.MODE_PRIVATE)

    fun extra(context: Context): Set<String> = prefs(context).getStringSet("extra", emptySet()).orEmpty()

    fun save(context: Context, packages: Set<String>) {
        prefs(context).edit().putStringSet("extra", packages.toSet()).apply()
    }

    fun automatic(context: Context): Set<String> =
        context.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_VIEW, Uri.parse("upi://pay")), PackageManager.MATCH_ALL
        ).mapTo(mutableSetOf()) { it.activityInfo.packageName }

    fun policy(context: Context) = PaymentPolicy(automatic(context), extra(context))
}
