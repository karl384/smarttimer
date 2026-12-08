package com.smarttimer.exact

import android.content.Intent
import org.json.JSONObject
import kotlin.random.Random

/**
 * 一次排期结果：
 *  - [baseAt] 用户设定的基准时刻（例如每天 09:00）
 *  - [triggerAt] 真正交给 AlarmManager 的时刻（基准 ± 随机偏移）
 *  - [shiftSeconds] 本次偏移秒数，提前为负
 */
data class Occurrence(val baseAt: Long, val triggerAt: Long, val shiftSeconds: Int)

/**
 * 一条定时任务。
 *
 * 一次性任务：baseAtMillis 是唯一一次触发时刻，响过即删。
 * 重复任务：baseAtMillis 表示「下一次」的基准时刻，每次响过由 AlarmReceiver 重算。
 * triggerAtMillis 则是加了随机偏移后的实际触发时刻。
 */
data class TimerSpec(
    val id: Int,
    val label: String,
    /** 实际触发时刻（已含随机偏移），交给 AlarmManager 用这个 */
    val triggerAtMillis: Long,
    /** 到点是否自动把目标应用拉到最前 */
    val launchApp: Boolean = true,
    /** 全屏页上倒计时多少秒后自动拉起目标应用，0 = 立即 */
    val autoOpenSeconds: Int = 3,
    /** 重复规则；ONCE 表示一次性 */
    val repeat: RepeatRule = RepeatRule(),
    /** 用户设定的基准时刻（不含偏移） */
    val baseAtMillis: Long = triggerAtMillis,
    /** 触发精度：准时 / 提前 / 延后 */
    val jitter: JitterRule = JitterRule(),
    /** 本次实际偏移秒数，提前为负、延后为正，0 表示准时 */
    val shiftSeconds: Int = 0,
    /** 目标应用包名，默认钉钉 */
    val launchPackage: String = AppLauncher.DINGTALK_PACKAGE,
    /** 目标应用显示名，仅用于界面文案 */
    val launchLabel: String = AppLauncher.DINGTALK_LABEL,
    /** 到点后是否继续自动点打卡（仅钉钉考勤生效） */
    val punch: PunchRule = PunchRule.OFF,
    /** 是否启用；停用的任务不挂闹钟、到点不响，但保留配置 */
    val enabled: Boolean = true
) {

    val isRepeating: Boolean get() = repeat.isRepeating

    val hasShift: Boolean get() = shiftSeconds != 0

    /** 从现在起算的下一次排期（首次排期用） */
    fun nextOccurrence(now: Long, random: Random = Random.Default): Occurrence? {
        if (!repeat.isRepeating) return pick(baseAtMillis, now, random)
        val base = repeat.nextTriggerAfter(now) ?: return null
        return pick(base, now, random)
    }

    /**
     * 本次已经响过之后的下一次排期。
     * 必须以「本次基准」为锚点向后找，否则提前触发时（08:58 响）会把今天 09:00 当成下一次，
     * 造成同一时刻被反复排期。
     */
    fun nextOccurrenceAfterCurrent(now: Long, random: Random = Random.Default): Occurrence? {
        if (!repeat.isRepeating) return null
        val anchor = maxOf(now, baseAtMillis)
        val base = repeat.nextTriggerAfter(anchor) ?: return null
        return pick(base, now, random)
    }

    /** 应用随机偏移后的新 spec；算不出未来时刻返回 null */
    fun withNextOccurrence(now: Long, random: Random = Random.Default): TimerSpec? =
        nextOccurrence(now, random)?.let { scheduledAt(it) }

    fun scheduledAt(occ: Occurrence): TimerSpec = copy(
        triggerAtMillis = occ.triggerAt,
        baseAtMillis = occ.baseAt,
        shiftSeconds = occ.shiftSeconds
    )

    private fun pick(base: Long, now: Long, random: Random): Occurrence? {
        val shift = jitter.shiftSeconds(random)
        val at = base + shift * 1000L
        if (at > now) return Occurrence(base, at, shift)
        // 偏移后已经过点了（时间设得太近）→ 退回准时；准时也过了才算过期
        return if (base > now) Occurrence(base, base, 0) else null
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put(KEY_ID, id)
        put(KEY_LABEL, label)
        put(KEY_AT, triggerAtMillis)
        put(KEY_LAUNCH, launchApp)
        put(KEY_AUTO, autoOpenSeconds)
        put(KEY_REPEAT, repeat.mode.name)
        put(KEY_DAYS, repeat.daysMask)
        put(KEY_HOUR, repeat.hour)
        put(KEY_MINUTE, repeat.minute)
        put(KEY_BASE, baseAtMillis)
        put(KEY_JITTER, jitter.mode.name)
        put(KEY_JITTER_MIN, jitter.minSeconds)
        put(KEY_JITTER_MAX, jitter.maxSeconds)
        put(KEY_SHIFT, shiftSeconds)
        put(KEY_PKG, launchPackage)
        put(KEY_PKG_LABEL, launchLabel)
        put(KEY_PUNCH, punch.toJson())
        put(KEY_ENABLED, enabled)
    }

    /** 写进 Intent，供全屏页 / 闹钟广播读取 */
    fun writeTo(intent: Intent): Intent = intent.apply {
        putExtra(EXTRA_ID, id)
        putExtra(EXTRA_LABEL, label)
        putExtra(EXTRA_AT, triggerAtMillis)
        putExtra(EXTRA_LAUNCH, launchApp)
        putExtra(EXTRA_AUTO, autoOpenSeconds)
        putExtra(EXTRA_REPEAT, repeat.mode.name)
        putExtra(EXTRA_DAYS, repeat.daysMask)
        putExtra(EXTRA_HOUR, repeat.hour)
        putExtra(EXTRA_MINUTE, repeat.minute)
        putExtra(EXTRA_BASE, baseAtMillis)
        putExtra(EXTRA_JITTER, jitter.mode.name)
        putExtra(EXTRA_JITTER_MIN, jitter.minSeconds)
        putExtra(EXTRA_JITTER_MAX, jitter.maxSeconds)
        putExtra(EXTRA_SHIFT, shiftSeconds)
        putExtra(EXTRA_PKG, launchPackage)
        putExtra(EXTRA_PKG_LABEL, launchLabel)
        putExtra(EXTRA_PUNCH_ON, punch.enabled)
        putExtra(EXTRA_PUNCH_CLICK, punch.autoClick)
        putExtra(EXTRA_PUNCH_NAV, punch.navigate)
        putExtra(EXTRA_PUNCH_KEYS, punch.keywords.joinToString("|"))
        putExtra(EXTRA_PUNCH_SETTLE, punch.settleMs)
        putExtra(EXTRA_ENABLED, enabled)
    }

    companion object {
        const val EXTRA_ID = "com.smarttimer.exact.extra.ID"
        const val EXTRA_LABEL = "com.smarttimer.exact.extra.LABEL"
        const val EXTRA_AT = "com.smarttimer.exact.extra.AT"
        const val EXTRA_LAUNCH = "com.smarttimer.exact.extra.LAUNCH"
        const val EXTRA_AUTO = "com.smarttimer.exact.extra.AUTO"
        const val EXTRA_REPEAT = "com.smarttimer.exact.extra.REPEAT"
        const val EXTRA_DAYS = "com.smarttimer.exact.extra.DAYS"
        const val EXTRA_HOUR = "com.smarttimer.exact.extra.HOUR"
        const val EXTRA_MINUTE = "com.smarttimer.exact.extra.MINUTE"
        const val EXTRA_BASE = "com.smarttimer.exact.extra.BASE"
        const val EXTRA_JITTER = "com.smarttimer.exact.extra.JITTER"
        const val EXTRA_JITTER_MIN = "com.smarttimer.exact.extra.JITTER_MIN"
        const val EXTRA_JITTER_MAX = "com.smarttimer.exact.extra.JITTER_MAX"
        const val EXTRA_SHIFT = "com.smarttimer.exact.extra.SHIFT"
        const val EXTRA_PKG = "com.smarttimer.exact.extra.PKG"
        const val EXTRA_PKG_LABEL = "com.smarttimer.exact.extra.PKG_LABEL"
        const val EXTRA_PUNCH_ON = "com.smarttimer.exact.extra.PUNCH_ON"
        const val EXTRA_PUNCH_CLICK = "com.smarttimer.exact.extra.PUNCH_CLICK"
        const val EXTRA_PUNCH_NAV = "com.smarttimer.exact.extra.PUNCH_NAV"
        const val EXTRA_PUNCH_KEYS = "com.smarttimer.exact.extra.PUNCH_KEYS"
        const val EXTRA_PUNCH_SETTLE = "com.smarttimer.exact.extra.PUNCH_SETTLE"
        const val EXTRA_ENABLED = "com.smarttimer.exact.extra.ENABLED"

        internal const val KEY_ID = "id"
        internal const val KEY_LABEL = "label"
        internal const val KEY_AT = "at"
        internal const val KEY_LAUNCH = "launch"
        internal const val KEY_AUTO = "auto"
        internal const val KEY_REPEAT = "repeat"
        internal const val KEY_DAYS = "days"
        internal const val KEY_HOUR = "hour"
        internal const val KEY_MINUTE = "minute"
        internal const val KEY_BASE = "base"
        internal const val KEY_JITTER = "jitter"
        internal const val KEY_JITTER_MIN = "jitterMin"
        internal const val KEY_JITTER_MAX = "jitterMax"
        internal const val KEY_SHIFT = "shift"
        internal const val KEY_PKG = "pkg"
        internal const val KEY_PKG_LABEL = "pkgLabel"
        internal const val KEY_PUNCH = "punch"
        internal const val KEY_ENABLED = "enabled"

        fun from(intent: Intent): TimerSpec? {
            if (!intent.hasExtra(EXTRA_ID)) return null
            val at = intent.getLongExtra(EXTRA_AT, 0L)
            return TimerSpec(
                id = intent.getIntExtra(EXTRA_ID, 0),
                label = intent.getStringExtra(EXTRA_LABEL)?.takeIf { it.isNotBlank() } ?: "定时提醒",
                triggerAtMillis = at,
                launchApp = intent.getBooleanExtra(EXTRA_LAUNCH, true),
                autoOpenSeconds = intent.getIntExtra(EXTRA_AUTO, 3),
                repeat = RepeatRule(
                    mode = parseMode(intent.getStringExtra(EXTRA_REPEAT)),
                    daysMask = intent.getIntExtra(EXTRA_DAYS, 0),
                    hour = intent.getIntExtra(EXTRA_HOUR, -1),
                    minute = intent.getIntExtra(EXTRA_MINUTE, -1)
                ),
                baseAtMillis = intent.getLongExtra(EXTRA_BASE, at),
                jitter = JitterRule(
                    mode = parseJitter(intent.getStringExtra(EXTRA_JITTER)),
                    minSeconds = intent.getIntExtra(EXTRA_JITTER_MIN, 60),
                    maxSeconds = intent.getIntExtra(EXTRA_JITTER_MAX, 120)
                ),
                shiftSeconds = intent.getIntExtra(EXTRA_SHIFT, 0),
                launchPackage = intent.getStringExtra(EXTRA_PKG)?.takeIf { it.isNotBlank() }
                    ?: AppLauncher.DINGTALK_PACKAGE,
                launchLabel = intent.getStringExtra(EXTRA_PKG_LABEL)?.takeIf { it.isNotBlank() }
                    ?: AppLauncher.DINGTALK_LABEL,
                punch = PunchRule(
                    enabled = intent.getBooleanExtra(EXTRA_PUNCH_ON, false),
                    autoClick = intent.getBooleanExtra(EXTRA_PUNCH_CLICK, false),
                    navigate = intent.getBooleanExtra(EXTRA_PUNCH_NAV, true),
                    keywords = intent.getStringExtra(EXTRA_PUNCH_KEYS)
                        ?.split('|')?.filter { it.isNotBlank() }
                        ?: PunchRule.DEFAULT_KEYWORDS,
                    settleMs = intent.getLongExtra(EXTRA_PUNCH_SETTLE, 1600L)
                ),
                enabled = intent.getBooleanExtra(EXTRA_ENABLED, true)
            )
        }

        fun fromJson(o: JSONObject): TimerSpec {
            val at = o.optLong(KEY_AT)
            return TimerSpec(
                id = o.optInt(KEY_ID),
                label = o.optString(KEY_LABEL, "定时提醒"),
                triggerAtMillis = at,
                launchApp = o.optBoolean(KEY_LAUNCH, true),
                autoOpenSeconds = o.optInt(KEY_AUTO, 3),
                // 旧版本数据没有这些字段，自动落到默认值，升级不丢已有定时
                repeat = RepeatRule(
                    mode = parseMode(o.optString(KEY_REPEAT, null)),
                    daysMask = o.optInt(KEY_DAYS, 0),
                    hour = o.optInt(KEY_HOUR, -1),
                    minute = o.optInt(KEY_MINUTE, -1)
                ),
                baseAtMillis = o.optLong(KEY_BASE, at),
                jitter = JitterRule(
                    mode = parseJitter(o.optString(KEY_JITTER, null)),
                    minSeconds = o.optInt(KEY_JITTER_MIN, 60),
                    maxSeconds = o.optInt(KEY_JITTER_MAX, 120)
                ),
                shiftSeconds = o.optInt(KEY_SHIFT, 0),
                launchPackage = o.optString(KEY_PKG, AppLauncher.DINGTALK_PACKAGE)
                    .takeIf { it.isNotBlank() } ?: AppLauncher.DINGTALK_PACKAGE,
                launchLabel = o.optString(KEY_PKG_LABEL, AppLauncher.DINGTALK_LABEL)
                    .takeIf { it.isNotBlank() } ?: AppLauncher.DINGTALK_LABEL,
                punch = PunchRule.fromJson(o.optJSONObject(KEY_PUNCH)),
                // 旧版本数据没有 enabled 字段，默认启用，升级不丢已有定时
                enabled = o.optBoolean(KEY_ENABLED, true)
            )
        }

        private fun parseMode(raw: String?): RepeatMode =
            runCatching { RepeatMode.valueOf(raw ?: "") }.getOrDefault(RepeatMode.ONCE)

        private fun parseJitter(raw: String?): JitterMode =
            runCatching { JitterMode.valueOf(raw ?: "") }.getOrDefault(JitterMode.NONE)
    }
}
