/*
 * Aura AI — enrolled voice profile storage boundary. Pure contract, no Android imports.
 */
package com.aura.ai.feature.voice.domain

import com.aura.ai.voice.VoiceModel

interface VoiceProfileRepository {
    fun hasProfile(): Boolean
    fun save(model: VoiceModel)
    fun load(): VoiceModel?
    fun delete()
    fun enrolledAtText(): String
}
