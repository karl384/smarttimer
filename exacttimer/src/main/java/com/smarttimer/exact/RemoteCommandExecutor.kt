package com.smarttimer.exact

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 远程指令执行：把解析好的指令落到 TimerStore / AlarmManager 上，返回给用户的回执文本。
 * 短信通道与云端通道共用，行为与界面里的开关/编辑保持一致。
 */
object RemoteCommandExecutor {

    /** 执行指令，返回回执文本；异常时返回带原因的失败文本 */
    fun execute(context: Context, command: RemoteCommandParser.Command): String = try {
        when (command.kind) {
            RemoteCommandParser.Kind.STATUS -> statusText(context)
            RemoteCommandParser.Kind.APPS -> appsText(context)
            RemoteCommandParser.Kind.HELP -> helpText()
            RemoteCommandParser.Kind.ENABLE_ALL -> enableAll(context, true)
            RemoteCommandParser.Kind.DISABLE_ALL -> enableAll(context, false)
            RemoteCommandParser.Kind.ENABLE -> enable(context, command.target!!, true)
            RemoteCommandParser.Kind.DISABLE -> enable(context, command.target!!, false)
            RemoteCommandParser.Kind.DELETE -> delete(context, command.target!!)
            RemoteCommandParser.Kind.SET_TIME -> setTime(context, command)
            RemoteCommandParser.Kind.SET_REPEAT -> setRepeat(context, command)
            RemoteCommandParser.Kind.ADD -> add(context, command)
        }
    } catch (t: Throwable) {
        "执行失败：${t.message ?: t.javaClass.simpleName}"
    }

    // ---------------- 查询 ----------------

    private fun statusText(context: Context): String {
        val timers = TimerStore.all(context).sortedBy { it.triggerAtMillis }
        if (timers.isEmpty()) return "当前没有定时任务"
        val body = timers.joinToString("\n") { spec ->
            val state = if (spec.enabled) "✅" else "⛔"
            val head = if (spec.isRepeating) {
                "${spec.repeat.label()} ${hm(spec.repeat.hour, spec.repeat.minute)}"
            } else {
                fmt(spec.baseAtMillis, "MM-dd HH:mm")
            }
            val next = if (spec.enabled) {
                if (spec.isRepeating) "，下次 ${fmt(spec.triggerAtMillis, "MM-dd HH:mm")}" else ""
            } else "，已停用"
            "$state #${spec.id} $head 「${spec.label}」$next"
        }
        return "共 ${timers.size} 条定时：\n$body"
    }

    /**
     * 应用清单：返回可被拉起的应用，供控制台「远程新增」下拉选择。
     * 前綴 APPS| 后跟 JSON 数组，控制台识别这个前缀后直接填进下拉框，
     * 同时仍把可读文本拼在后面，短信/日志里也能看懂。
     */
    private fun appsText(context: Context): String {
        val apps = AppLauncher.launchableApps(context).take(200)
        val arr = org.json.JSONArray()
        apps.forEach { arr.put(org.json.JSONObject().apply {
            put("label", it.label)
            put("pkg", it.packageName)
        }) }
        val preview = apps.take(8).joinToString("、") { it.label }
        val more = if (apps.size > 8) " 等 ${apps.size} 个" else ""
        return "APPS|${arr}|已上报 ${apps.size} 个可拉起应用：$preview$more"
    }

    private fun helpText(): String = buildString {
        append("可用指令（以「定时器」开头）：\n")
        append("定时器 状态\n")
        append("定时器 应用列表（拉取本机可拉起的应用，供远程新增下拉选择）\n")
        append("定时器 启用 名称\n")
        append("定时器 停用 名称\n")
        append("定时器 删除 名称\n")
        append("定时器 时间 名称 08:30\n")
        append("定时器 重复 名称 工作日|每天|周末|周一三五\n")
        append("定时器 新增 名称 08:30 [工作日|每天|周末|仅一次] [应用=包名] [精度=提前|延后] [打开=是|否]\n")
        append("定时器 全部启用 / 全部停用\n")
        append("名称可换成编号 #12345（见「状态」回执）：定时器 停用 #552382，同名定时用编号精确操作")
    }

    // ---------------- 名称匹配 ----------------

    private fun match(context: Context, name: String): List<TimerSpec> {
        val all = TimerStore.all(context)
        if (name == "全部" || name == "所有") return all
        // 编号优先：同名定时可用 #552382 精确定位到其中一条
        RemoteCommandParser.targetId(name)?.let { id ->
            return all.filter { it.id == id }
        }
        val exact = all.filter { it.label == name }
        if (exact.isNotEmpty()) return exact
        return all.filter { it.label.contains(name) || name.contains(it.label) }
    }

    private fun matchOne(context: Context, name: String): Pair<TimerSpec?, String> {
        val hits = match(context, name)
        return when {
            hits.isEmpty() -> null to "没找到「$name」对应的定时，发「定时器 状态」查看全部编号"
            hits.size > 1 -> null to "有 ${hits.size} 条定时都匹配「$name」：" +
                hits.joinToString("、") { "「${it.label}」#${it.id}" } +
                "，请改用编号精确操作，例如「定时器 停用 #${hits.first().id}」"
            else -> hits[0] to ""
        }
    }

    // ---------------- 启用 / 停用 ----------------

    private fun enable(context: Context, name: String, turnOn: Boolean): String {
        val (spec, err) = matchOne(context, name)
        if (spec == null) return err
        if (!turnOn) {
            ExactAlarmScheduler.cancel(context, spec.id)
            TimerStore.upsert(context, spec.copy(enabled = false))
            return "已停用「${spec.label}」"
        }
        if (spec.enabled && spec.triggerAtMillis > System.currentTimeMillis()) {
            return "「${spec.label}」本来就是启用状态，下次 ${fmt(spec.triggerAtMillis, "MM-dd HH:mm")}"
        }
        val next = enableSpec(context, spec) ?: return "「${spec.label}」算不出下次触发时间"
        return "已启用「${next.label}」，下次 ${fmt(next.triggerAtMillis, "MM-dd HH:mm")}" + shift(next)
    }

    /** 与界面开关同一套逻辑：重复任务重算下一次；一次性任务过期则顺延一天 */
    private fun enableSpec(context: Context, spec: TimerSpec): TimerSpec? {
        val draft = spec.copy(enabled = true)
        val next = draft.withNextOccurrence(System.currentTimeMillis()) ?: postponeOnce(draft)
        next ?: return null
        TimerStore.upsert(context, next)
        ExactAlarmScheduler.schedule(context, next)
        return next
    }

    private fun postponeOnce(spec: TimerSpec): TimerSpec? {
        if (spec.isRepeating) return null
        val base = Calendar.getInstance().apply {
            timeInMillis = spec.baseAtMillis
            add(Calendar.DAY_OF_YEAR, 1)
        }.timeInMillis
        return spec.copy(baseAtMillis = base)
            .withNextOccurrence(System.currentTimeMillis())
    }

    private fun enableAll(context: Context, on: Boolean): String {
        val timers = TimerStore.all(context)
        if (timers.isEmpty()) return "当前没有定时任务"
        var changed = 0
        val names = mutableListOf<String>()
        timers.forEach { spec ->
            val target = if (on) spec.copy(enabled = true) else {
                ExactAlarmScheduler.cancel(context, spec.id)
                spec.copy(enabled = false)
            }
            if (on) {
                val next = if (spec.enabled && spec.triggerAtMillis > System.currentTimeMillis()) {
                    spec // 已启用且没过期的保持原样
                } else {
                    (spec.withNextOccurrence(System.currentTimeMillis()) ?: postponeOnce(spec))?.also {
                        ExactAlarmScheduler.schedule(context, it)
                    } ?: return@forEach
                }
                TimerStore.upsert(context, next.copy(enabled = true))
            } else {
                TimerStore.upsert(context, target)
            }
            changed += 1
            names += spec.label
        }
        return if (on) "已启用全部 $changed 条：${names.joinToString("、")}"
        else "已停用全部 $changed 条：${names.joinToString("、")}"
    }

    // ---------------- 删除 ----------------

    private fun delete(context: Context, name: String): String {
        val (spec, err) = matchOne(context, name)
        if (spec == null) return err
        ExactAlarmScheduler.cancel(context, spec.id)
        TimerStore.remove(context, spec.id)
        return "已删除「${spec.label}」"
    }

    // ---------------- 编辑 ----------------

    private fun setTime(context: Context, command: RemoteCommandParser.Command): String {
        val (spec, err) = matchOne(context, command.target!!)
        if (spec == null) return err
        val rule = if (spec.isRepeating) {
            spec.repeat.copy(hour = command.hour, minute = command.minute)
        } else {
            // 一次性任务：直接把基准挪到今天/明天的这个点
            spec.repeat.copy(hour = command.hour, minute = command.minute)
        }
        return applyChange(context, spec, rule = rule, changeLabel = "时间改为 ${hm(command.hour, command.minute)}")
    }

    private fun setRepeat(context: Context, command: RemoteCommandParser.Command): String {
        val (spec, err) = matchOne(context, command.target!!)
        if (spec == null) return err
        val parsed = command.repeat!!
        // 解析出的规则不带时刻，沿用原定时的时间；从「仅一次」改重复时时刻取原基准
        val cal = Calendar.getInstance().apply { timeInMillis = spec.baseAtMillis }
        val hour = if (parsed.hour in 0..23) parsed.hour
        else if (spec.repeat.hour in 0..23) spec.repeat.hour else cal.get(Calendar.HOUR_OF_DAY)
        val minute = if (parsed.minute in 0..59) parsed.minute
        else if (spec.repeat.minute in 0..59) spec.repeat.minute else cal.get(Calendar.MINUTE)
        val rule = parsed.copy(hour = hour, minute = minute)
        return applyChange(context, spec, rule = rule, changeLabel = "重复改为「${rule.label()}」")
    }

    /** 统一的变更入口：取消旧闹钟 → 重算触发时刻 → 落库重排 */
    private fun applyChange(
        context: Context,
        spec: TimerSpec,
        rule: RepeatRule,
        changeLabel: String
    ): String {
        val base = if (rule.isRepeating) {
            rule.nextTriggerAfter(System.currentTimeMillis())
        } else {
            nextOnceAt(context, rule.hour, rule.minute)
        }
        if (base == null) return "「${spec.label}」算不出下次触发时间，请检查时间/重复规则"
        val draft = spec.copy(
            repeat = rule,
            baseAtMillis = base,
            enabled = spec.enabled
        )
        val next = draft.withNextOccurrence(System.currentTimeMillis())
            ?: return "「${spec.label}」时间太近，加上随机提前量后已经过点了，请把时间往后调"
        // 改规则前必须撤旧闹钟，避免同 id 双份
        ExactAlarmScheduler.cancel(context, spec.id)
        TimerStore.upsert(context, next)
        if (next.enabled) ExactAlarmScheduler.schedule(context, next)
        val state = if (next.enabled) {
            "，下次 ${fmt(next.triggerAtMillis, "MM-dd HH:mm")}"
        } else {
            "（保持停用）"
        }
        return "「${spec.label}」已$changeLabel$state" + shift(next)
    }

    private fun nextOnceAt(context: Context, hour: Int, minute: Int): Long? {
        if (hour !in 0..23 || minute !in 0..59) return null
        return Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
        }.timeInMillis
    }

    // ---------------- 远程新增 ----------------

    /**
     * 新建一条定时：默认准时触发、拉起钉钉、自动打卡关闭（自动点击属于敏感能力，
     * 不允许远程打开），其余细节用户可以在手机上点条目继续编辑。
     */
    private fun add(context: Context, command: RemoteCommandParser.Command): String {
        val name = command.target?.trim().orEmpty()
        if (name.isBlank()) return "新增失败：名称不能为空"
        if (name.length > 40) return "新增失败：名称太长（最多 40 字）"
        // 同名会让「启用 打卡」这类按名称的指令匹配到多条，直接拒绝（现在可用 #编号 精确操作已有定时）
        if (TimerStore.all(context).any { it.label == name }) {
            return "已存在名为「$name」的定时，请换个名称；要改已有那条请用「定时器 时间 #编号 08:30」，编号见「定时器 状态」"
        }

        // 目标应用：包名或应用显示名，和手机端「到点打开 → 更换」是同一份列表。
        // 手机上没装就直接拒绝，避免建出一条到点拉不起来的定时。
        val wanted = command.launchPackage?.trim().orEmpty()
        val pkg = if (wanted.isBlank()) {
            AppLauncher.DINGTALK_PACKAGE
        } else {
            resolveApp(context, wanted)
                ?: return "新增失败：手机上找不到应用「$wanted」。请在控制台「打开应用」下拉里选，或填完整包名"
        }
        val appLabel = AppLauncher.labelOf(context, pkg) ?: pkg
        val jitter = when (command.jitter) {
            JitterMode.EARLY -> JitterRule.early()
            JitterMode.LATE -> JitterRule.late()
            else -> JitterRule()
        }
        val launchApp = command.launchApp ?: true

        val now = System.currentTimeMillis()
        val rule = command.repeat!!.copy(hour = command.hour, minute = command.minute)
        val base = (if (rule.isRepeating) {
            rule.nextTriggerAfter(now)
        } else {
            nextOnceAt(context, command.hour, command.minute)
        }) ?: return "新增失败：算不出下次触发时间，请检查时间与重复规则"

        val draft = TimerSpec(
            id = TimerStore.newId(context),
            label = name,
            triggerAtMillis = base,
            launchApp = launchApp,
            autoOpenSeconds = 3,
            repeat = rule,
            baseAtMillis = base,
            jitter = jitter,
            launchPackage = pkg,
            launchLabel = appLabel,
            punch = PunchRule.OFF,           // 自动点击需本机校准坐标，远程一律不开启
            enabled = true
        )
        val spec = draft.withNextOccurrence(now)
            ?: return "新增失败：时间太近，请把时间往后调"
        TimerStore.upsert(context, spec)
        ExactAlarmScheduler.schedule(context, spec)
        return "已新增「$name」：${rule.label()} ${hm(command.hour, command.minute)}，" +
            "下次 ${fmt(spec.triggerAtMillis, "MM-dd HH:mm")}；" +
            (if (launchApp) "到点打开「$appLabel」" else "仅提醒，不自动打开应用") +
            "，${jitter.label()}；自动打卡保持关闭"
    }

    /** 「应用=」既接受包名，也接受手机上报的应用显示名（控制台下拉里显示的是中文名） */
    private fun resolveApp(context: Context, value: String): String? {
        if (AppLauncher.isInstalled(context, value)) return value
        return AppLauncher.launchableApps(context)
            .firstOrNull { it.label.equals(value, ignoreCase = true) }
            ?.packageName
    }

    // ---------------- 工具 ----------------

    private fun shift(spec: TimerSpec): String {
        if (!spec.hasShift) return ""
        val abs = kotlin.math.abs(spec.shiftSeconds)
        val dir = if (spec.shiftSeconds < 0) "提前" else "延后"
        return "（$dir ${abs / 60} 分 ${abs % 60} 秒）"
    }

    private fun hm(h: Int, m: Int): String = String.format(Locale.US, "%02d:%02d", h, m)

    private fun fmt(millis: Long, pattern: String): String =
        SimpleDateFormat(pattern, Locale.SIMPLIFIED_CHINESE).format(Date(millis))
}
