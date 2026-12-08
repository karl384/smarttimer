package com.smarttimer.exact

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * 精准定时核心。
 *
 * 为什么用 setAlarmClock 而不是 setExact？
 *  - setAlarmClock 走的是「闹钟」通道：免 Doze、免省电策略降级、免厂商二次拦截，
 *    是 Android 上唯一能被系统当作"用户明确要求的准点事件"对待的接口。
 *  - 副作用是状态栏会出现闹钟图标，对定时器类应用是合理的。
 */
object ExactAlarmScheduler {

    const val ACTION_ALARM = "com.smarttimer.exact.ACTION_ALARM"

    sealed class Result {
        /** 精确闹钟，准点触发 */
        object Exact : Result()

        /** 精确闹钟权限被关，退化成不精确（可能延迟几分钟） */
        object InexactFallback : Result()

        data class Failed(val reason: String) : Result()
    }

    fun schedule(context: Context, spec: TimerSpec): Result {
        val app = context.applicationContext
        val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return Result.Failed("AlarmManager 不可用")

        // 时间可能因为进程被杀、手机重启而变旧；过期就按规则重算一次（含重新随机偏移）。
        val now = System.currentTimeMillis()
        val target = if (spec.triggerAtMillis > now) {
            spec
        } else {
            spec.withNextOccurrence(now) ?: return Result.Failed("触发时间已过期")
        }

        val op = alarmPendingIntent(app, target)
        val exactAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()

        return try {
            if (exactAllowed) {
                val showIntent = PendingIntent.getActivity(
                    app,
                    spec.id,
                    AlarmRingActivity.intent(app, target),
                    flags()
                )
                am.setAlarmClock(AlarmManager.AlarmClockInfo(target.triggerAtMillis, showIntent), op)
                Result.Exact
            } else {
                // 没有权限时不要静默失败：先挂上不精确的，同时由 UI 引导用户去开权限
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, target.triggerAtMillis, op)
                Result.InexactFallback
            }
        } catch (t: Throwable) {
            Result.Failed(t.message ?: t.javaClass.simpleName)
        }
    }

    fun cancel(context: Context, id: Int) {
        val app = context.applicationContext
        val am = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        // PendingIntent 匹配只看 component/action（extras 不参与），同 id 即可取消
        val i = Intent(app, AlarmReceiver::class.java).setAction(ACTION_ALARM)
        am.cancel(PendingIntent.getBroadcast(app, id, i, flags()))
        // 顺手取消全屏 showIntent，避免残留
        runCatching {
            PendingIntent.getActivity(
                app,
                id,
                AlarmRingActivity.intentPlaceholder(app, id),
                flags()
            ).cancel()
        }
    }

    /** 判断某个 id 当前是否还挂着（用于自检页，FLAG_NO_CREATE 表示只查询不创建） */
    fun isScheduled(context: Context, id: Int): Boolean {
        val app = context.applicationContext
        val i = Intent(app, AlarmReceiver::class.java).setAction(ACTION_ALARM)
        return PendingIntent.getBroadcast(
            app,
            id,
            i,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        ) != null
    }

    /** 任务信息必须写进 Intent：Receiver 不能只靠 id 反查（进程被杀后 Store 仍可兜底） */
    private fun alarmPendingIntent(context: Context, spec: TimerSpec): PendingIntent {
        val i = Intent(context, AlarmReceiver::class.java).setAction(ACTION_ALARM)
        spec.writeTo(i)
        return PendingIntent.getBroadcast(context, spec.id, i, flags())
    }

    private fun flags(): Int =
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
}
