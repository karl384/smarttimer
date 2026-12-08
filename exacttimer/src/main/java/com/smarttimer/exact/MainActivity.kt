package com.smarttimer.exact

import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private val ui = Handler(Looper.getMainLooper())

    private lateinit var clockView: TextView
    private lateinit var statusView: TextView
    private lateinit var statusCard: LinearLayout
    private lateinit var listView: LinearLayout
    private lateinit var emptyView: TextView
    private lateinit var summaryView: TextView
    private lateinit var calibButton: Button
    private lateinit var statusCardRemote: LinearLayout
    private lateinit var remoteSummary: TextView
    private lateinit var consoleDeviceView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()

        if (Build.VERSION.SDK_INT >= 33 && !TimerPermissions.areNotificationsEnabled(this)) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), RC_NOTIFY)
        }

        // adb 排查入口：adb shell am start -n com.smarttimer.exact/.MainActivity --ez dev_ring true
        // 等价于「到点」，用来在不等待真实时间的情况下验证 全屏页 → 拉起钉钉 这一段
        if (intent?.getBooleanExtra(EXTRA_DEV_RING, false) == true) {
            startActivity(
                AlarmRingActivity.intent(
                    this,
                    TimerSpec(999, "链路测试", System.currentTimeMillis(), launchApp = true, autoOpenSeconds = 2)
                )
            )
        }

        // adb 排查入口：--ez dev_alarm true → 3 秒后走真实闹钟链路（setAlarmClock + 全屏通知）
        if (intent?.getBooleanExtra(EXTRA_DEV_ALARM, false) == true) {
            TimerTester.scheduleIn(this, 3, "链路测试：打开钉钉", true)
            toast("3 秒后走真实闹钟链路")
        }

        // adb 排查入口：--ez dev_daily true → 建一条「每天」定时（1 分钟后），用来验证重复重排。
        // 可选参数：--ei dev_jitter 1|2（提前/延后 5 分钟内随机）、--es dev_pkg <包名>（目标应用）
        if (intent?.getBooleanExtra(EXTRA_DEV_DAILY, false) == true) {
            val c = Calendar.getInstance().apply { add(Calendar.MINUTE, 1) }
            val h = c.get(Calendar.HOUR_OF_DAY)
            val m = c.get(Calendar.MINUTE)
            val jitterMode = when (intent.getIntExtra(DEV_JITTER, 0)) {
                1 -> JitterMode.EARLY
                2 -> JitterMode.LATE
                else -> JitterMode.NONE
            }
            val pkg = intent.getStringExtra(DEV_PKG)?.takeIf { it.isNotBlank() }
                ?: AppLauncher.DINGTALK_PACKAGE
            val rule = RepeatRule(RepeatMode.DAILY, 0, h, m)
            val punchOnDev = intent.getBooleanExtra(EXTRA_DEV_PUNCH, false)
            val at = rule.nextTriggerAfter(System.currentTimeMillis())
            if (at != null) {
                val draft = TimerSpec(
                    id = nextId(), label = "每天测试", triggerAtMillis = at, launchApp = true,
                    autoOpenSeconds = 2, repeat = rule, baseAtMillis = at,
                    jitter = jitterOf(jitterMode),
                    launchPackage = pkg,
                    launchLabel = AppLauncher.labelOf(this, pkg) ?: pkg,
                    punch = if (punchOnDev) PunchRule.ON else PunchRule.OFF
                )
                val spec = draft.withNextOccurrence(System.currentTimeMillis())
                if (spec != null) {
                    TimerStore.upsert(this, spec)
                    ExactAlarmScheduler.schedule(this, spec)
                    toast("每天 ${timeText(h, m)}${shiftSuffix(spec)} · 下次 ${formatNext(spec.triggerAtMillis)}")
                    refresh()
                }
            }
        }
        // adb 排查入口：--ez dev_punch true → 立即走一次「拉起钉钉 + 自动点打卡」
        if (intent?.getBooleanExtra(EXTRA_DEV_PUNCH, false) == true) {
            ui.postDelayed({ testPunch() }, 400L)
        }

        // adb 排查入口：--ez dev_poll true → 立即执行一次云端指令轮询（不必等 5 分钟）
        if (intent?.getBooleanExtra(EXTRA_DEV_POLL, false) == true) {
            Thread { CloudCommandPoller.pollOnce(this) }.start()
            toast("已触发一次云端轮询")
        }

        // adb 排查入口：--ez dev_console true → 直接打开内置控制台（控制本机）
        if (intent?.getBooleanExtra(EXTRA_DEV_CONSOLE, false) == true) {
            startActivity(
                RemoteConsoleActivity.intent(this, RemoteSettings.deviceId(this), RemoteSettings.password(this))
            )
        }

        // 进程被杀 / 用户清理后台后，云端轮询的闹钟会和进程一起丢失。
        // 每次重新进入 App 都按需恢复一次，避免“云端开着却永远收不到指令”。
        CloudCommandPoller.reschedule(this)
    }

    override fun onStart() {
        super.onStart()
        ui.post(ticker)
    }

    override fun onStop() {
        ui.removeCallbacks(ticker)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refresh()
        // 在线更新：每天自动检查一次，发现新版本弹窗提示（手动入口在首页）
        AppUpdater.checkAuto(this)
    }

    private val ticker = object : Runnable {
        override fun run() {
            clockView.text = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            ui.postDelayed(this, 1000L)
        }
    }

    // ---------------- UI ----------------

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFFF4F5F7.toInt())
            setPadding(dp(20), dp(26), dp(20), dp(24))
        }

        root.addView(TextView(this).apply {
            text = TimerVersion.APP_NAME
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            setTextColor(0xFF111827.toInt())
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "v${TimerVersion.APP_VERSION} · 精准定时 · 每天/工作日重复 · 定时自动点击"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFF6B7280.toInt())
            setPadding(0, dp(6), 0, dp(16))
        })

        // 时钟
        val clockCard = card().apply { gravity = Gravity.CENTER_HORIZONTAL }
        clockView = TextView(this).apply {
            text = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 42f)
            setTextColor(0xFF111827.toInt())
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        clockCard.addView(clockView)
        clockCard.addView(TextView(this).apply {
            text = "时间到了会亮屏提醒，自动打开应用并按校准位置点击"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFF9CA3AF.toInt())
            setPadding(0, dp(6), 0, 0)
        })
        root.addView(clockCard, blockParams(top = 0))

        // 权限状态
        statusCard = card().apply {
            isClickable = true
            setOnClickListener { openGuide() }
        }
        statusView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(0xFFB45309.toInt())
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        statusCard.addView(statusView)
        statusCard.addView(TextView(this).apply {
            text = "点击逐项检查：精准闹钟 · 通知 · 全屏通知 · 电池白名单 · 后台弹出界面 · 无障碍（自动打卡）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(0xFF9CA3AF.toInt())
            setPadding(0, dp(5), 0, 0)
        })
        root.addView(statusCard, blockParams(top = 12))

        // 定时列表
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(22), dp(4), dp(10))
        }
        titleRow.addView(TextView(this).apply {
            text = "我的定时"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(0xFF111827.toInt())
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        summaryView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(0xFF9CA3AF.toInt())
        }
        titleRow.addView(summaryView)
        root.addView(titleRow)

        listView = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(listView, blockParams(top = 0))

        emptyView = TextView(this).apply {
            text = "还没有定时。点下面的「新建定时」，可以设成每天或工作日，到点自动打开钉钉。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFF9CA3AF.toInt())
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        root.addView(emptyView)

        // 底部按钮
        val primary = Button(this).apply {
            text = "＋ 新建定时"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(0xFF2563EB.toInt())
            }
            setOnClickListener { timerDialog() }
        }
        root.addView(primary, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(52)
        ).apply { topMargin = dp(20) })

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        }
        row.addView(Button(this).apply {
            text = "5 秒后测试"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setOnClickListener {
                TimerTester.scheduleIn(this@MainActivity, 5, "测试：打开钉钉", true)
                toast("5 秒后触发，请息屏试试")
                refresh()
            }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(Button(this).apply {
            text = "权限设置"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setOnClickListener { openGuide() }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(Button(this).apply {
            text = "测试拉起应用"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setOnClickListener { testLaunchApp() }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(row)

        // 自动打卡：设置（进入方式 / 按钮文字）+ 立即试一次
        val punchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, 0)
        }
        punchRow.addView(Button(this).apply {
            text = "自动打卡设置"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setOnClickListener {
                punchSettingsDialog(true, PunchRule.DEFAULT_KEYWORDS.joinToString(" ")) { _, _ -> }
            }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        punchRow.addView(Button(this).apply {
            text = "测试自动打卡"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setOnClickListener { testPunch() }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(punchRow)

        // 在线更新：手动检查（自动检查在 onResume 每天一次）
        root.addView(Button(this).apply {
            text = "检查更新"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setOnClickListener { AppUpdater.check(this@MainActivity, manual = true) }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })

        // 校准：钉钉考勤页是 H5，按钮位置只能靠截图 + 手点一次记住
        calibButton = Button(this).apply {
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setOnClickListener {
                pickApp("") { pkg, label ->
                    startActivity(
                        PunchCalibrateActivity.intent(this@MainActivity, pkg, label)
                    )
                }
            }
        }
        root.addView(calibButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))

        // 远程控制：短信指令 + 云端指令（状态卡片，点击进设置）
        statusCardRemote = card().apply {
            isClickable = true
            setOnClickListener { remoteSettingsDialog() }
        }
        remoteSummary = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        statusCardRemote.addView(remoteSummary)
        statusCardRemote.addView(TextView(this).apply {
            text = "点击设置：短信指令（白名单/口令）· 云端指令（5 分钟轮询）· " +
                "指令示例「定时器 状态」「定时器 停用 打卡」"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(0xFF9CA3AF.toInt())
            setPadding(0, dp(5), 0, 0)
        })
        root.addView(statusCardRemote, blockParams(top = 12))

        // 远程控制台：内置页面，可控制本机，也可输入另一台手机的「设备码 + 口令」去控制它
        val consoleCard = card()
        consoleCard.addView(TextView(this).apply {
            text = "远程控制台"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFF111827.toInt())
        })
        consoleDeviceView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(0xFF6B7280.toInt())
            setPadding(0, dp(4), 0, dp(8))
        }
        consoleCard.addView(consoleDeviceView)

        val consoleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        consoleRow.addView(Button(this).apply {
            text = "控制本机"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setOnClickListener {
                val pw = RemoteSettings.password(this@MainActivity)
                if (pw.isBlank()) {
                    toast("请先在「远程控制」里设置口令")
                    remoteSettingsDialog()
                } else {
                    startActivity(
                        RemoteConsoleActivity.intent(this@MainActivity, RemoteSettings.deviceId(this@MainActivity), pw)
                    )
                }
            }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        consoleRow.addView(Button(this).apply {
            text = "控制另一台手机"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setOnClickListener { remoteOtherDialog() }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        consoleCard.addView(consoleRow)
        root.addView(consoleCard, blockParams(top = 12))

        root.addView(TextView(this).apply {
            text = "真机提示：realme UI 需在「设置-电池-应用耗电管理」允许后台活动，并关闭智能省电、应用速冻；" +
                "钉钉本身也要允许后台活动，否则拉起后会被系统立即冻结。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(0xFF9CA3AF.toInt())
            setPadding(dp(4), dp(18), dp(4), 0)
        })

        setContentView(ScrollView(this).apply {
            setBackgroundColor(0xFFF4F5F7.toInt())
            addView(root)
        })
    }

    private fun timerRow(spec: TimerSpec): View {
        val card = card().apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // 点条目本体进入编辑（开关和删除有自己的点击，不冲突）
            isClickable = true
            isFocusable = true
            setOnClickListener { timerDialog(spec) }
        }
        val labelColor = if (spec.enabled) 0xFF111827.toInt() else 0xFF9CA3AF.toInt()
        val subColor = if (spec.enabled) 0xFF6B7280.toInt() else 0xFFB0B6BF.toInt()

        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val labelView = TextView(this).apply {
            text = spec.label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(labelColor)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        texts.addView(labelView)
        texts.addView(TextView(this).apply {
            text = timerSubtitle(spec)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(subColor)
            setPadding(0, dp(4), 0, 0)
        })
        card.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        // 开关：停用即取消闹钟（保留配置），启用按规则重算下次并重新挂闹钟
        card.addView(Switch(this).apply {
            isChecked = spec.enabled
            setPadding(dp(8), 0, 0, 0)
            setOnCheckedChangeListener { _, checked -> toggleTimer(spec, checked) }
        })

        card.addView(TextView(this).apply {
            text = "删除"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(0xFFDC2626.toInt())
            setPadding(dp(10), dp(8), dp(4), dp(8))
            setOnClickListener { confirmDelete(spec) }
        })
        return card
    }

    /** 一次性任务已过点：顺延到明天同一时刻（随机偏移重新掷），算不出返回 null */    private fun postponeOnce(spec: TimerSpec): TimerSpec? {
        if (spec.isRepeating) return null
        val base = Calendar.getInstance().apply {
            timeInMillis = spec.baseAtMillis
            add(Calendar.DAY_OF_YEAR, 1)
        }.timeInMillis
        return spec.copy(baseAtMillis = base)
            .withNextOccurrence(System.currentTimeMillis())
    }
    /** 每条定时独立启用 / 停用。停用取消闹钟但保留配置；启用重新算下次触发时刻。 */
    private fun toggleTimer(spec: TimerSpec, enable: Boolean) {
        if (!enable) {
            ExactAlarmScheduler.cancel(this, spec.id)
            TimerStore.upsert(this, spec.copy(enabled = false))
            toast("已停用「${spec.label}」，不再提醒")
            refresh()
            return
        }
        // 启用时 triggerAtMillis 可能已过期（停用期间跨过了触发点）：
        // 重复任务按规则重算下一次；一次性任务「顺延一天」，保留原有配置继续用。
        val draft = spec.copy(enabled = true)
        val next = draft.withNextOccurrence(System.currentTimeMillis()) ?: postponeOnce(draft)
        if (next == null) {
            toast("「${spec.label}」无法计算下次触发时间，请删除后重新新建")
            refresh()
            return
        }
        TimerStore.upsert(this, next)
        when (val result = ExactAlarmScheduler.schedule(this, next)) {
            ExactAlarmScheduler.Result.Exact ->
                toast("已启用「${next.label}」 · 下次 ${formatNext(next.triggerAtMillis)}")
            ExactAlarmScheduler.Result.InexactFallback -> {
                toast("已启用，但精确闹钟权限未开启，可能不准时")
                openGuide()
            }
            is ExactAlarmScheduler.Result.Failed ->
                toast("启用失败：${result.reason}")
        }
        refresh()
    }

    private fun refresh() {
        val ready = TimerPermissions.readiness(this)
        val total = TimerPermissions.READINESS_TOTAL
        statusView.text = if (ready >= total) {
            "权限已全部就绪，定时可以被精准触发"
        } else {
            "权限 $ready/$total 已就绪 · 点击逐项开启"
        }
        statusView.setTextColor(
            if (ready >= total) 0xFF059669.toInt() else 0xFFB45309.toInt()
        )

        calibButton.text = "校准点击位置（选应用 → 截图 → 点按钮）"
        calibButton.setTextColor(0xFF374151.toInt())

        // 远程控制状态摘要
        val sms = if (RemoteSettings.isSmsEnabled(this)) "短信开" else "短信关"
        val cloud = if (RemoteSettings.isCloudEnabled(this)) "云端开" else "云端关"
        val lastPoll = RemoteSettings.lastPollAt(this)
        val pollText = if (RemoteSettings.isCloudEnabled(this) && lastPoll > 0) {
            " · 上次轮询 " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(lastPoll))
        } else ""
        remoteSummary.text = "远程控制 · $sms · $cloud$pollText"
        val anyOn = RemoteSettings.isSmsEnabled(this) || RemoteSettings.isCloudEnabled(this)
        remoteSummary.setTextColor(
            if (anyOn) 0xFF059669.toInt() else 0xFF6B7280.toInt()
        )
        consoleDeviceView.text = buildString {
            append("本机设备码：")
            append(RemoteSettings.deviceId(this@MainActivity))
            append(" · 另一台手机装同款 App 后，填「设备码 + 口令」即可控制本机")
        }

        listView.removeAllViews()
        val timers = TimerStore.all(this).sortedBy { it.triggerAtMillis }
        emptyView.visibility = if (timers.isEmpty()) View.VISIBLE else View.GONE
        val disabled = timers.count { !it.enabled }
        summaryView.text = when {
            timers.isEmpty() -> ""
            disabled > 0 -> "共 ${timers.size} 条 · 停用 $disabled 条"
            timers.any { it.isRepeating } -> "共 ${timers.size} 条 · 含重复定时"
            else -> "共 ${timers.size} 条"
        }
        timers.forEach { listView.addView(timerRow(it), blockParams(top = 0)) }
    }

    // ---------------- 新建 / 编辑定时 ----------------

    /**
     * 新建或编辑一条定时。
     * [existing] 为 null 时是新建；传入已有任务则预填全部字段，保存后原地更新
     * （同 id、先取消旧闹钟再按新配置重排；编辑停用中的任务保持停用）。
     */
    private fun timerDialog(existing: TimerSpec? = null) {
        // 编辑时小时/分钟取基准时刻（一次性与重复任务都落在 baseAtMillis 上）
        val timeCal = existing?.let { Calendar.getInstance().apply { timeInMillis = it.baseAtMillis } }
        var mode = existing?.repeat?.mode ?: RepeatMode.DAILY
        var daysMask = existing?.repeat?.daysMask ?: RepeatRule.MASK_WEEKDAYS
        var hour = timeCal?.get(Calendar.HOUR_OF_DAY)
            ?: Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        var minute = timeCal?.get(Calendar.MINUTE) ?: 0
        var jitterMode = existing?.jitter?.mode ?: JitterMode.NONE
        var targetPkg = existing?.launchPackage ?: AppLauncher.DINGTALK_PACKAGE
        var targetLabel = existing?.launchLabel ?: AppLauncher.DINGTALK_LABEL
        var punchOn = existing?.punch?.enabled ?: false
        var punchClick = existing?.punch?.autoClick ?: false
        var punchNav = existing?.punch?.navigate ?: true
        var punchKeys = existing?.punch?.keywords?.joinToString(" ")
            ?: PunchRule.DEFAULT_KEYWORDS.joinToString(" ")
        // 先占位，控件里的点击回调引用它，等控件都建好后再赋值，避免局部函数前向引用问题
        var render: () -> Unit = {}
        // render() 会反向同步勾选状态，用它避免 onCheckedChange 递归
        var syncingCheck = false

        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(8), dp(22), dp(2))
        }

        box.addView(sectionLabel("提醒名称"))
        val input = EditText(this).apply {
            hint = "例如：打开钉钉打卡"
            setText(existing?.label ?: "打开钉钉打卡")
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(true)
        }
        box.addView(input)

        box.addView(sectionLabel("重复"))
        val quickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val quickChips = listOf(
            RepeatMode.ONCE to "仅一次",
            RepeatMode.DAILY to "每天",
            RepeatMode.WEEKDAYS to "工作日",
            RepeatMode.WEEKEND to "周末"
        ).map { (m, caption) ->
            val v = chipView(caption)
            quickRow.addView(v, chipParams())
            v.setOnClickListener {
                mode = m
                render()
            }
            m to v
        }
        box.addView(quickRow)

        // 点任一天即进入「自定义」，再点可多选；取消到空则退回「每天」
        val weekRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, 0)
        }
        val weekChips = (0..6).map { i ->
            val v = chipView(RepeatRule.WEEK_NAMES[i].removePrefix("周"))
            weekRow.addView(v, chipParams())
            v.setOnClickListener {
                val bit = 1 shl i
                if (mode == RepeatMode.CUSTOM) {
                    daysMask = daysMask xor bit
                    if (daysMask == 0) {
                        mode = RepeatMode.DAILY
                        daysMask = RepeatRule.MASK_WEEKDAYS
                    }
                } else {
                    mode = RepeatMode.CUSTOM
                    daysMask = bit
                }
                render()
            }
            v
        }
        box.addView(weekRow)

        box.addView(sectionLabel("时间"))
        val timeButton = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFF1D4ED8.toInt())
            setPadding(dp(18), dp(10), dp(18), dp(10))
            gravity = Gravity.CENTER
            background = rounded(0xFFEFF6FF.toInt(), 12)
            setOnClickListener {
                TimePickerDialog(
                    this@MainActivity,
                    { _, h, m ->
                        hour = h
                        minute = m
                        render()
                    },
                    hour, minute, true
                ).apply { setTitle("选择触发时间") }.show()
            }
        }
        box.addView(
            timeButton,
            LinearLayout.LayoutParams(dp(120), LinearLayout.LayoutParams.WRAP_CONTENT)
        )

        box.addView(sectionLabel("触发精度"))
        val jitterRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val jitterOptions = listOf(
            JitterMode.NONE to "准时",
            JitterMode.EARLY to "提前 5 分钟内",
            JitterMode.LATE to "延后 5 分钟内"
        ).map { (m, caption) ->
            val v = chipView(caption)
            jitterRow.addView(v, chipParams())
            v.setOnClickListener {
                jitterMode = m
                render()
            }
            m to v
        }
        box.addView(jitterRow)
        box.addView(TextView(this).apply {
            text = "提前 / 延后都在 5 分钟内随机取一个时刻，重复定时每天不在同一秒"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(0xFF9CA3AF.toInt())
            setPadding(0, dp(6), 0, 0)
        })

        box.addView(sectionLabel("到点打开"))
        val appRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val check = CheckBox(this).apply {
            text = "自动打开"
            isChecked = true
            setOnCheckedChangeListener { _, _ -> render() }
        }
        val appName = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(0xFF1D4ED8.toInt())
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(dp(4), 0, dp(4), 0)
        }
        val pickButton = TextView(this).apply {
            text = "更换"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(0xFF2563EB.toInt())
            setPadding(dp(12), dp(8), dp(4), dp(8))
            setOnClickListener {
                pickApp(targetPkg) { pkg, label ->
                    targetPkg = pkg
                    targetLabel = label
                    render()
                }
            }
        }
        appRow.addView(check, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        appRow.addView(appName)
        appRow.addView(pickButton)
        box.addView(appRow)

        box.addView(sectionLabel("到点自动点击"))
        val punchCheck = CheckBox(this).apply {
            text = "到点打开目标应用并处理"
            isChecked = punchOn
            setOnCheckedChangeListener { _, checked ->
                if (!syncingCheck) {
                    punchOn = checked
                    render()
                }
            }
        }
        box.addView(punchCheck)

        val clickCheck = CheckBox(this).apply {
            text = "自动点一下校准好的按钮（默认关闭）"
            isChecked = punchClick
            setOnCheckedChangeListener { _, checked ->
                if (!syncingCheck) {
                    punchClick = checked
                    render()
                }
            }
        }
        box.addView(clickCheck)

        val punchState = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(0xFF9CA3AF.toInt())
            setPadding(dp(2), dp(2), 0, 0)
            setOnClickListener {
                if (!PunchService.isEnabled(this@MainActivity)) {
                    PunchService.openSettings(this@MainActivity)
                    toast("在「已下载的应用」里找到「智能定时器 · 自动打卡」，打开它")
                }
            }
        }
        box.addView(punchState)

        val calibLink = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFF2563EB.toInt())
            setPadding(dp(2), dp(8), 0, 0)
            setOnClickListener {
                startActivity(
                    PunchCalibrateActivity.intent(this@MainActivity, targetPkg, targetLabel)
                )
            }
        }
        box.addView(calibLink)

        box.addView(TextView(this).apply {
            text = "文本兜底设置（进入方式 / 按钮文字）›"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFF2563EB.toInt())
            setPadding(dp(2), dp(8), 0, 0)
            setOnClickListener {
                punchSettingsDialog(punchNav, punchKeys) { nav, keys ->
                    punchNav = nav
                    punchKeys = keys
                    render()
                }
            }
        })

        val preview = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFF6B7280.toInt())
            setPadding(0, dp(12), 0, 0)
        }
        box.addView(preview)

        render = {
            quickChips.forEach { (m, v) -> styleChip(v, mode == m) }
            val mask = when (mode) {
                RepeatMode.WEEKDAYS -> RepeatRule.MASK_WEEKDAYS
                RepeatMode.WEEKEND -> RepeatRule.MASK_WEEKEND
                RepeatMode.CUSTOM -> daysMask
                else -> 0
            }
            weekChips.forEachIndexed { i, v ->
                styleChip(v, mode != RepeatMode.ONCE && (mask and (1 shl i)) != 0)
            }
            jitterOptions.forEach { (m, v) -> styleChip(v, jitterMode == m) }
            timeButton.text = timeText(hour, minute)
            appName.text = if (check.isChecked) targetLabel else "不打开"
            appName.setTextColor(
                if (check.isChecked) 0xFF1D4ED8.toInt() else 0xFF9CA3AF.toInt()
            )

            val dingTalk = targetPkg.startsWith(AppLauncher.DINGTALK_PACKAGE)
            if (punchCheck.isChecked != punchOn) {
                syncingCheck = true
                punchCheck.isChecked = punchOn
                syncingCheck = false
            }
            if (clickCheck.isChecked != punchClick) {
                syncingCheck = true
                clickCheck.isChecked = punchClick
                syncingCheck = false
            }
            val punchReady = check.isChecked
            punchCheck.isEnabled = punchReady
            punchCheck.alpha = if (punchReady) 1f else 0.45f
            clickCheck.isEnabled = punchReady && punchOn
            clickCheck.alpha = if (clickCheck.isEnabled) 1f else 0.45f

            val calib = PunchCalibrationStore.load(this, targetPkg)
            calibLink.text = if (calib != null) {
                "校准点击位置 ›  （${targetLabel}：已校准 ${calib.positionText()}）"
            } else {
                "校准点击位置 ›  （${targetLabel}：未校准）"
            }
            when {
                !PunchService.isEnabled(this) -> {
                    punchState.text = "未开启无障碍服务 · 点这里去开启（必须）"
                    punchState.setTextColor(0xFFDC2626.toInt())
                }
                !punchOn -> {
                    punchState.text = "到点只响铃 / 拉起应用，不自动点击"
                    punchState.setTextColor(0xFF9CA3AF.toInt())
                }
                !punchClick -> {
                    punchState.text = "已就绪：到点打开${targetLabel}，按钮由你自己点（最安全）"
                    punchState.setTextColor(0xFF059669.toInt())
                }
                calib == null -> {
                    punchState.text = "还没校准按钮位置 → 到点只会打开应用，不会点击 · 点下面「校准」"
                    punchState.setTextColor(0xFFDC2626.toInt())
                }
                else -> {
                    punchState.text = "已就绪：到点打开${targetLabel}并点 ${calib.positionText()}"
                    punchState.setTextColor(0xFF059669.toInt())
                }
            }

            preview.text = previewText(mode, daysMask, hour, minute, jitterMode)
        }
        render()

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "新建定时" else "编辑定时")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (mode == RepeatMode.CUSTOM && daysMask == 0) {
                    toast("请至少选择一个星期")
                    return@setOnClickListener
                }
                val rule = RepeatRule(mode, daysMask, hour, minute)
                val base = if (rule.isRepeating) {
                    rule.nextTriggerAfter(System.currentTimeMillis())
                } else {
                    nextOnceAt(hour, minute)
                }
                if (base == null) {
                    toast("无法计算下次触发时间")
                    return@setOnClickListener
                }
                val punchRule = if (punchCheck.isChecked && check.isChecked) {
                    PunchRule(
                        enabled = true,
                        autoClick = punchClick,
                        navigate = punchNav,
                        keywords = PunchRule.parseKeywords(punchKeys)
                    )
                } else {
                    PunchRule.OFF
                }
                // 编辑：沿用原 id 原地更新；新建：分配新 id
                val timerId = existing?.id ?: nextId()
                val draft = TimerSpec(
                    id = timerId,
                    label = input.text.toString().trim().ifBlank { "定时提醒" },
                    triggerAtMillis = base,
                    launchApp = check.isChecked,
                    autoOpenSeconds = 3,
                    repeat = rule,
                    baseAtMillis = base,
                    jitter = jitterOf(jitterMode),
                    launchPackage = targetPkg,
                    launchLabel = targetLabel,
                    punch = punchRule,
                    // 编辑停用中的任务：保存后保持停用，不自动启用
                    enabled = existing?.enabled ?: true
                )
                // 随机偏移在这里掷一次并落到 triggerAtMillis 上
                val spec = draft.withNextOccurrence(System.currentTimeMillis())
                if (spec == null) {
                    toast("时间太近，加上提前量后已经过点了，请把时间往后调")
                    return@setOnClickListener
                }
                // 改了时间/规则，旧闹钟必须先撤再挂，避免同 id 双份
                if (existing != null) ExactAlarmScheduler.cancel(this, existing.id)
                TimerStore.upsert(this, spec)

                if (!spec.enabled) {
                    toast("已保存「${spec.label}」（保持停用，打开开关后生效）")
                } else when (val result = ExactAlarmScheduler.schedule(this, spec)) {
                    ExactAlarmScheduler.Result.Exact ->
                        toast("已保存 ${rule.label()} ${timeText(hour, minute)}${shiftSuffix(spec)} · 下次 ${formatNext(spec.triggerAtMillis)}")
                    ExactAlarmScheduler.Result.InexactFallback -> {
                        toast("精确闹钟权限未开启，已按不精确时间排期")
                        openGuide()
                    }
                    is ExactAlarmScheduler.Result.Failed ->
                        toast("设置失败：${result.reason}")
                }
                refresh()
                dialog.dismiss()
                // 计划里带了自动打卡，但无障碍没开：现在就去开，否则到点只会拉起钉钉
                if (punchRule.enabled && !PunchService.isEnabled(this)) {
                    AlertDialog.Builder(this)
                        .setTitle("还差一步：开启无障碍服务")
                        .setMessage(
                            "自动点击靠系统的辅助功能完成。\n\n" +
                                "路径：设置 → 无障碍（辅助功能）→ 已下载的应用 → " +
                                "「智能定时器 · 自动打卡」→ 打开。\n\n" +
                                "它只做你校准过的那一次点击，不读取、不上传任何内容。"
                        )
                        .setPositiveButton("去开启") { _, _ -> PunchService.openSettings(this) }
                        .setNegativeButton("稍后", null)
                        .show()
                }
            }
        }
        dialog.show()
    }

    /**
     * 控制另一台手机：输入被控端的「设备码 + 口令」，打开内置控制台。
     * 支持直接把「设备码:口令」整串粘到第一栏，自动拆分。
     */
    private fun remoteOtherDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(10), dp(22), dp(2))
        }

        box.addView(sectionLabel("被控手机的设备码"))
        val idInput = EditText(this).apply {
            hint = "例如 st-7k3f9a，或直接粘贴 st-7k3f9a:口令"
            inputType = InputType.TYPE_CLASS_TEXT
            setTextColor(0xFF111827.toInt())
        }
        box.addView(idInput)

        box.addView(sectionLabel("被控手机的控制口令"))
        val pwInput = EditText(this).apply {
            hint = "在被控手机「远程控制」里设置的口令"
            inputType = InputType.TYPE_CLASS_TEXT
            setTextColor(0xFF111827.toInt())
        }
        box.addView(pwInput)

        box.addView(TextView(this).apply {
            text = "被控手机打开「远程控制台」区块即可看到自己的设备码。" +
                "同一台手机的口令也可用短信通道验证，两处一致。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(0xFF6B7280.toInt())
            setPadding(0, dp(8), 0, 0)
        })

        AlertDialog.Builder(this)
            .setTitle("控制另一台手机")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("打开控制台") { _, _ ->
                var id = idInput.text.toString().trim()
                var pw = pwInput.text.toString().trim()
                val sep = id.indexOfAny(charArrayOf(':', '：'))
                if (sep > 0) {
                    val tail = id.substring(sep + 1).trim()
                    id = id.substring(0, sep).trim()
                    if (pw.isBlank()) pw = tail
                }
                when {
                    id.isBlank() -> toast("请填写被控手机的设备码")
                    pw.isBlank() -> toast("请填写被控手机的口令")
                    else -> startActivity(RemoteConsoleActivity.intent(this, id, pw))
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /**
     * 远程控制设置：短信指令 + 云端指令。
     * 短信通道需要 RECEIVE_SMS / SEND_SMS 运行时权限；云端通道只依赖网络，
     * 开启后每 5 分钟轮询一次云端指令队列（Doze 下系统可能拉长到约 9 分钟）。
     */
    private fun remoteSettingsDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(10), dp(22), dp(2))
        }

        val smsCheck = CheckBox(this).apply {
            text = "短信指令控制（发短信到本机即可远程操作）"
            isChecked = RemoteSettings.isSmsEnabled(this@MainActivity)
        }
        box.addView(smsCheck)

        box.addView(sectionLabel("白名单手机号（空格/逗号分隔，这些号码免口令）"))
        val whitelistInput = EditText(this).apply {
            hint = "例如：13800000000 13900000000"
            setText(RemoteSettings.whitelist(this@MainActivity).joinToString(" "))
            inputType = InputType.TYPE_CLASS_PHONE
        }
        box.addView(whitelistInput)

        box.addView(sectionLabel("控制口令（白名单外的号码和云端指令都必须带上）"))
        val passwordInput = EditText(this).apply {
            hint = "例如 sms2024（建议 6 位以上，不要用生日）"
            setText(RemoteSettings.password(this@MainActivity))
            inputType = InputType.TYPE_CLASS_TEXT
        }
        box.addView(passwordInput)

        val cloudCheck = CheckBox(this).apply {
            text = "云端指令控制（网页控制台下发，本机每 5 分钟轮询一次）"
            isChecked = RemoteSettings.isCloudEnabled(this@MainActivity)
        }
        box.addView(cloudCheck)

        box.addView(sectionLabel("本机设备码（另一台手机要填这个码才能控制本机）"))
        val deviceInput = EditText(this).apply {
            hint = "例如 st-7k3f9a"
            setText(RemoteSettings.deviceId(this@MainActivity))
            inputType = InputType.TYPE_CLASS_TEXT
        }
        box.addView(deviceInput)
        box.addView(TextView(this).apply {
            text = "保持自动生成的随机码即可；两台手机千万不要设成同一个设备码，" +
                "否则会抢同一条云端指令。改码后旧状态不再对本机生效。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(0xFF9CA3AF.toInt())
            setPadding(0, dp(4), 0, dp(6))
        })

        box.addView(TextView(this).apply {
            text = buildString {
                append("指令都以「定时器」开头：\n")
                append("定时器 状态\n")
                append("定时器 启用 打卡 / 停用 打卡 / 删除 打卡\n")
                append("定时器 时间 打卡 08:30\n")
                append("定时器 重复 打卡 工作日 / 每天 / 周一三五\n")
                append("定时器 全部启用 / 全部停用\n")
                append("非白名单号码：定时器 口令 启用 打卡")
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(0xFF6B7280.toInt())
            setPadding(0, dp(10), 0, 0)
        })

        AlertDialog.Builder(this)
            .setTitle("远程控制")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("保存") { _, _ ->
                val enablingSms = smsCheck.isChecked
                RemoteSettings.setSmsEnabled(this, enablingSms)
                RemoteSettings.setCloudEnabled(this, cloudCheck.isChecked)
                RemoteSettings.setWhitelist(this, whitelistInput.text.toString())
                RemoteSettings.setPassword(this, passwordInput.text.toString())
                val appliedId = RemoteSettings.setDeviceId(this, deviceInput.text.toString())
                CloudCommandPoller.reschedule(this)
                // 开短信控制但权限还没给：现在就申请
                if (enablingSms && !hasSmsPermissions()) {
                    requestPermissions(SmsCommandReceiver.REQUIRED_PERMISSIONS, RC_SMS)
                }
                // 设备码/开关变了，立刻刷一次云端状态，控制台能马上看到新设备
                if (RemoteSettings.isCloudEnabled(this)) {
                    Thread { CloudCommandPoller.pollOnce(this) }.start()
                }
                toast("远程控制设置已保存 · 设备码 $appliedId")
                refresh()
            }
            .setNeutralButton("立即轮询") { _, _ ->
                if (!RemoteSettings.isCloudEnabled(this)) {
                    toast("请先勾选「云端指令控制」并保存")
                } else {
                    Thread { CloudCommandPoller.pollOnce(this) }.start()
                    toast("已触发一次云端轮询，稍后刷新控制台可看执行结果")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun hasSmsPermissions(): Boolean =
        SmsCommandReceiver.REQUIRED_PERMISSIONS.all {
            checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED
        }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == RC_SMS) {
            val granted = grantResults.isNotEmpty() &&
                grantResults.all { it == android.content.pm.PackageManager.PERMISSION_GRANTED }
            toast(if (granted) "短信权限已就绪，可以发指令试试" else "短信权限被拒绝，短信控制不会生效")
            refresh()
        }
    }

    private fun confirmDelete(spec: TimerSpec) {
        AlertDialog.Builder(this)
            .setTitle("删除定时")
            .setMessage(
                if (spec.isRepeating) "「${spec.label}」将不再按「${spec.repeat.label()}」重复提醒。"
                else "删除后这次提醒就不会再响。"
            )
            .setPositiveButton("删除") { _, _ ->
                ExactAlarmScheduler.cancel(this, spec.id)
                TimerStore.remove(this, spec.id)
                toast("已删除")
                refresh()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // ---------------- 文案 ----------------

    /** 列表副标题：每天 09:00 · 提前 1~2 分钟 · 下次 11-16 周一 08:58 · 应用 · 自动点击；停用后省略「下次」 */
    private fun timerSubtitle(spec: TimerSpec): String {
        val head = if (spec.isRepeating) {
            "${spec.repeat.label()} ${timeText(spec.repeat.hour, spec.repeat.minute)}"
        } else {
            formatNext(spec.baseAtMillis)
        }
        val jitter = if (spec.jitter.isRandom) " · ${spec.jitter.label()}" else ""
        val next = if (spec.enabled && spec.isRepeating) " · 下次 ${formatNext(spec.triggerAtMillis)}" else ""
        val action = if (spec.launchApp) " · ${spec.launchLabel}" else " · 仅提醒"
        val punch = if (spec.punch.enabled) " · ${spec.punch.label()}" else ""
        val body = head + jitter + action + punch
        return if (spec.enabled) head + jitter + next + action + punch else "已停用 · $body"
    }

    private fun previewText(
        mode: RepeatMode,
        daysMask: Int,
        hour: Int,
        minute: Int,
        jitterMode: JitterMode
    ): String {
        val rule = RepeatRule(mode, daysMask, hour, minute)
        val base = if (rule.isRepeating) rule.nextTriggerAfter(System.currentTimeMillis())
        else nextOnceAt(hour, minute)
        base ?: return "下次触发：——"

        val head = "下次触发：${rule.label()} ${formatNext(base)}"
        if (jitterMode == JitterMode.NONE) return head

        val lo = when (jitterMode) {
            JitterMode.EARLY -> base - 300_000L
            JitterMode.LATE -> base
            else -> base
        }
        val hi = when (jitterMode) {
            JitterMode.EARLY -> base
            JitterMode.LATE -> base + 300_000L
            else -> base
        }
        val timeFmt = SimpleDateFormat("HH:mm", Locale.SIMPLIFIED_CHINESE)
        return head + "\n实际：随机落在 " + timeFmt.format(Date(lo)) + "–" + timeFmt.format(Date(hi)) + " 之间"
    }

    private fun jitterOf(mode: JitterMode): JitterRule = when (mode) {
        JitterMode.EARLY -> JitterRule.early()
        JitterMode.LATE -> JitterRule.late()
        JitterMode.NONE -> JitterRule()
    }

    /** 「（提前 1 分 23 秒）」/「（延后 47 秒）」，准时返回空串 */
    private fun shiftSuffix(spec: TimerSpec): String {
        if (!spec.hasShift) return ""
        val abs = kotlin.math.abs(spec.shiftSeconds)
        val dir = if (spec.shiftSeconds < 0) "提前" else "延后"
        val amount = buildString {
            if (abs / 60 > 0) append(abs / 60).append(" 分 ")
            append(abs % 60).append(" 秒")
        }
        return "（$dir $amount）"
    }

    private fun pickApp(currentPkg: String, onPicked: (String, String) -> Unit) {
        val apps = AppLauncher.launchableApps(this)
        if (apps.isEmpty()) {
            toast("没找到可启动的应用")
            return
        }
        val items = apps.map { app ->
            if (app.packageName == currentPkg) "✓ ${app.label}" else app.label
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("选择到点要打开的应用")
            .setItems(items) { _, which ->
                val app = apps[which]
                onPicked(app.packageName, app.label)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 今天这个点已过就顺延到明天 */
    private fun nextOnceAt(hour: Int, minute: Int): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
    }.timeInMillis

    private fun timeText(hour: Int, minute: Int): String =
        if (hour < 0) "--:--" else String.format(Locale.US, "%02d:%02d", hour, minute)

    private fun formatNext(millis: Long): String =
        SimpleDateFormat("MM-dd EEE HH:mm", Locale.SIMPLIFIED_CHINESE).format(Date(millis))

    // ---------------- 控件工厂 ----------------

    private fun sectionLabel(caption: String): TextView = TextView(this).apply {
        text = caption
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTextColor(0xFF6B7280.toInt())
        setPadding(0, dp(14), 0, dp(6))
    }

    private fun chipView(caption: String): TextView = TextView(this).apply {
        text = caption
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setPadding(0, dp(8), 0, dp(8))
        styleChip(this, false)
    }

    private fun chipParams() = LinearLayout.LayoutParams(
        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
    ).apply { rightMargin = dp(6) }

    private fun styleChip(v: TextView, selected: Boolean) {
        v.background = rounded(
            if (selected) 0xFF2563EB.toInt() else 0xFFF3F4F6.toInt(), 10
        )
        v.setTextColor(if (selected) Color.WHITE else 0xFF4B5563.toInt())
        v.setTypeface(Typeface.DEFAULT, if (selected) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun rounded(color: Int, radius: Int): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color)
    }

    // ---------------- 工具 ----------------

    private fun openGuide() {
        startActivity(Intent(this, PermissionGuideActivity::class.java))
    }

    /**
     * 主界面里直接手动拉起一次钉钉，并把每一步的真实结果摆出来。
     * 这是排查「定时到点拉不起来」最快的办法：
     *  - 这里能拉起、到点拉不起 → 是前台/锁屏时序问题；
     *  - 这里也拉不起 → 是 realme 的「后台弹出界面」没开。
     */
    /**
     * 手动拉起任意应用，并把每一步的真实结果摆出来。
     * 排查「定时到点拉不起来」最快的办法：
     *  - 这里能拉起、到点拉不起 → 是前台/锁屏时序问题；
     *  - 这里也拉不起 → 是 realme 的「后台弹出界面」没开，或目标应用被冻结。
     */
    private fun testLaunchApp() {
        val apps = AppLauncher.launchableApps(this)
        if (apps.isEmpty()) {
            toast("没找到可启动的应用")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("测试拉起哪个应用")
            .setItems(apps.map { it.label }.toTypedArray()) { _, which ->
                val app = apps[which]
                val report = AppLauncher.launch(this, app.packageName)
                AlertDialog.Builder(this)
                    .setTitle(if (report.launched) "已发出启动请求" else "启动失败")
                    .setMessage(report.summary())
                    .setPositiveButton("关闭", null)
                    .setNeutralButton("去开权限") { _, _ -> openGuide() }
                    .show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /**
     * 自动打卡参数：进入方式 + 打卡按钮文字。
     * 不同公司/版本的钉钉考勤页按钮文案不完全一致（上班打卡 / 立即打卡 / 极速打卡），
     * 所以把关键词开放出来，用户看到什么就能填什么。
     */
    private fun punchSettingsDialog(
        initialNav: Boolean,
        initialKeys: String,
        onSave: (Boolean, String) -> Unit
    ) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(10), dp(22), dp(2))
        }
        val nav = CheckBox(this).apply {
            text = "自动进入：工作台 → 考勤打卡"
            isChecked = initialNav
        }
        box.addView(nav)
        box.addView(TextView(this).apply {
            text = "关掉后只在当前页面找打卡按钮（适合你已经把钉钉停在考勤页）。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(0xFF9CA3AF.toInt())
            setPadding(0, dp(2), 0, 0)
        })

        box.addView(sectionLabel("打卡按钮文字（空格分隔，靠前的优先匹配）"))
        val keys = EditText(this).apply {
            setText(initialKeys)
            hint = "上班打卡 下班打卡 立即打卡 打卡"
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine(false)
            maxLines = 2
        }
        box.addView(keys)
        box.addView(TextView(this).apply {
            text = "看到钉钉里的打卡按钮写的是什么，就填什么。带「考勤 / 记录 / 设置」等字样的入口会被自动跳过。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(0xFF9CA3AF.toInt())
            setPadding(0, dp(6), 0, 0)
        })

        AlertDialog.Builder(this)
            .setTitle("自动打卡设置")
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("保存") { _, _ -> onSave(nav.isChecked, keys.text.toString()) }
            .setNegativeButton("取消", null)
            .setNeutralButton(
                if (PunchService.isEnabled(this)) "无障碍已开启" else "去开无障碍"
            ) { _, _ ->
                if (!PunchService.isEnabled(this)) PunchService.openSettings(this)
            }
            .show()
    }

    /**
     * 立刻试一次完整打卡（不用等定时）：
     * 登记 → 拉起钉钉 → 无障碍自动点「工作台 → 考勤打卡 → 打卡」→ 结果走通知。
     */
    private fun testPunch() {
        if (!PunchService.isEnabled(this)) {
            AlertDialog.Builder(this)
                .setTitle("先开启无障碍服务")
                .setMessage(
                    "自动打卡需要「智能定时器 · 自动打卡」的辅助功能。\n\n" +
                        "路径：设置 → 无障碍（辅助功能）→ 已下载的应用 → " +
                        "「智能定时器 · 自动打卡」→ 打开。\n\n" +
                        "它只读取钉钉界面上的「工作台 / 考勤打卡 / 打卡」这些文字来定位按钮。"
                )
                .setPositiveButton("去开启") { _, _ -> PunchService.openSettings(this) }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        val spec = TimerSpec(
            id = 990,
            label = "打卡测试",
            triggerAtMillis = System.currentTimeMillis(),
            launchApp = true,
            autoOpenSeconds = 0,
            punch = PunchRule.ON
        )
        // 试运行：走到打卡按钮为止，不真点 —— 免得测试时把卡真打上（提前打下班卡算早退）
        val armed = PunchRunner.arm(this, spec, dryRun = true)
        val report = AppLauncher.launch(this, AppLauncher.DINGTALK_PACKAGE)
        toast(
            when {
                !armed -> "自动打卡没能启动，原因见通知"
                report.launched -> "试运行已开始：拉起钉钉并走到打卡按钮，不点击，结果看通知"
                else -> "钉钉没启动：${report.steps.lastOrNull()?.error ?: "被系统拦截"}"
            }
        )
    }

    private fun nextId(): Int {
        val used = TimerStore.all(this).mapTo(HashSet()) { it.id }
        var candidate = (System.currentTimeMillis() % 1_000_000).toInt()
        while (candidate in used) candidate += 1
        return candidate
    }

    private fun toast(text: String) {
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(Color.WHITE)
        }
        setPadding(dp(18), dp(16), dp(18), dp(16))
    }

    private fun blockParams(top: Int) = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = dp(top) }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private companion object {
        const val RC_NOTIFY = 3001
        const val RC_SMS = 3002
        const val EXTRA_DEV_RING = "dev_ring"
        const val EXTRA_DEV_ALARM = "dev_alarm"
        const val EXTRA_DEV_DAILY = "dev_daily"
        const val EXTRA_DEV_PUNCH = "dev_punch"
        const val EXTRA_DEV_POLL = "dev_poll"
        const val EXTRA_DEV_CONSOLE = "dev_console"
        const val DEV_JITTER = "dev_jitter"
        const val DEV_PKG = "dev_pkg"
    }
}
