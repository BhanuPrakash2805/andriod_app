/*
 * Aura AI — pattern redaction for legacy free-text session log lines.
 * Structured diagnostics never accept free text. This helper is a second guard for lines
 * written by old code: it masks keys, bearer tokens, emails, phone-like numbers and long IDs.
 * It cannot know arbitrary person names, so new code must not put names in log lines.
 */
package com.aura.ai.core.diag

object Redaction {
    private val bearer = Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]{6,}")
    private val apiKey = Regex("\\b(?:sk|pk|AIza|gsk|xai)[-_A-Za-z0-9]{8,}\\b")
    private val email = Regex("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b")
    private val longNumber = Regex("(?:\\+)?\\d[\\d ]{7,}\\d")

    fun scrub(text: String): String {
        var out = bearer.replace(text) { m -> m.groupValues[1] + "[redacted]" }
        out = apiKey.replace(out, "[redacted]")
        out = email.replace(out, "[redacted-email]")
        out = longNumber.replace(out) { m ->
            if (m.value.count { it.isDigit() } >= 9) "[redacted-number]" else m.value
        }
        return out
    }
}
