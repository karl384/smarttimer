package com.smarttimer.exact

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/**
 * 全屏通知（Full-Screen Intent）是「应用在后台/锁屏状态下合法弹出界面」的唯一官方通道，
 * 也是后面能把钉钉顺手拉到最前的跳板。
 */
object AlarmNotifier {

    const val CHANNEL_ID = "smart_timer_alarm"

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(CHANNEL_ID, "定时提醒", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "到点全屏提醒并可自动打开钉钉"
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            enableVibration(true)
            setBypassDnd(true)
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
        }
        nm.createNotificationChannel(channel)
    }

    fun show(context: Context, spec: TimerSpec) {
        ensureChannel(context)

        val fullIntent = AlarmRingActivity.intent(context, spec)
        val pi = PendingIntent.getActivity(
            context,
            spec.id,
            fullIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_timer)
            .setContentTitle(spec.label.ifBlank { "定时提醒" })
            .setContentText(
                if (spec.launchApp) "时间到了，正在唤醒${spec.launchLabel}…" else "时间到了"
            )
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(true)
            .setWhen(System.currentTimeMillis())
            .setShowWhen(true)
            .setFullScreenIntent(pi, true)   // 锁屏/后台直接弹全屏
            .setContentIntent(pi)

        try {
            NotificationManagerCompat.from(context).notify(spec.id, builder.build())
        } catch (t: Throwable) {
            // 未授予通知权限时会抛异常，别让广播崩掉
        }
    }

    fun cancel(context: Context, id: Int) {
        runCatching { NotificationManagerCompat.from(context).cancel(id) }
    }

    // ---------- 打卡结果 ----------

    const val CHANNEL_PUNCH = "smart_timer_punch"

    private fun ensurePunchChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_PUNCH) != null) return
        val channel = NotificationChannel(
            CHANNEL_PUNCH, "自动打卡结果", NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "自动点完打卡后告知结果，方便你确认是否需要手动补"
            setSound(null, null)
            enableVibration(false)
        }
        nm.createNotificationChannel(channel)
    }

    /**
     * 打卡是异步完成的，那时到点页通常已经退出，
     * 所以结果必须走通知，否则用户根本不知道到底点没点上。
     */
    fun showPunchResult(context: Context, title: String, message: String) {
        ensurePunchChannel(context)
        val content = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(
            context,
            PUNCH_NOTIFY_ID,
            content,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_PUNCH)
            .setSmallIcon(R.drawable.ic_timer)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pi)

        runCatching { NotificationManagerCompat.from(context).notify(PUNCH_NOTIFY_ID, builder.build()) }
    }

    private const val PUNCH_NOTIFY_ID = 10086

    /** 供自检页判断通道是否被用户手动关闭 */
    fun isChannelEnabled(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return NotificationManagerCompat.from(context).areNotificationsEnabled()
        }
        val nm = context.getSystemService(NotificationManager::class.java) ?: return false
        val ch = nm.getNotificationChannel(CHANNEL_ID) ?: return true
        return ch.importance != NotificationManager.IMPORTANCE_NONE
    }
}
