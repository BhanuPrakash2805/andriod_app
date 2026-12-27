/*
 * Aura AI — user-selected payment app exclusions storage boundary.
 * The automatic UPI app list is read from the platform and is not stored.
 */
package com.aura.ai.feature.phone.domain

interface PaymentExclusionRepository {
    fun extra(): Set<String>
    fun save(packages: Set<String>)

    companion object {
        const val PREF = "payment_apps"
        const val KEY_EXTRA = "extra"
    }
}
