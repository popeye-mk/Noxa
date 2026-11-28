package com.guardian.app

import android.app.Notification
import android.content.Context
import android.os.Build

/**
 * v1.17: `Notification.Builder(context, channel)` only exists from Android 8 (API 26). Noxa supports
 * Android 7 (API 24), where every notification - including the one that keeps protection running -
 * crashed the app before protection could start (audit of 28 Nov 2026). Android 7 has no channels,
 * so there the channel is simply not used.
 */
object Notif {
    fun builder(ctx: Context, channel: String): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, channel)
        else @Suppress("DEPRECATION") Notification.Builder(ctx)
}
