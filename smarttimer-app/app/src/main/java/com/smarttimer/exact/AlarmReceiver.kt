package com.smarttimer.exact

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/**
 * 到点入口：取任务 -> 发全屏通知 -> 重复任务排下一次 / 一次性任务清理。
 * 真正把钉钉拉到最前，由 AlarmRingActivity 在全屏前台完成。
 */
class AlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        // 优先用闹钟 Intent 里自带的任务信息，其次按 id 反查 Store，最后兜底
        val id = intent.getIntExtra(TimerSpec.EXTRA_ID, -1)
        val spec = TimerSpec.from(intent)
            ?: TimerStore.find(context, id)
            ?: TimerSpec(
                id = if (id >= 0) id else (System.currentTimeMillis() % Int.MAX_VALUE).toInt(),
                label = "定时提醒",
                triggerAtMillis = System.currentTimeMillis()
            )

        Log.i(TAG, "alarm fired: id=${spec.id}, label=${spec.label}")

        // 兜底：正常情况下停用时会取消闹钟，这里再拦一次，防止取消失败/竞态导致停用的任务响铃
        if (!spec.enabled) {
            Log.i(TAG, "alarm skipped: id=${spec.id} is disabled")
            return
        }

        AlarmNotifier.show(context, spec)

        // 全屏通知是主通道；但部分 ROM（realme UI / ColorOS 实测）即使「发送全屏通知」开关
        // 已打开，也会把通知降级成普通通知、不弹全屏界面。因此这里再无条件补一次
        // 后台直接拉起：只要用户开了「后台弹出界面」（或授予了悬浮窗），
        // 这条路就能把到点界面顶出来；两条路同时生效也只是 onNewIntent 重放，无副作用。
        val ok = TimerPermissions.startActivityFromBackground(
            context,
            AlarmRingActivity.intent(context, spec)
        )
        Log.i(TAG, "background ring start: $ok")

        // 重复任务：立刻排下一次（这次已消费掉），一次性任务：直接清理。
        // 注意时序：本次响铃用的 spec 已经通过 Intent 交给全屏页，重排不影响这次展示。
        // 重排会重新掷一次随机偏移，所以每次实际触发秒数都不同。
        val next = spec.nextOccurrenceAfterCurrent(System.currentTimeMillis())
        if (spec.isRepeating && next != null) {
            val nextSpec = spec.scheduledAt(next)
            TimerStore.upsert(context, nextSpec)
            val result = ExactAlarmScheduler.schedule(context, nextSpec)
            Log.i(TAG, "rescheduled: id=${nextSpec.id} base=${next.baseAt} at=${next.triggerAt} shift=${next.shiftSeconds}s result=$result")
        } else {
            TimerStore.remove(context, spec.id)
        }
    }

    private companion object {
        const val TAG = "SmartTimer"
    }
}
