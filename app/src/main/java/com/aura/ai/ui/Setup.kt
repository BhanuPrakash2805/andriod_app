/*
 * Aura AI — setup checks. Origin: adapted from SpaceJump Setup.kt (Apache-2.0).
 * Local mode needs no API key.
 */
package com.aura.ai.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.aura.ai.data.AppSettings
import com.aura.ai.data.ProviderKind
import com.aura.ai.data.SecretStore
import com.aura.ai.service.AuraService
import com.aura.ai.voice.VoiceStore

object Setup {
    /** What Android says about Milo's accessibility service right now. */
    enum class AccessibilityState {
        /** Enabled in Android settings and connected to Milo's running service. */
        ENABLED_CONNECTED,
        /** Enabled in Android settings, but the service is not connected right now. */
        ENABLED_DISCONNECTED,
        /** Not enabled in Android settings. */
        OFF,
    }

    /**
     * Reads Android's real enabled accessibility service list. It never trusts a cached
     * service instance, so the answer is correct even before the service connects.
     */
    fun accessibilityEnabled(context: Context): Boolean {
        // Read Android's own settings, the same source the system settings screen uses.
        val resolver = context.contentResolver
        val global = try {
            android.provider.Settings.Secure.getInt(resolver, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 0)
        } catch (e: Exception) {
            0
        }
        if (global == 0) return false
        val enabled = try {
            android.provider.Settings.Secure.getString(
                resolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ).orEmpty()
        } catch (e: Exception) {
            ""
        }
        val prefix = context.packageName + "/"
        return enabled.split(':').any { it.trim().startsWith(prefix) }
    }

    /** Enabled and bound to Milo's service, enabled but not connected, or off. */
    fun accessibilityState(context: Context): AccessibilityState = when {
        !accessibilityEnabled(context) -> AccessibilityState.OFF
        AuraService.instance != null -> AccessibilityState.ENABLED_CONNECTED
        else -> AccessibilityState.ENABLED_DISCONNECTED
    }

    /** True when Android has Milo's accessibility service enabled. */
    fun accessibilityOn(context: Context): Boolean = accessibilityEnabled(context)

    fun micAllowed(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun keySaved(secrets: SecretStore, settings: AppSettings): Boolean =
        settings.provider == ProviderKind.LOCAL || secrets.has(settings.provider.id)

    fun missing(context: Context, secrets: SecretStore, settings: AppSettings): List<String> = buildList {
        if (!accessibilityEnabled(context)) add("turn on Accessibility")
        if (!micAllowed(context)) add("allow the microphone")
        if (!keySaved(secrets, settings)) add("add a ${settings.provider.label} API key, or choose Local")
        if (settings.voiceVerification && !VoiceStore(context).hasProfile()) add("enroll your voice")
    }
}
