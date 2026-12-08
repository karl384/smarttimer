package com.smarttimer.exact

import java.util.Calendar

/** 重复方式 */
enum class RepeatMode {
    ONCE, DAILY, WEEKDAYS, WEEKEND, CUSTOM
}

/**
 * 重复规则。
 *
 * daysMask 位定义：bit0 = 周日、bit1 = 周一 …… bit6 = 周六，
 * 与 `Calendar.DAY_OF_WEEK - 1` 对齐（Calendar.SUNDAY = 1）。
 *
 * hour / minute 是「每天的哪个时刻」，与具体日期无关；
 * 一次性任务也存这两个值，用于界面上回显时间。
 */
data class RepeatRule(
    val mode: RepeatMode = RepeatMode.ONCE,
    val daysMask: Int = 0,
    val hour: Int = -1,
    val minute: Int = -1
) {

    val isRepeating: Boolean get() = mode != RepeatMode.ONCE

    fun matches(dayOfWeek: Int): Boolean = when (mode) {
        RepeatMode.ONCE -> false
        RepeatMode.DAILY -> true
        RepeatMode.WEEKDAYS -> dayOfWeek in Calendar.MONDAY..Calendar.FRIDAY
        RepeatMode.WEEKEND -> dayOfWeek == Calendar.SATURDAY || dayOfWeek == Calendar.SUNDAY
        RepeatMode.CUSTOM -> (daysMask and (1 shl (dayOfWeek - 1))) != 0
    }

    /**
     * 严格晚于 [nowMillis] 的下一次触发时刻，算不出来返回 null。
     *
     * 循环 9 天而不是 7 天：自定义只勾选一天、而今天那个点已经过去时，
     * 需要跨过今天再找，多留两天余量防边界。
     */
    fun nextTriggerAfter(nowMillis: Long): Long? {
        if (!isRepeating || hour !in 0..23 || minute !in 0..59) return null
        for (offset in 0..8) {
            val c = Calendar.getInstance().apply {
                timeInMillis = nowMillis
                add(Calendar.DAY_OF_YEAR, offset)
                set(Calendar.HOUR_OF_DAY, hour)
                set(Calendar.MINUTE, minute)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            if (c.timeInMillis <= nowMillis) continue
            if (!matches(c.get(Calendar.DAY_OF_WEEK))) continue
            return c.timeInMillis
        }
        return null
    }

    /** 简短描述：每天 / 工作日 / 周末 / 周一、周三 */
    fun label(): String = when (mode) {
        RepeatMode.ONCE -> "仅一次"
        RepeatMode.DAILY -> "每天"
        RepeatMode.WEEKDAYS -> "工作日"
        RepeatMode.WEEKEND -> "周末"
        RepeatMode.CUSTOM -> {
            val picked = WEEK_NAMES.filterIndexed { i, _ -> (daysMask and (1 shl i)) != 0 }
            if (picked.isEmpty()) "未选择" else picked.joinToString("、")
        }
    }

    companion object {
        /** 索引即 bit 位：0 = 周日 */
        val WEEK_NAMES = arrayOf("周日", "周一", "周二", "周三", "周四", "周五", "周六")

        const val MASK_WEEKDAYS = 0b0111110
        const val MASK_WEEKEND = 0b1000001
        const val MASK_ALL = 0b1111111
    }
}
