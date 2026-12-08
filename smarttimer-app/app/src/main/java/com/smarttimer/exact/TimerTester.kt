package com.smarttimer.exact

import android.content.Context

/**
 * 真机自测小工具，接在自己的「开发者选项 → 测试」按钮里用，
 * 免去等真实时间点，也不用导出广播接收器。
 */
object TimerTester {

    /** N 秒后触发一次（自动打开钉钉），用来验证整条链路是否通 */
    fun scheduleIn(
        context: Context,
        seconds: Int,
        label: String = "测试提醒",
        launchApp: Boolean = true
    ): TimerSpec {
        val spec = TimerSpec(
            id = (System.currentTimeMillis() % 100_000).toInt(),
            label = label,
            triggerAtMillis = System.currentTimeMillis() + seconds * 1000L,
            launchApp = launchApp,
            autoOpenSeconds = 2
        )
        TimerStore.upsert(context, spec)
        ExactAlarmScheduler.schedule(context, spec)
        return spec
    }

    /** 立刻弹全屏页（跳过闹钟，只测「全屏 + 拉钉钉」这一段） */
    fun fireNow(context: Context) {
        AlarmNotifier.show(
            context,
            TimerSpec(
                id = (System.currentTimeMillis() % 100_000).toInt(),
                label = "立即测试",
                triggerAtMillis = System.currentTimeMillis(),
                launchApp = true,
                autoOpenSeconds = 1
            )
        )
    }

    /** 当前挂着的任务，配合 `adb shell dumpsys alarm` 交叉验证 */
    fun pendingSummary(context: Context): String = TimerStore.dump(context)
}
