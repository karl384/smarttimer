package com.smarttimer.exact

import kotlin.random.Random

/** 触发精度：准时 / 提前 / 延后 */
enum class JitterMode { NONE, EARLY, LATE }

/**
 * 触发时刻的随机偏移。
 *
 * 提前与延后都在 [minSeconds, maxSeconds] 区间内随机取一个整秒值，
 * 且**每次排期重新掷一次**：重复任务每天落在不同秒上，更像真人操作，也避免
 * 固定秒数被某些打卡系统识别为脚本。
 *
 * 偏移只影响真正交给 AlarmManager 的时刻，界面上的「设定时间」仍然是基准时刻，
 * 因此列表里能同时看到「每天 09:00」和「实际 08:58」。
 */
data class JitterRule(
    val mode: JitterMode = JitterMode.NONE,
    val minSeconds: Int = 0,
    val maxSeconds: Int = 300
) {

    val isRandom: Boolean get() = mode != JitterMode.NONE

    /** 本次偏移秒数，提前为负、延后为正 */
    fun shiftSeconds(random: Random = Random.Default): Int {
        if (!isRandom) return 0
        val lo = minSeconds.coerceAtLeast(0)
        val hi = maxSeconds.coerceAtLeast(lo)
        val value = if (hi == lo) lo else lo + random.nextInt(hi - lo + 1)
        return if (mode == JitterMode.EARLY) -value else value
    }

    fun label(): String = when (mode) {
        JitterMode.NONE -> "准时"
        JitterMode.EARLY -> "提前 ${rangeText()}"
        JitterMode.LATE -> "延后 ${rangeText()}"
    }

    /** 「0~5 分钟」；不足一分钟时用秒 */
    private fun rangeText(): String {
        val lo = minSeconds
        val hi = maxSeconds
        return if (lo % 60 == 0 && hi % 60 == 0) {
            "${lo / 60}~${hi / 60} 分钟"
        } else {
            "$lo~$hi 秒"
        }
    }

    companion object {
        /** 提前：5 分钟内随机 */
        fun early() = JitterRule(JitterMode.EARLY, 0, 300)

        /** 延后：5 分钟内随机 */
        fun late() = JitterRule(JitterMode.LATE, 0, 300)
    }
}
