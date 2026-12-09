package com.smarttimer.exact

/**
 * 远程指令解析（短信 / 云端共用同一套语法）。
 *
 * 指令以「定时器」开头，分隔符支持空格、#、逗号、顿号：
 *
 *   定时器 状态
 *   定时器 应用列表        （返回被控手机上可启动的应用，供控制台下拉选择）
 *   定时器 帮助
 *   定时器 启用 <名称或编号>
 *   定时器 停用 <名称或编号>
 *   定时器 删除 <名称或编号>
 *   定时器 时间 <名称或编号> 08:30
 *   定时器 重复 <名称或编号> 每天|工作日|周末|仅一次|周一三五
 *   定时器 新增 <名称> 08:30 [每天|工作日|周末|仅一次|周一三五]
 *             [应用=包名或应用名] [精度=准时/提前/延后] [打开=是/否]
 *             （重复规则可省略＝仅一次；可选项顺序不限，和手机端新增表单一一对应）
 *   定时器 全部启用
 *   定时器 全部停用
 *
 * 名称可换成定时编号，用于同名定时精确定位（编号见「定时器 状态」或控制台每条前的 #）：
 *   定时器 停用 #552382
 *   定时器 时间 552382 08:30
 *
 * 非白名单来源必须带口令：口令紧跟在「定时器」后面：
 *   定时器 abc123 启用 上班打卡
 *   定时器#abc123#启用#上班打卡
 */
object RemoteCommandParser {

    enum class Kind {
        STATUS, APPS, HELP, ENABLE, DISABLE, DELETE, SET_TIME, SET_REPEAT, ADD, ENABLE_ALL, DISABLE_ALL
    }

    data class Command(
        val kind: Kind,
        /** 目标定时名称（ENABLE/DISABLE/DELETE/SET_TIME/SET_REPEAT/ADD） */
        val target: String? = null,
        /** SET_TIME 的小时/分钟 */
        val hour: Int = -1,
        val minute: Int = -1,
        /** SET_REPEAT / ADD 的重复规则 */
        val repeat: RepeatRule? = null,
        /** ADD 可选：目标应用（包名或应用显示名），来自「应用=xxx」 */
        val launchPackage: String? = null,
        /** ADD 可选：触发精度，来自「精度=准时/提前/延后」 */
        val jitter: JitterMode? = null,
        /** ADD 可选：到点是否自动打开应用，来自「打开=是/否」 */
        val launchApp: Boolean? = null,
        /** 原始文本，出错提示用 */
        val raw: String
    )

    /** 解析失败的原因短语 */
    class ParseException(message: String) : Exception(message)

    /** 指令起始关键字 */
    private const val KEYWORD = "定时器"

    /** ADD 可选项：值里的「=」不会被拆开（split 只按空格/#/中文标点切） */
    private fun optionValue(token: String, vararg keys: String): String? {
        val idx = token.indexOf('=')
        if (idx < 0) return null
        val key = token.substring(0, idx).lowercase()
        return if (keys.any { it.lowercase() == key }) token.substring(idx + 1).trim() else null
    }

    fun isCommand(text: String): Boolean =
        text.trim().startsWith(KEYWORD)

    /**
     * 把目标 token 解释成定时编号：支持 `#552382`、`id:552382`、`552382`（纯数字）。
     * 返回 null 表示这是名称，交给 [RemoteCommandExecutor] 按名称匹配。
     * 编号由「定时器 状态」回执与网页/内置控制台每条定时前的 `#` 给出；
     * 多条定时同名时，只有用编号才能精确操作其中一条。
     */
    fun targetId(token: String): Int? {
        val t = token.trim()
        val digits = when {
            t.startsWith("#") -> t.removePrefix("#")
            t.startsWith("id:", ignoreCase = true) -> t.substring(3)
            t.isNotEmpty() && t.all { it.isDigit() } -> t
            else -> return null
        }
        return digits.trim().toIntOrNull()?.takeIf { it > 0 }
    }

    /**
     * @param body 已去掉「定时器」前缀并完成鉴权之后的参数部分
     */
    fun parseBody(body: String): Command {
        val tokens = body.split('#', ' ', '\t', '，', '、', '。')
            .map { it.trim() }
            .filter { it.isNotBlank() }
        if (tokens.isEmpty()) throw ParseException("缺少指令，例如「状态」或「启用 打卡」")

        return when (val head = tokens[0]) {
            "状态", "列表", "查看" -> Command(Kind.STATUS, raw = body)
            "应用列表", "应用", "应用清单", "apps" -> Command(Kind.APPS, raw = body)
            "帮助", "说明", "指令" -> Command(Kind.HELP, raw = body)
            "全部启用", "全开" -> Command(Kind.ENABLE_ALL, raw = body)
            "全部停用", "全关", "全部关闭" -> Command(Kind.DISABLE_ALL, raw = body)
            "启用", "开启", "打开" -> Command(Kind.ENABLE, target = requireTarget(tokens, "启用 打卡"), raw = body)
            "停用", "关闭", "禁用" -> Command(Kind.DISABLE, target = requireTarget(tokens, "停用 打卡"), raw = body)
            "删除" -> Command(Kind.DELETE, target = requireTarget(tokens, "删除 打卡"), raw = body)
            "时间", "改时间" -> {
                val name = tokens.getOrNull(1)
                    ?: throw ParseException("格式：时间 <名称> 08:30")
                val timeToken = tokens.getOrNull(2)
                    ?: throw ParseException("缺少时间，格式：时间 $name 08:30")
                val (h, m) = parseTime(timeToken)
                Command(Kind.SET_TIME, target = name, hour = h, minute = m, raw = body)
            }
            "重复", "改重复" -> {
                val name = tokens.getOrNull(1)
                    ?: throw ParseException("格式：重复 <名称> 工作日")
                val ruleToken = tokens.getOrNull(2)
                    ?: throw ParseException("缺少重复规则，格式：重复 $name 工作日")
                val rule = parseRepeat(ruleToken)
                    ?: throw ParseException("认不出「$ruleToken」，可用：每天 / 工作日 / 周末 / 仅一次 / 周一三五")
                Command(Kind.SET_REPEAT, target = name, repeat = rule.copy(hour = -1, minute = -1), raw = body)
            }
            "新增", "添加", "新加", "增加" -> {
                val name = tokens.getOrNull(1)
                    ?: throw ParseException("格式：新增 <名称> 08:30 工作日（名称不要带空格）")
                val timeToken = tokens.getOrNull(2)
                    ?: throw ParseException("缺少时间，格式：新增 $name 08:30 工作日")
                val (h, m) = parseTime(timeToken)
                // 第 4 个 token 起：重复规则 + 可选项，顺序不限，和手机端新增表单一一对应
                var rule = RepeatRule(RepeatMode.ONCE, 0, h, m)
                var pkg: String? = null
                var jitter: JitterMode? = null
                var launchApp: Boolean? = null
                tokens.drop(3).forEach { tok ->
                    val appValue = optionValue(tok, "应用", "app")
                    val jitterValue = optionValue(tok, "精度", "jitter")
                    val launchValue = optionValue(tok, "打开", "launch")
                    when {
                        appValue != null -> pkg = appValue.takeIf { it.isNotBlank() }
                        jitterValue != null -> jitter = when (jitterValue) {
                            "提前", "提前随机", "early" -> JitterMode.EARLY
                            "延后", "延后随机", "late" -> JitterMode.LATE
                            "准时", "none", "关" -> JitterMode.NONE
                            else -> throw ParseException("认不出精度「$jitterValue」，可用：准时 / 提前 / 延后")
                        }
                        launchValue != null -> launchApp = when (launchValue) {
                            "是", "开", "true", "1", "自动打开" -> true
                            "否", "关", "false", "0", "不打开" -> false
                            else -> throw ParseException("认不出打开选项「$launchValue」，可用：是 / 否")
                        }
                        else -> {
                            rule = (parseRepeat(tok)
                                ?: throw ParseException(
                                    "认不出「$tok」，可用：每天 / 工作日 / 周末 / 仅一次 / 周一三五，" +
                                        "或 应用=包名 / 精度=提前 / 打开=是"
                                )).copy(hour = h, minute = m)
                        }
                    }
                }
                Command(
                    Kind.ADD, target = name, hour = h, minute = m, repeat = rule,
                    launchPackage = pkg, jitter = jitter, launchApp = launchApp, raw = body
                )
            }
            else -> throw ParseException(
                "认不出指令「$head」，可用：状态 / 应用列表 / 帮助 / 启用 / 停用 / 删除 / 新增 / 时间 / 重复 / 全部启用 / 全部停用"
            )
        }
    }

    private fun requireTarget(tokens: List<String>, usage: String): String =
        tokens.getOrNull(1) ?: throw ParseException("缺少名称，格式：$usage")

    /** 支持 08:30 / 8点30 / 8点半 / 830 */
    fun parseTime(token: String): Pair<Int, Int> {
        val t = token.trim()
        Regex("(\\d{1,2})[点时:.：](\\d{1,2})分?").find(t)?.let {
            val h = it.groupValues[1].toInt()
            val m = it.groupValues[2].toInt()
            require(h in 0..23 && m in 0..59) { "时间超出范围：$token" }
            return h to m
        }
        Regex("(\\d{1,2})点半").find(t)?.let {
            val h = it.groupValues[1].toInt()
            require(h in 0..23) { "时间超出范围：$token" }
            return h to 30
        }
        Regex("(\\d{1,2})点整?").find(t)?.let {
            val h = it.groupValues[1].toInt()
            require(h in 0..23) { "时间超出范围：$token" }
            return h to 0
        }
        val digits = t.filter { it.isDigit() }
        if (digits.length == 3 || digits.length == 4) {
            val h = digits.take(digits.length - 2).toInt()
            val m = digits.takeLast(2).toInt()
            require(h in 0..23 && m in 0..59) { "时间超出范围：$token" }
            return h to m
        }
        throw ParseException("认不出时间「$token」，例如 08:30 / 8点半")
    }

    /** 每天 / 工作日 / 周末 / 仅一次 / 周一三五 / 星期六日 */
    fun parseRepeat(token: String): RepeatRule? {
        val t = token.trim()
        return when {
            t in listOf("仅一次", "一次", "一次就好") -> RepeatRule(RepeatMode.ONCE, 0, -1, -1)
            t in listOf("每天", "每日", "天天") -> RepeatRule(RepeatMode.DAILY, 0, -1, -1)
            t in listOf("工作日", "周一到周五", "周一至周五") -> RepeatRule(RepeatMode.WEEKDAYS, RepeatRule.MASK_WEEKDAYS, -1, -1)
            t in listOf("周末", "周六日", "周六周日") -> RepeatRule(RepeatMode.WEEKEND, RepeatRule.MASK_WEEKEND, -1, -1)
            else -> {
                // 周一三五 / 星期二四六 之类的组合
                val mask = parseWeekdays(t)
                if (mask != 0) RepeatRule(RepeatMode.CUSTOM, mask, -1, -1) else null
            }
        }
    }

    private fun parseWeekdays(token: String): Int {
        val t = token.replace("星期", "周").replace("礼拜", "周")
        if (!t.contains("周")) return 0
        var mask = 0
        var i = 0
        while (i < t.length) {
            val c = t[i]
            if (c == '周') {
                val next = t.getOrNull(i + 1) ?: break
                val bit = when (next) {
                    '日', '天' -> 0
                    '一' -> 1; '二' -> 2; '三' -> 3; '四' -> 4
                    '五' -> 5; '六' -> 6
                    else -> -1
                }
                if (bit >= 0) mask = mask or (1 shl bit)
                i += 2
            } else i += 1
        }
        return mask
    }
}
