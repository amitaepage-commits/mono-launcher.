package com.amit.mono

import android.service.notification.NotificationListenerService

/**
 * Exists only so Android lets Mono see the active media sessions (song, artist,
 * play buttons) for the music panel. It ignores the notifications themselves.
 */
class MediaListener : NotificationListenerService()
