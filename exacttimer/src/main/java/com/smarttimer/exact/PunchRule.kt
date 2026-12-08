package com.smarttimer.exact

import org.json.JSONArray
import org.json.JSONObject

/**
 * 「到点自动打卡」配置。
 *
 * 定位很明确：它只替用户点一下本来要自己点的那个按钮。
 * 不绕过登录、不改定位、不做人脸 —— 公司要求定位/拍照/人脸时，
 * 流程仍然会停在钉钉的那一步等人处理，App 只负责把页面点到位。
 */
data class PunchRule(
    /** 是否启用「到点处理钉钉」 */
    val enabled: Boolean = false,
    /**
     * 是否真的去点打卡按钮。
     *
     * 默认 false —— 到点只把钉钉拉到考勤页，按钮由用户自己点。
     * 原因有两个：一是公司考勤有防作弊监测，自动点击可能被判违规；
     * 二是钉钉考勤页是 H5，位置靠校准得到，页面改版后可能点偏。
     * 需要自动点，必须在定时里显式打开（并且先做一次位置校准）。
     */
    val autoClick: Boolean = false,
    /** 是否自动导航：工作台 → 考勤打卡 → 打卡；关掉则只在当前页面找打卡按钮 */
    val navigate: Boolean = true,
    /** 打卡按钮的文案关键词，按顺序优先匹配（精确 > 前缀 > 包含） */
    val keywords: List<String> = DEFAULT_KEYWORDS,
    /** 每次页面切换后的等待时间，太短会点在还没渲染完的页面上 */
    val settleMs: Long = 1600L
) {

    val isOn: Boolean get() = enabled

    fun keywordList(): List<String> =
        keywords.map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { DEFAULT_KEYWORDS }

    fun label(): String = when {
        !enabled -> "不处理"
        !autoClick -> "打开考勤页"
        else -> "自动点打卡"
    }

    fun toJson(): JSONObject = JSONObject().apply {
        put(KEY_ON, enabled)
        put(KEY_CLICK, autoClick)
        put(KEY_NAV, navigate)
        put(KEY_KEYS, JSONArray(keywords))
        put(KEY_SETTLE, settleMs)
    }

    companion object {
        val DEFAULT_KEYWORDS = listOf("上班打卡", "下班打卡", "立即打卡", "打卡", "更新打卡")

        val OFF = PunchRule()

        /** 到点把钉钉拉到考勤页，但不点按钮 */
        val OPEN_ONLY = PunchRule(enabled = true, autoClick = false, navigate = true)

        /** 到点打开并自动点按钮（需先校准位置） */
        val ON = PunchRule(enabled = true, autoClick = true, navigate = true)

        internal const val KEY_ON = "on"
        internal const val KEY_CLICK = "click"
        internal const val KEY_NAV = "nav"
        internal const val KEY_KEYS = "keys"
        internal const val KEY_SETTLE = "settle"

        /** 从界面输入解析关键词：空格、逗号、顿号、斜杠、竖线都算分隔符 */
        fun parseKeywords(raw: String): List<String> =
            raw.split(' ', ',', '，', '、', '/', '|', ';', '；')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .ifEmpty { DEFAULT_KEYWORDS }

        fun fromJson(o: JSONObject?): PunchRule {
            if (o == null) return OFF
            val arr = o.optJSONArray(KEY_KEYS)
            val keys = buildList {
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        arr.optString(i).takeIf { it.isNotBlank() }?.let { add(it) }
                    }
                }
            }
            return PunchRule(
                enabled = o.optBoolean(KEY_ON, false),
                // 旧数据没有 click 字段 → 一律按「不点击」，升级后行为最安全
                autoClick = o.optBoolean(KEY_CLICK, false),
                navigate = o.optBoolean(KEY_NAV, true),
                keywords = keys.ifEmpty { DEFAULT_KEYWORDS },
                settleMs = o.optLong(KEY_SETTLE, 1600L)
            )
        }
    }
}
