package com.pocketagent.service

import android.app.Notification
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class CapturedNotification(
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val postedAt: Long
)

@Serializable
private data class NotificationInboxPayload(
    val items: List<CapturedNotification> = emptyList()
)

object NotificationInboxStore {
    private const val FILE_NAME = "notifications_inbox.json"
    private const val MAX_ITEMS = 200
    private const val MAX_AGE_MS = 48L * 60L * 60L * 1_000L

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true }

    fun isListenerEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ).orEmpty()
        return enabled.contains(context.packageName)
    }

    fun append(context: Context, item: CapturedNotification) = synchronized(lock) {
        val file = File(context.filesDir, FILE_NAME)
        val cutoff = System.currentTimeMillis() - MAX_AGE_MS
        val existing = loadInternal(file).filter { it.postedAt >= cutoff }
        val dup = existing.firstOrNull {
            it.packageName == item.packageName &&
                it.title == item.title &&
                it.text == item.text &&
                kotlin.math.abs(it.postedAt - item.postedAt) < 3_000L
        }
        if (dup != null) return@synchronized
        val updated = (listOf(item) + existing).take(MAX_ITEMS)
        saveInternal(file, updated)
    }

    fun readRecent(
        context: Context,
        hours: Int = 24,
        query: String = "",
        appFilter: String = "",
        limit: Int = 30
    ): List<CapturedNotification> = synchronized(lock) {
        val file = File(context.filesDir, FILE_NAME)
        val cutoff = System.currentTimeMillis() - hours.coerceIn(1, 48).toLong() * 3_600_000L
        val q = query.trim().lowercase()
        val af = appFilter.trim().lowercase()
        return loadInternal(file)
            .asSequence()
            .filter { it.postedAt >= cutoff }
            .filter {
                af.isEmpty() ||
                    it.packageName.lowercase().contains(af) ||
                    it.appLabel.lowercase().contains(af)
            }
            .filter {
                q.isEmpty() ||
                    it.title.lowercase().contains(q) ||
                    it.text.lowercase().contains(q) ||
                    it.appLabel.lowercase().contains(q)
            }
            .take(limit.coerceIn(1, 80))
            .toList()
    }

    fun clear(context: Context) = synchronized(lock) {
        val file = File(context.filesDir, FILE_NAME)
        if (file.exists()) file.delete()
    }

    private fun loadInternal(file: File): List<CapturedNotification> {
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<NotificationInboxPayload>(file.readText(Charsets.UTF_8)).items
        }.getOrDefault(emptyList())
    }

    private fun saveInternal(file: File, items: List<CapturedNotification>) {
        runCatching {
            val tmp = File(file.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(json.encodeToString(NotificationInboxPayload(items)), Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(json.encodeToString(NotificationInboxPayload(items)), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}

/**
 * Optional local-only NotificationListenerService that records recent non-ongoing
 * notifications into an on-device ring buffer for Agent digest queries.
 */
class NotificationInboxService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        _connected.value = true
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        _connected.value = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val item = sbn ?: return
        val pkg = item.packageName ?: return
        if (pkg == packageName || item.isOngoing) return
        val notif = item.notification ?: return
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return

        val extras = notif.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return

        val appLabel = runCatching {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)

        NotificationInboxStore.append(
            applicationContext,
            CapturedNotification(
                packageName = pkg,
                appLabel = appLabel,
                title = title.take(120),
                text = text.take(400),
                postedAt = item.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()
            )
        )
    }

    companion object {
        private val _connected = MutableStateFlow(false)
        val connected: StateFlow<Boolean> = _connected.asStateFlow()
    }
}
