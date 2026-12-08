package com.smarttimer.exact

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 重启 / 应用更新后，AlarmManager 里的闹钟会被系统清空，这里重新挂一遍。
 *
 * 重复任务不能简单按「时间已过」丢弃：重启期间错过的那次直接跳过，
 * 重新计算下一次即可（否则每天 9 点的任务重启一次就永久消失）。
 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED &&
            action != "android.intent.action.QUICKBOOT_POWERON"
        ) return

        val now = System.currentTimeMillis()
        TimerStore.all(context).forEach { spec ->
            // 停用的任务重启后保持停用，不挂闹钟
            if (!spec.enabled) return@forEach
            // 还没到点的保持原样（保留已经掷好的随机偏移），过期的按规则重算
            val restored = if (spec.triggerAtMillis > now) spec else spec.withNextOccurrence(now)
            if (restored == null) {
                TimerStore.remove(context, spec.id)
                return@forEach
            }
            if (restored.triggerAtMillis != spec.triggerAtMillis) {
                TimerStore.upsert(context, restored)
            }
            ExactAlarmScheduler.schedule(context, restored)
        }

        // 云端指令轮询的闹钟也会被重启清掉，按需恢复；实时服务一并拉起
        CloudCommandPoller.reschedule(context)
        CloudRealtimeService.start(context)
    }
}
