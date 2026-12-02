package com.campapalooza.clips

import android.service.notification.NotificationListenerService

/**
 * Does nothing itself. Android only lets apps read other apps' media sessions (Spotify's
 * "now playing" + play/pause) if the user grants this listener "Notification access".
 */
class MediaListener : NotificationListenerService()
