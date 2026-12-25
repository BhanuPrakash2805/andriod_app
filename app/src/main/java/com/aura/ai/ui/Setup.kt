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
    fun accessibilityOn() = AuraService.instance != null

    fun micAllowed(context: Context) =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun keySaved(secrets: SecretStore, settings: AppSettings): Boolean =
        settings.provider == ProviderKind.LOCAL || secrets.has(settings.provider.id)

    fun missing(context: Context, secrets: SecretStore, settings: AppSettings): List<String> = buildList {
        if (!accessibilityOn()) add("turn on Accessibility")
        if (!micAllowed(context)) add("allow the microphone")
        if (!keySaved(secrets, settings)) add("add a ${settings.provider.label} API key, or choose Local")
        if (settings.voiceVerification && !VoiceStore(context).hasProfile()) add("enroll your voice")
    }
}
