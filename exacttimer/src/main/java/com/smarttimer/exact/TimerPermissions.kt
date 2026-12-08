package com.smarttimer.exact

import android.app.Activity
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

/**
 * 权限探测 + 一键跳转。所有判断题都做了版本/机型兜底，跳转失败会退到「应用详情页」。
 */
object TimerPermissions {

    // ---------- 状态查询 ----------

    /** 精确闹钟（Android 12+ 才有，之前默认允许） */
    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return am.canScheduleExactAlarms()
    }

    /** 全屏通知（Android 14 起单独授权），低版本为 true */
    fun canUseFullScreenIntent(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 34) return true
        val nm = context.getSystemService(NotificationManager::class.java) ?: return true
        return nm.canUseFullScreenIntent()
    }

    fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    fun areNotificationsEnabled(context: Context): Boolean =
        NotificationManagerCompat.from(context).areNotificationsEnabled()

    /** 综合评分，用于首页提示「x/5 已就绪」 */
    fun readiness(context: Context): Int {
        var n = 0
        if (canScheduleExactAlarms(context)) n++
        if (areNotificationsEnabled(context) && AlarmNotifier.isChannelEnabled(context)) n++
        if (canUseFullScreenIntent(context)) n++
        if (isIgnoringBatteryOptimizations(context) || canDrawOverlays(context)) n++
        if (DingTalkLauncher.isInstalled(context)) n++
        return n
    }

    const val READINESS_TOTAL = 5

    // ---------- 跳转 ----------

    /** 精确闹钟设置页（Android 12+） */
    fun openExactAlarmSettings(activity: Activity, requestCode: Int = 1001): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        return startForResult(
            activity,
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                .setData(Uri.parse("package:${activity.packageName}")),
            requestCode
        )
    }

    /** 全屏通知设置页（Android 14+） */
    fun openFullScreenIntentSettings(activity: Activity, requestCode: Int = 1002): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        val ok = startForResult(
            activity,
            Intent("android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT")
                .setData(Uri.parse("package:${activity.packageName}")),
            requestCode
        )
        return ok || openAppDetails(activity)
    }

    /** 悬浮窗（显示在其他应用上层） */
    fun openOverlaySettings(activity: Activity, requestCode: Int = 1003): Boolean =
        startForResult(
            activity,
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                .setData(Uri.parse("package:${activity.packageName}")),
            requestCode
        ) || openAppDetails(activity)

    /** 电池优化白名单 */
    fun requestIgnoreBatteryOptimizations(activity: Activity, requestCode: Int = 1004): Boolean =
        startForResult(
            activity,
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(Uri.parse("package:${activity.packageName}")),
            requestCode
        ) || startForResult(
            activity,
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            requestCode
        ) || openAppDetails(activity)

    /** 通知设置 */
    fun openNotificationSettings(activity: Activity, requestCode: Int = 1005): Boolean =
        startForResult(
            activity,
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
                .putExtra("android.provider.extra.APP_PACKAGE", activity.packageName),
            requestCode
        ) || openAppDetails(activity)

    /**
     * 自启动 / 允许后台活动。realme UI（含 GT Neo5）没有公开 API，
     * 这里按 ColorOS/realme UI 常见组件逐个尝试，全部失败则落到应用详情页。
     */
    fun openAutoStartSettings(activity: Activity, requestCode: Int = 1006): Boolean {
        val candidates = listOf(
            // realme UI / ColorOS 13+
            ComponentName("com.oplus.battery", "com.oplus.powermanager.fuelgaue.PowerUsageModelActivity"),
            ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity"),
            // 通用兜底：应用「电池」页面
            ComponentName("com.android.settings", "com.android.settings.Settings\$HighPowerApplicationsActivity")
        )
        for (c in candidates) {
            val i = Intent().setComponent(c)
            if (startForResult(activity, i, requestCode)) return true
        }
        return openAppDetails(activity)
    }

    /**
     * 「后台弹出界面」——realme UI / ColorOS 的私有权限，关闭时 startActivity 跨应用
     * 既不抛异常也不生效（这是"到点弹了提醒但钉钉不出来"的头号原因）。
     * 系统没有公开接口读取或跳转，只能按机型试组件，失败落到应用详情页。
     */
    fun openBackgroundPopupSettings(activity: Activity, requestCode: Int = 1008): Boolean {
        val candidates = listOf(
            ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.background.BackgroundAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.background.BackgroundAppListActivity"),
            ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity")
        )
        for (c in candidates) {
            if (startForResult(activity, Intent().setComponent(c), requestCode)) return true
        }
        return openAppDetails(activity, requestCode)
    }

    fun openAppDetails(activity: Activity, requestCode: Int = 1007): Boolean =
        startForResult(
            activity,
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.parse("package:${activity.packageName}")),
            requestCode
        )

    // ---------- 工具 ----------

    /** 从后台上下文直接拉起界面：需要「后台弹出界面」或悬浮窗权限，失败静默 */
    fun startActivityFromBackground(context: Context, intent: Intent): Boolean {
        val i = Intent(intent).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        )
        return try {
            context.startActivity(i)
            true
        } catch (t: Throwable) {
            android.util.Log.w("SmartTimer", "background start failed: ${t.message}")
            false
        }
    }

    private fun startForResult(activity: Activity, intent: Intent, requestCode: Int): Boolean {
        return try {
            activity.startActivityForResult(intent, requestCode)
            true
        } catch (t: Throwable) {
            false
        }
    }
}
