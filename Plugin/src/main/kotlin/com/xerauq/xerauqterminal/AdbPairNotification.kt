package com.xerauq.xerauqterminal

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.Closeable
import java.util.UUID

internal class AdbPairNotification(
    context: Context, private val onCode: (String) -> Unit,
    private val onStatus: (String) -> Unit
) : Closeable {
    private val app = context.applicationContext
    private val manager = app.getSystemService(NotificationManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val tag = "xerauq-terminal-adb-${UUID.randomUUID()}"
    private val action = "${app.packageName}.XERAUQ_PAIR.${UUID.randomUUID()}"
    private val channelId = "xerauq_terminal_adb_pairing"
    private val key = "pairing_code"
    private var registered = false
    private var pending: PendingIntent? = null
    private val expiry = Runnable { close(); onStatus("Pairing notification expired. Open it again if needed.") }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!registered || intent.action != action) return
            val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(key)?.toString()?.trim().orEmpty()
            close()
            if (!code.matches(Regex("[0-9]{6}"))) {
                onStatus("Enter exactly six digits. Open the pairing notification again.")
                return
            }
            onCode(code)
        }
    }

    fun start(): Boolean {

        if (Build.VERSION.SDK_INT < 33 || manager == null ||
            app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED ||
            !manager.areNotificationsEnabled()) {
            onStatus("Pairing notification unavailable. Enable CodeAssist notifications, or use split screen.")
            return false
        }
        return try {
            manager.createNotificationChannel(
                NotificationChannel(
                    channelId,
                    "Terminal ADB pairing",
                    NotificationManager.IMPORTANCE_DEFAULT
                )
            )
            if (manager.getNotificationChannel(channelId)?.importance == NotificationManager.IMPORTANCE_NONE) {
                onStatus("Pairing notifications are disabled. Enable them in CodeAssist notification settings.")
                return false
            }
            app.registerReceiver(receiver, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
            registered = true

            val reply = PendingIntent.getBroadcast(
                app, 0, Intent(action).setPackage(app.packageName),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_ONE_SHOT
            )
            pending = reply
            val input = RemoteInput.Builder(key).setLabel("Six-digit code").build()
            val enter = Notification.Action.Builder(
                Icon.createWithResource(app, android.R.drawable.ic_menu_send),
                "Enter pairing code",
                reply
            )
                .addRemoteInput(input).setAllowGeneratedReplies(false).build()
            val notification = Notification.Builder(app, channelId)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("Xerauq Terminal · Wireless ADB")
                .setContentText("Open Wireless debugging, show the pairing code, then enter it here.")
                .setVisibility(Notification.VISIBILITY_SECRET)
                .setShowWhen(false).setOnlyAlertOnce(true).setLocalOnly(true)
                .setTimeoutAfter(120000).addAction(enter).build()
            manager.notify(tag, 1, notification)
            main.postDelayed(expiry, 120000)
            true
        } catch (_: Exception) {
            close()
            onStatus("Could not post pairing notification. Use split screen or enable CodeAssist notifications.")
            false
        }
    }

    override fun close() {
        main.removeCallbacks(expiry)
        pending?.cancel(); pending = null
        if (registered) {
            registered = false; runCatching { app.unregisterReceiver(receiver) }
        }
        runCatching { manager?.cancel(tag, 1) }
    }
}
