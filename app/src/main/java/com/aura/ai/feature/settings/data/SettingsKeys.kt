/*
 * Aura AI — frozen settings, secrets, history and usage preference names.
 * Values must not change because existing backups and installs depend on them.
 */
package com.aura.ai.feature.settings.data

object SettingsKeys {
    // Settings preferences file.
    const val PREFS_SETTINGS = "settings"
    const val PROVIDER = "provider"
    const val MODEL_PREFIX = "model_"
    const val BACKUP_PREFIX = "backup_"
    const val TIMEOUT_SEC = "timeout_sec"
    const val MAX_TOKENS = "max_tokens"
    const val TEMPERATURE = "temperature"
    const val OPENAI_BASE = "openai_base"
    const val GEMINI_BASE = "gemini_base"
    const val OPENROUTER_BASE = "openrouter_base"
    const val LOCAL_SERVER = "local_server"
    const val LOCAL_SERVER_MODEL = "local_server_model"
    const val LANGUAGE = "language"
    const val SPEECH_RATE = "speech_rate"
    const val REPLY_LANGUAGE = "reply_language"
    const val CONTINUOUS = "continuous"
    const val CONFIRM_SENSITIVE = "confirm_sensitive"
    const val ACTION_LIMIT = "action_limit"
    const val SCREEN_CAPTURE = "screen_capture"
    const val THEME = "theme"
    const val PILL_SCALE = "pill_scale"
    const val PILL_ALPHA = "pill_alpha"
    const val PILL_X = "pill_x"
    const val PILL_Y = "pill_y"
    const val WAKE_ENABLED = "wake_enabled"
    const val VOICE_VERIFY = "voice_verify"
    const val CLOUD_VISION = "cloud_vision"
    const val CLOUD_SPEECH = "cloud_speech"
    const val OBSTACLE_ALLOWED = "obstacle_allowed"
    const val BRIEFING_ENABLED = "briefing_enabled"
    const val BRIEFING_TIME = "briefing_time"
    const val QUIET_START = "quiet_start"
    const val QUIET_END = "quiet_end"

    // API keys preferences file and Keystore aliases.
    const val PREFS_SECRETS = "secrets"
    const val SECRET_KEY_ALIAS = "aura_secrets_v1"
    const val SECURE_KEY_ALIAS = "aura_secure_data_v1"

    // Local command history preferences file.
    const val PREFS_HISTORY = "history"
    const val HISTORY_LINES = "lines"

    // Usage counters preferences file and key prefixes.
    const val PREFS_USAGE = "usage"
    const val USAGE_REQ_PREFIX = "req_"
    const val USAGE_IN_PREFIX = "in_"
    const val USAGE_OUT_PREFIX = "out_"
}
