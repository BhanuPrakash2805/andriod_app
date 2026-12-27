/*
 * Aura AI — typed Android action requests and the safety pipeline contracts.
 * Reasoning proposes, planning orders, validation decides, confirmation asks, and the
 * executor is the only layer that calls Android adapters.
 */
package com.aura.ai.core.contract

enum class Sensitivity {
    NORMAL, SENSITIVE, DANGEROUS
}

enum class PermissionNeed {
    MICROPHONE,
    CAMERA,
    CONTACTS,
    PHONE_CALL,
    SMS,
    LOCATION,
    NOTIFICATIONS,
    ACCESSIBILITY,
    SCREEN_CAPTURE,
    SYSTEM_SETTINGS,
}

enum class ActionOrigin {
    LOCAL_COMMAND,
    CONFIRMED_COMMAND,
    AI_PLAN,
    REMINDER,
    SUGGESTION,
    USER_CONFIRMED,
}

enum class ScreenActionKind {
    BACK,
    HOME,
    RECENTS,
    TAP,
    TYPE_TEXT,
    SCROLL_UP,
    SCROLL_DOWN,
    SCROLL_LEFT,
    SCROLL_RIGHT,
    OPEN_SPLIT,
    PRESS_ENTER,
}

data class ScreenAction(
    val kind: ScreenActionKind,
    val text: String? = null,
    val amount: Int? = null,
)

enum class CameraActionKind {
    DESCRIBE,
    FIND,
    IDENTIFY,
    READ_TEXT,
    LOOK_AROUND,
    OBSTACLE,
    STOP,
}

sealed interface ActionKind {
    data class OpenApp(val nameOrPackage: String) : ActionKind
    data class Call(val target: String, val direct: Boolean = false) : ActionKind
    data class SendSms(val target: String, val message: String) : ActionKind
    data class OpenWhatsAppChat(val target: String) : ActionKind
    data class DraftWhatsApp(val target: String, val text: String) : ActionKind
    data class SendWhatsApp(val target: String, val text: String, val draftToken: String) : ActionKind
    data class SetAlarm(val hour: Int, val minute: Int, val label: String = "") : ActionKind
    data class SetTimer(val seconds: Int, val label: String = "") : ActionKind
    data class SetVolume(val percent: Int? = null, val delta: Int? = null) : ActionKind
    data class SetBrightness(val percent: Int) : ActionKind
    data class OpenSystemSettings(val page: String) : ActionKind
    data class StartNavigation(val destination: String, val origin: String? = null) : ActionKind
    data class ShareLocation(val target: String, val message: String) : ActionKind
    data class ReadScreen(val task: String) : ActionKind
    data class ScreenActions(val actions: List<ScreenAction>) : ActionKind
    data class CameraRequest(val kind: CameraActionKind, val target: String = "") : ActionKind
    data class DismissRecentApps(val limit: Int) : ActionKind
    data class DeviceInfo(val kind: String) : ActionKind
}

/** A typed request for one Android control. Personal arguments never enter diagnostics. */
data class ActionRequest(
    val id: RequestId,
    val origin: ActionOrigin,
    val kind: ActionKind,
    val sensitivity: Sensitivity = Sensitivity.NORMAL,
    val needs: Set<PermissionNeed> = emptySet(),
    val confirmationToken: ConfirmationToken? = null,
)

data class ConfirmationRequest(
    val id: RequestId,
    val requestId: RequestId,
    val prompt: String,
    val sensitivity: Sensitivity = Sensitivity.SENSITIVE,
    val expiresInMs: Long = 15_000L,
)

/** One-time approval bound to the exact action. [actionFingerprint] is safe and non-reversible. */
data class ConfirmationToken(
    val id: RequestId,
    val requestId: RequestId,
    val actionFingerprint: String,
    val issuedAtMonotonicNs: Long,
    val expiresAtMonotonicNs: Long,
)

data class ActionValidationContext(
    val permissions: Set<PermissionNeed> = emptySet(),
    val excludedAppActive: Boolean = false,
    val confirmSensitive: Boolean = true,
    val actionLimit: Int = 30,
    val actionsUsed: Int = 0,
    val cloudVisionConsent: Boolean = false,
    val screenCaptureAllowed: Boolean = true,
)

sealed interface ValidationDecision {
    data class Allowed(val request: ActionRequest) : ValidationDecision
    data class NeedsConfirmation(
        val request: ActionRequest,
        val confirmation: ConfirmationRequest,
    ) : ValidationDecision

    data class Denied(
        val error: ErrorCode,
        val reason: String,
    ) : ValidationDecision
}

data class PlannedStep(
    val request: ActionRequest,
    val reasonCode: String = "NEXT_STEP",
)

data class ActionProposal(
    val reasoningText: String = "",
    val proposed: List<ActionRequest> = emptyList(),
    val done: Boolean = false,
)

data class ActionPlan(
    val steps: List<PlannedStep>,
    val maxSteps: Int = 30,
)

data class ActionExecutionResult(
    val ok: Boolean,
    val spokenMessage: String,
    val error: ErrorCode = ErrorCode.NONE,
    val screenChanged: Boolean? = null,
)
