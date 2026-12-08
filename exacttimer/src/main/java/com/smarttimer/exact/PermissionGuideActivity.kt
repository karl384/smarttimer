package com.smarttimer.exact

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 权限自检页：进入即探测，逐项显示「已就绪 / 未开启」，点一下直达对应系统页面，
 * 返回后自动刷新。真机（realme UI）首次使用建议逐项过一遍。
 */
class PermissionGuideActivity : Activity() {

    private data class Row(
        val key: String,
        val title: String,
        val hint: String,
        val check: () -> Boolean,
        val action: () -> Unit
    )

    private class Binding(
        val titleView: TextView,
        val statusView: TextView,
        val button: Button
    )

    private val bindings = mutableListOf<Binding>()
    private lateinit var summary: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        // Android 13+ 通知是运行时权限，进页面顺手要一次
        if (Build.VERSION.SDK_INT >= 33 && !TimerPermissions.areNotificationsEnabled(this)) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2001)
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun rows(): List<Row> = listOf(
        Row(
            "exact", "精准定时权限",
            "Android 12+ 需单独授权，否则到点可能延迟几分钟",
            { TimerPermissions.canScheduleExactAlarms(this) },
            { TimerPermissions.openExactAlarmSettings(this) }
        ),
        Row(
            "notify", "通知 + 铃声",
            "全屏提醒依赖通知，关闭后到点不会弹窗",
            { TimerPermissions.areNotificationsEnabled(this) && AlarmNotifier.isChannelEnabled(this) },
            { TimerPermissions.openNotificationSettings(this) }
        ),
        Row(
            "fullscreen", "全屏通知（来电式弹出）",
            "Android 14 起需单独开启，锁屏时才能直接亮屏弹窗",
            { TimerPermissions.canUseFullScreenIntent(this) },
            { TimerPermissions.openFullScreenIntentSettings(this) }
        ),
        Row(
            "battery", "电池优化白名单",
            "realme UI 会把后台应用冻住，加入白名单才稳定",
            { TimerPermissions.isIgnoringBatteryOptimizations(this) },
            { TimerPermissions.requestIgnoreBatteryOptimizations(this) }
        ),
        Row(
            "overlay", "悬浮窗（兜底通道）",
            "全屏通知被拒时，靠它把界面和钉钉拉起来",
            { TimerPermissions.canDrawOverlays(this) },
            { TimerPermissions.openOverlaySettings(this) }
        ),
        Row(
            "popup", "后台弹出界面（realme 必开）",
            "路径：应用详情 → 权限管理 → 特殊应用权限 → 后台弹出界面；关着到点弹不出界面",
            { bgPopupConfirmed() },
            {
                markBgPopupConfirmed()
                TimerPermissions.openBackgroundPopupSettings(this)
            }
        ),
        Row(
            "autostart", "自启动 / 允许后台活动",
            "系统无公开接口读取，请进设置手动确认",
            { TimerPermissions.isIgnoringBatteryOptimizations(this) },
            { TimerPermissions.openAutoStartSettings(this) }
        ),
        Row(
            "access", "无障碍服务（自动打卡）",
            "只有开启后才能替你点钉钉里的「工作台 → 考勤打卡 → 打卡」",
            { PunchService.isEnabled(this) },
            { PunchService.openSettings(this) }
        ),
        Row(
            "dingtalk", "钉钉已安装",
            "包名 com.alibaba.android.rimet",
            { DingTalkLauncher.isInstalled(this) },
            { DingTalkLauncher.openMarket(this) }
        )
    )

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFFF7F8FA.toInt())
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }

        root.addView(text("定时权限自检", 22f, 0xFF111827.toInt(), Typeface.BOLD))
        root.addView(text("${TimerVersion.display} · 定时模块 ${TimerVersion.MODULE_VERSION}", 12f, 0xFF9CA3AF.toInt(), Typeface.NORMAL).apply {
            setPadding(0, dp(6), 0, 0)
        })
        summary = text("", 13f, 0xFF6B7280.toInt(), Typeface.NORMAL).apply {
            setPadding(0, dp(8), 0, dp(16))
        }
        root.addView(summary)

        rows().forEach { row ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(Color.WHITE)
                setPadding(dp(16), dp(14), dp(12), dp(14))
            }
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val title = text(row.title, 16f, 0xFF111827.toInt(), Typeface.BOLD)
            val status = text("", 12f, 0xFF6B7280.toInt(), Typeface.NORMAL).apply {
                setPadding(0, dp(4), 0, 0)
            }
            texts.addView(title)
            texts.addView(status)
            card.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            val button = Button(this).apply {
                isAllCaps = false
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                text = "去开启"
                setOnClickListener { row.action() }
            }
            card.addView(button, LinearLayout.LayoutParams(dp(84), LinearLayout.LayoutParams.WRAP_CONTENT))

            root.addView(card, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) })

            root.addView(text(row.hint, 11f, 0xFF9CA3AF.toInt(), Typeface.NORMAL).apply {
                setPadding(dp(4), 0, dp(4), dp(14))
            })

            bindings.add(Binding(title, status, button))
        }

        val footer = TextView(this).apply {
            text = "钉钉拉不起来时按顺序检查：\n" +
                "1. 本页「后台弹出界面」——realme UI：设置 → 应用 → 应用管理 → 智能定时器 → " +
                "权限管理 → 特殊权限 → 后台弹出界面，打开；\n" +
                "2. 「电池 → 应用耗电管理」里允许本应用和钉钉后台活动，关闭「智能省电」「应用速冻」；\n" +
                "3. 手机有密码时，锁屏状态下钉钉会出现在锁屏后面，解锁后才会自动置前（本 App 已自动等待解锁）。\n\n" +
                "自动打卡没能点上去时：\n" +
                "1. 确认本页「无障碍服务」是「已就绪」（系统会在钉钉界面变化时把事件发给本 App）；\n" +
                "2. 在「自动打卡设置」里把打卡按钮文字改成你实际看到的文案（如「极速打卡」）；\n" +
                "3. 到点结果都会发通知；看到「已点击打卡按钮」但没读到结果时，打开钉钉确认一下即可。"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(0xFF6B7280.toInt())
            setPadding(0, dp(6), 0, 0)
            setTextIsSelectable(true)
        }
        root.addView(footer)

        setContentView(ScrollView(this).apply {
            addView(root)
            setBackgroundColor(0xFFF7F8FA.toInt())
        })
    }

    private fun refresh() {
        val list = rows()
        var ok = 0
        list.forEachIndexed { index, row ->
            val passed = runCatching { row.check() }.getOrDefault(false)
            if (passed) ok++
            bindings.getOrNull(index)?.let { b ->
                b.titleView.text = row.title
                b.statusView.text = if (passed) "已就绪 · ${row.hint}" else "未开启 · ${row.hint}"
                b.statusView.setTextColor(if (passed) 0xFF059669.toInt() else 0xFFDC2626.toInt())
                b.button.text = if (passed) "已开启" else "去开启"
                b.button.alpha = if (passed) 0.45f else 1f
                b.button.setOnClickListener { row.action() }
            }
        }
        summary.text = "已完成 $ok / ${list.size} 项。全部就绪后，定时到点会：亮屏 → 全屏提醒 → 打开钉钉 → 自动点打卡。"
        summary.visibility = View.VISIBLE
    }

    private fun text(value: String, size: Float, color: Int, style: Int): TextView =
        TextView(this).apply {
            text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(color)
            typeface = Typeface.create(Typeface.DEFAULT, style)
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /** 「后台弹出界面」系统读不到状态，只能记录用户是否已去设置里开过 */
    private fun bgPopupConfirmed(): Boolean =
        getSharedPreferences("smarttimer_ui", MODE_PRIVATE).getBoolean(KEY_BG_POPUP, false)

    private fun markBgPopupConfirmed() {
        getSharedPreferences("smarttimer_ui", MODE_PRIVATE).edit()
            .putBoolean(KEY_BG_POPUP, true)
            .apply()
    }

    private companion object {
        const val KEY_BG_POPUP = "bg_popup_confirmed"
    }
}
