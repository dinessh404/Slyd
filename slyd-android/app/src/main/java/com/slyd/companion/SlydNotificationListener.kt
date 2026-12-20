package com.slyd.companion

import android.app.Notification
import android.content.pm.PackageManager
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class SlydNotificationListener : NotificationListenerService() {

    private val otpRegex = Regex("""\b(\d{4,8})\b""")
    private val otpContextRegex = Regex("""\b(otp|code|verification|verify|pin|passcode|login|auth)\b""", RegexOption.IGNORE_CASE)

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return

        val notif = sbn.notification ?: return
        if ((notif.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((notif.flags and Notification.FLAG_ONGOING_EVENT) != 0) return
        if (pkg == "android" || pkg == "com.android.systemui") return

        val store = SlydApp.instance.pairingStore
        if (!store.isNotificationSyncEnabled()) return
        if (store.getBlockedNotificationApps().contains(pkg)) return

        val extras = notif.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return

        val appName = runCatching {
            val ai = packageManager.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
            packageManager.getApplicationLabel(ai).toString()
        }.getOrElse {
            runCatching {
                @Suppress("DEPRECATION")
                val ai = packageManager.getApplicationInfo(pkg, 0)
                packageManager.getApplicationLabel(ai).toString()
            }.getOrDefault(pkg.substringAfterLast('.'))
        }

        val combined = "$title $text"
        val otp = if (otpContextRegex.containsMatchIn(combined)) {
            otpRegex.find(combined)?.groupValues?.getOrNull(1)
        } else {
            null
        }

        SlydApp.instance.transport.sendPhoneNotification(
            packageName = pkg,
            appName = appName,
            title = title,
            text = text,
            otp = otp,
            postTime = sbn.postTime
        )
    }
}
