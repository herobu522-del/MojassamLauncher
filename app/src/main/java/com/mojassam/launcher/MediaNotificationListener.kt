package com.mojassam.launcher

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class NowPlayingInfo(
    val title: String = "",
    val artist: String = "",
    val appPackage: String = ""
) {
    val isActive: Boolean get() = title.isNotBlank()
}

class MediaNotificationListener : NotificationListenerService() {

    companion object {
        private val _nowPlaying = MutableStateFlow(NowPlayingInfo())
        val nowPlaying: StateFlow<NowPlayingInfo> = _nowPlaying.asStateFlow()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val notification = sbn.notification ?: return
        val extras = notification.extras ?: return

        val isMedia = extras.containsKey(Notification.EXTRA_MEDIA_SESSION) ||
            notification.category == Notification.CATEGORY_TRANSPORT ||
            sbn.packageName.contains("youtube", ignoreCase = true) ||
            sbn.packageName.contains("spotify", ignoreCase = true) ||
            sbn.packageName.contains("music", ignoreCase = true) ||
            sbn.packageName.contains("anghami", ignoreCase = true)

        if (!isMedia) return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()

        if (title.isNotBlank()) {
            _nowPlaying.value = NowPlayingInfo(
                title = title,
                artist = text,
                appPackage = sbn.packageName.orEmpty()
            )
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.packageName == _nowPlaying.value.appPackage) {
            _nowPlaying.value = NowPlayingInfo()
        }
    }
}
