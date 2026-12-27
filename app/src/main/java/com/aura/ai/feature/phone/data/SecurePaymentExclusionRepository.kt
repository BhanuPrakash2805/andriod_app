/*
 * Aura AI — SharedPreferences adapter for saved payment app exclusions.
 * Keeps the existing payment_apps preference file and "extra" string-set key.
 */
package com.aura.ai.feature.phone.data

import android.content.Context
import android.content.SharedPreferences
import com.aura.ai.feature.phone.domain.PaymentExclusionRepository

class SecurePaymentExclusionRepository(private val prefs: SharedPreferences) : PaymentExclusionRepository {
    constructor(context: Context) : this(
        context.getSharedPreferences(PaymentExclusionRepository.PREF, Context.MODE_PRIVATE)
    )

    override fun extra(): Set<String> =
        prefs.getStringSet(PaymentExclusionRepository.KEY_EXTRA, emptySet()).orEmpty()

    override fun save(packages: Set<String>) {
        prefs.edit().putStringSet(PaymentExclusionRepository.KEY_EXTRA, packages.toSet()).apply()
    }
}
