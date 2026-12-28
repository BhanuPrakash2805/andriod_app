/*
 * Aura AI — app settings repository boundary. Pure contract, no Android imports.
 * Property names, defaults and clamping stay in the existing AppSettings adapter.
 */
package com.aura.ai.feature.settings.domain

import com.aura.ai.data.ProviderKind

interface SettingsRepository {
    var provider: ProviderKind
    fun modelFor(kindId: String): String
    fun setModel(kindId: String, model: String)
    fun backupModelFor(kindId: String): String
    fun setBackupModel(kindId: String, model: String)
    var timeoutSec: Int
    var maxTokens: Int
    var temperature: Double
    fun temperatureOrNull(): Double?
    var openaiBaseUrl: String
    var geminiBaseUrl: String
    var openrouterBaseUrl: String
    var localServerUrl: String
    var localServerModel: String
    var language: String
    var speechRate: Float
    var replyLanguage: String
    var continuousListening: Boolean
    var confirmSensitive: Boolean
    var actionLimit: Int
    var screenCapture: Boolean
    var theme: String
    var pillScale: Int
    var pillAlpha: Int
    var pillX: Int
    var pillY: Int
    var wakeWordEnabled: Boolean
    var voiceVerification: Boolean
    var cloudVisionConsent: Boolean
    var cloudSpeechConsent: Boolean
    var obstacleModeAllowed: Boolean
    var dailyBriefingEnabled: Boolean
    var dailyBriefingTime: String
    var quietStart: String
    var quietEnd: String
}
