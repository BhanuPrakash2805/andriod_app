package com.aura.ai.phone

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import com.aura.ai.feature.phone.data.SecurePaymentExclusionRepository
import com.aura.ai.feature.phone.domain.PaymentExclusionRepository

object PaymentApps {
    private fun repository(context: Context): PaymentExclusionRepository =
        SecurePaymentExclusionRepository(context)

    fun extra(context: Context): Set<String> = repository(context).extra()

    fun save(context: Context, packages: Set<String>) = repository(context).save(packages)

    fun automatic(context: Context): Set<String> =
        context.packageManager.queryIntentActivities(
            Intent(Intent.ACTION_VIEW, Uri.parse("upi://pay")), PackageManager.MATCH_ALL
        ).mapTo(mutableSetOf()) { it.activityInfo.packageName }

    fun policy(context: Context) = PaymentPolicy(automatic(context), extra(context))

    fun policy(context: Context, extra: Set<String>) = PaymentPolicy(automatic(context), extra)
}
