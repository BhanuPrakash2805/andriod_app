/*
 * Aura AI — shared typed contracts for feature and platform communication.
 * Pure Kotlin. No Android imports and no persistence rules live here.
 */
package com.aura.ai.core.contract

@JvmInline
value class RequestId(val value: String)

@JvmInline
value class TraceId(val value: String)

@JvmInline
value class RecordId(val value: String)

enum class InputSource {
    VOICE, HEADSET, TALK_BUTTON, PUSH_TO_TALK, WIDGET, TILE, TEXT, DEBUG
}

enum class LanguageHint {
    AUTO, ENGLISH, TELUGU
}

enum class OutcomeCode {
    OK, HANDLED, NOT_HANDLED, CANCELLED, DENIED, FAILED, TIMEOUT, SKIPPED
}

enum class ErrorCode {
    NONE,
    PERMISSION_DENIED,
    APP_EXCLUDED,
    NOT_CONFIGURED,
    PROVIDER_UNAVAILABLE,
    NETWORK_TIMEOUT,
    HTTP_AUTH,
    PROVIDER_HTTP_ERROR,
    INVALID_INPUT,
    NOT_FOUND,
    AMBIGUOUS,
    SECRET_REFUSED,
    CONFIRMATION_REQUIRED,
    CONFIRMATION_EXPIRED,
    LIMIT_REACHED,
    CAMERA_UNAVAILABLE,
    MIC_UNAVAILABLE,
    STORAGE_ERROR,
    UNKNOWN,
}
