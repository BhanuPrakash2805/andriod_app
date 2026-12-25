/*
 * Aura AI — notification reading and approved direct reply (RemoteInput).
 * Enabled only when the user turns on Notification access for Aura AI.
 */
package com.aura.ai.phone

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.CopyOnWriteArrayList

data class RecentNotification(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val postedAt: Long,
    val messaging: Boolean,
    val canReply: Boolean,
    val notification: Notification?,
    val actionIndex: Int,
)

class AuraNotificationListener : NotificationListenerService() {
    override fun onListenerConnected() {
        super.onListenerConnected()
        NotificationStore.listener = this
    }

    override fun onListenerDisconnected() {
        if (NotificationStore.listener === this) NotificationStore.listener = null
        NotificationStore.prune()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        if (NotificationStore.listener === this) NotificationStore.listener = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        NotificationStore.add(this, sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn != null) NotificationStore.remove(sbn.key)
    }
}

object NotificationStore {
    @Volatile
    var listener: AuraNotificationListener? = null

    private val items = CopyOnWriteArrayList<RecentNotification>()
    private val messagingPackages = setOf(
        "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "com.google.android.apps.messaging",
        "com.android.mms", "com.samsung.android.messaging", "com.instagram.android", "com.facebook.orca",
        "com.google.android.gm", "com.microsoft.teams", "com.discord", "com.slack", "com.Slack",
    )

    fun isAccessEnabled(context: Context): Boolean {
        val enabled = try {
            Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
        } catch (e: Exception) { "" }
        return enabled.split(":").any { it.contains(context.packageName) }
    }

    fun add(context: Context, sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        if (sbn.packageName == context.packageName) return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0 && sbn.packageName != "com.whatsapp") return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val extras = n.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        var text = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (text.isEmpty()) {
            try {
                val lines = extras?.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
                text = lines?.lastOrNull()?.toString()?.trim().orEmpty()
            } catch (e: Exception) { /* no text lines */ }
        }
        if (title.isEmpty() && text.isEmpty()) return
        val actions = n.actions
        var replyIndex = -1
        if (actions != null) {
            for (i in actions.indices) {
                val inputs = actions[i].remoteInputs
                if (!inputs.isNullOrEmpty() && actions[i].actionIntent != null) { replyIndex = i; break }
            }
        }
        val messaging = sbn.packageName in messagingPackages || n.category == Notification.CATEGORY_MESSAGE || replyIndex >= 0
        val label = try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
        } catch (e: Exception) { sbn.packageName }
        val entry = RecentNotification(
            key = sbn.key, packageName = sbn.packageName, appLabel = label, title = title, text = text,
            postedAt = sbn.postTime, messaging = messaging, canReply = replyIndex >= 0,
            notification = n, actionIndex = replyIndex,
        )
        items.removeAll { it.key == sbn.key }
        items.add(0, entry)
        while (items.size > 40) items.removeAt(items.size - 1)
    }

    fun remove(key: String) {
        items.removeAll { it.key == key }
    }

    private const val MAX_AGE_MS = 24 * 60 * 60_000L

    fun prune(now: Long = System.currentTimeMillis()) {
        items.removeAll { now - it.postedAt > MAX_AGE_MS }
    }

    fun clear() {
        items.clear()
    }

    fun recent(): List<RecentNotification> {
        prune()
        return items.toList()
    }

    fun latestMessage(): RecentNotification? {
        prune()
        return items.filter { it.messaging && (it.text.isNotBlank() || it.title.isNotBlank()) }
            .sortedByDescending { it.postedAt }.firstOrNull()
    }

    fun readNotifications(): String {
        prune()
        val list = items.filter { it.text.isNotBlank() || it.title.isNotBlank() }.take(5)
        if (list.isEmpty()) return "There are no notifications right now."
        return "You have ${items.size} notifications. " + list.joinToString(". ") { e ->
            val who = if (e.title.isNotBlank()) "from ${e.title}" else "from ${e.appLabel}"
            val body = e.text.ifBlank { e.appLabel }
            "$who: ${body.take(160)}"
        } + "."
    }

    fun readFromApp(appQuery: String): String {
        prune()
        val q = appQuery.trim().lowercase()
        if (q.isEmpty()) return readNotifications()
        val matches = items.filter {
            (it.text.isNotBlank() || it.title.isNotBlank()) &&
                (it.appLabel.lowercase().contains(q) || it.packageName.lowercase().contains(q))
        }.sortedByDescending { it.postedAt }.take(5)
        if (matches.isEmpty()) return "I don't see any recent notifications from $appQuery."
        return matches.joinToString(". ") { e ->
            val who = if (e.title.isNotBlank()) "from ${e.title}" else "from ${e.appLabel}"
            "$who: ${e.text.ifBlank { e.appLabel }.take(160)}"
        } + "."
    }

    fun describeMessage(e: RecentNotification): String {
        val who = e.title.ifBlank { e.appLabel }
        return "Message from $who. ${e.text.ifBlank { "No text." }}"
    }

    fun reply(text: String): String {
        val e = latestMessage() ?: return "I don't have a message to reply to."
        val n = e.notification ?: return "That notification is no longer available. Open the app to reply."
        val actions = n.actions
        val idx = e.actionIndex
        if (idx < 0 || actions == null || idx >= actions.size) {
            return "This app does not offer direct reply here. Open the app and send it yourself."
        }
        val action = actions[idx]
        val inputs = action.remoteInputs
        if (inputs.isNullOrEmpty()) return "This app does not offer direct reply here. Open the app and send it yourself."
        val service = listener ?: return "Notification access is not enabled. Turn it on in Aura settings."
        return try {
            val intent = Intent()
            val bundle = Bundle()
            for (ri in inputs) bundle.putCharSequence(ri.resultKey, text)
            RemoteInput.addResultsToIntent(inputs, intent, bundle)
            action.actionIntent.send(service, 0, intent)
            "Sent the reply to ${e.title.ifBlank { e.appLabel }}: $text"
        } catch (ex: Exception) {
            "The phone didn't accept the reply. Open the app and send it yourself."
        }
    }
}
