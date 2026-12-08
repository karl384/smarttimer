package com.smarttimer.exact

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 到点全屏页。它存在的意义不只是「提醒」：
 * Android 10+ 只允许前台应用启动别的应用界面，所以这个页面必须先成为前台，
 * 再借自己的前台身份把钉钉拉到最前。
 *
 * 之前拉不起来的三个真实原因，这里逐一处理：
 *  1. 上一版 startActivity 成功后立刻 finishAndRemoveTask()，把「自己」撤掉的时机
 *     早于钉钉上前的动画，结果系统回落到桌面/锁屏 → 看起来像没拉起。
 *     现在改由 onPause / hasWindowFocus 判定「确实离开前台」后再延时退出。
 *  2. 锁屏状态下钉钉没有 showWhenLocked，启动后仍在锁屏后面，用户只看到锁屏。
 *     现在先 requestDismissKeyguard，锁着就暂停倒计时，解锁瞬间再拉起。
 *  3. realme UI 的「后台弹出界面」关闭时，startActivity 既不报错也不生效。
 *     现在拉起后自检焦点，没变化就换显式组件重试一次，仍失败则明确告诉用户该开哪个开关。
 */
class AlarmRingActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())

    private lateinit var statusView: TextView
    private lateinit var primaryButton: Button
    private lateinit var closeButton: Button
    private lateinit var guideButton: Button
    private lateinit var diagView: TextView

    private var spec: TimerSpec = TimerSpec(0, "定时提醒", 0L)
    private var remaining = 0
    private var flowStarted = false
    private var launchRequested = false
    private var retried = false
    private var waitingUnlock = false
    private var finishing = false

    companion object {
        private const val ACTION_RING = "com.smarttimer.exact.ACTION_RING"

        /** 拉起后多久检查一次「是否真的切到前台」 */
        private const val VERIFY_DELAY = 900L

        fun intent(context: Context, spec: TimerSpec): Intent =
            spec.writeTo(Intent(context, AlarmRingActivity::class.java).setAction(ACTION_RING))

        /** 仅用于取消 PendingIntent：action/component 一致即视为同一个 PendingIntent */
        fun intentPlaceholder(context: Context, id: Int): Intent =
            Intent(context, AlarmRingActivity::class.java)
                .setAction(ACTION_RING)
                .putExtra(TimerSpec.EXTRA_ID, id)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prepareWindow()
        spec = TimerSpec.from(intent) ?: TimerSpec(0, "定时提醒", System.currentTimeMillis())
        buildUi()
    }

    override fun onResume() {
        super.onResume()
        if (!flowStarted) {
            flowStarted = true
            dismissKeyguard()
            startFlow()
        } else if (waitingUnlock && !isKeyguardLocked()) {
            // 用户解锁回来了，立刻补上这次拉起
            waitingUnlock = false
            openTargetApp(force = true)
        }
    }

    override fun onPause() {
        super.onPause()
        // 只有「已经发出过拉起请求」时的失焦才算成功交接；其余情况（弹权限页等）不动
        if (launchRequested && !finishing) scheduleFinish()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent ?: return
        setIntent(intent)
        TimerSpec.from(intent)?.let {
            spec = it
            handler.removeCallbacksAndMessages(null)
            flowStarted = true
            finishing = false
            retried = false
            launchRequested = false
            waitingUnlock = false
            dismissKeyguard()
            startFlow()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        AlarmNotifier.cancel(this, spec.id)
        super.onDestroy()
    }

    // ---------- 窗口 ----------

    private fun prepareWindow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** 解除锁屏遮挡：无密码时直接过，有密码则拉起验证界面 */
    private fun dismissKeyguard() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return
        if (!km.isKeyguardLocked) return
        runCatching {
            km.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() = Unit
                override fun onDismissCancelled() = Unit
                override fun onDismissError() = Unit
            })
        }
    }

    private fun isKeyguardLocked(): Boolean {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
        return km.isKeyguardLocked
    }

    // ---------- 界面 ----------

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xFF0B1120.toInt())
            setPadding(dp(24), dp(32), dp(24), dp(32))
        }

        root.addView(label("定时提醒", 15f, 0xFF8FA3BF.toInt(), Typeface.NORMAL))
        root.addView(label(spec.label.ifBlank { "时间到了" }, 30f, Color.WHITE, Typeface.BOLD).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(10))
        })
        root.addView(label(formatTime(spec.triggerAtMillis), 44f, 0xFF34D399.toInt(), Typeface.BOLD))
        if (spec.jitter.isRandom) {
            root.addView(label(shiftText(), 12f, 0xFF94A3B8.toInt(), Typeface.NORMAL).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(4), 0, 0)
            })
        }

        statusView = label("", 14f, 0xFF9CA3AF.toInt(), Typeface.NORMAL).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, dp(26))
        }
        root.addView(statusView)

        primaryButton = Button(this).apply {
            text = "立即打开${spec.launchLabel}"
            isAllCaps = false
            setOnClickListener { openTargetApp() }
        }
        closeButton = Button(this).apply {
            text = "关闭提醒"
            isAllCaps = false
            setOnClickListener { finishAlarm() }
        }
        guideButton = Button(this).apply {
            text = "开启「后台弹出界面」等权限"
            isAllCaps = false
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            visibility = android.view.View.GONE
            setOnClickListener {
                startActivity(Intent(this@AlarmRingActivity, PermissionGuideActivity::class.java))
            }
        }

        root.addView(primaryButton, LinearLayout.LayoutParams(dp(240), LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(closeButton, LinearLayout.LayoutParams(dp(240), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })
        root.addView(guideButton, LinearLayout.LayoutParams(dp(240), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
        })

        diagView = label("", 10f, 0xFF64748B.toInt(), Typeface.NORMAL).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(22), 0, 0)
            setTextIsSelectable(true)
        }
        root.addView(diagView)

        setContentView(root)
    }

    private fun label(text: String, size: Float, color: Int, style: Int): TextView =
        TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(color)
            typeface = Typeface.create(Typeface.DEFAULT, style)
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun formatTime(millis: Long): String =
        if (millis <= 0L) "--:--" else SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(millis))

    /** 「设定 09:00:00 · 提前 1 分 23 秒（提前 1~2 分钟）」 */
    private fun shiftText(): String {
        val base = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(spec.baseAtMillis))
        if (!spec.hasShift) return "设定 $base · ${spec.jitter.label()}"
        val abs = kotlin.math.abs(spec.shiftSeconds)
        val dir = if (spec.shiftSeconds < 0) "提前" else "延后"
        val amount = buildString {
            if (abs / 60 > 0) append(abs / 60).append(" 分 ")
            append(abs % 60).append(" 秒")
        }
        return "设定 $base · $dir $amount"
    }

    // ---------- 流程 ----------

    private fun startFlow() {
        launchRequested = false
        retried = false
        startCountdown(spec.autoOpenSeconds)
    }

    private fun startCountdown(seconds: Int) {
        if (!spec.launchApp) {
            statusView.text = "时间到了"
            primaryButton.text = "打开${spec.launchLabel}"
            return
        }
        primaryButton.text = "立即打开${spec.launchLabel}"
        remaining = seconds.coerceAtLeast(0)
        if (remaining <= 0) {
            openTargetApp()
            return
        }
        statusView.text = "将在 $remaining 秒后自动打开${spec.launchLabel}"
        handler.postDelayed(ticker, 1000L)
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (finishing) return
            // 锁着屏的时候不扣时间：钉钉没有 showWhenLocked，现在拉起只会被锁屏挡住
            if (isKeyguardLocked()) {
                waitingUnlock = true
                statusView.text = "设备已锁定\n解锁后立刻打开${spec.launchLabel}"
                primaryButton.text = "解锁并打开"
                primaryButton.setOnClickListener { unlockAndOpen() }
                handler.removeCallbacks(unlockWatcher)
                handler.postDelayed(unlockWatcher, 700L)
                return
            }
            remaining -= 1
            if (remaining <= 0) {
                openTargetApp()
            } else {
                statusView.text = "将在 $remaining 秒后自动打开${spec.launchLabel}"
                handler.postDelayed(this, 1000L)
            }
        }
    }

    private val unlockWatcher = object : Runnable {
        override fun run() {
            if (finishing) return
            if (!isKeyguardLocked()) {
                waitingUnlock = false
                openTargetApp(force = true)
            } else {
                handler.postDelayed(this, 700L)
            }
        }
    }

    private fun unlockAndOpen() {
        dismissKeyguard()
        waitingUnlock = true
        handler.removeCallbacks(unlockWatcher)
        handler.postDelayed(unlockWatcher, 700L)
    }

    // ---------- 拉起 + 校验 ----------

    private fun openTargetApp(force: Boolean = false) {
        if (finishing) return
        handler.removeCallbacks(ticker)

        if (isKeyguardLocked()) {
            unlockAndOpen()
            return
        }

        waitingUnlock = false
        // 先登记自动点击再拉起：目标应用一出现在前台，无障碍事件就能被捕获
        val punchArmed = if (spec.punch.enabled) PunchRunner.arm(this, spec) else false
        statusView.text = if (punchArmed && spec.punch.autoClick) {
            "正在打开${spec.launchLabel}…\n随后自动点击按钮"
        } else if (punchArmed) {
            "正在打开${spec.launchLabel}…\n打开后请自己点按钮"
        } else {
            "正在打开${spec.launchLabel}…"
        }
        primaryButton.text = "再次尝试"
        primaryButton.setOnClickListener { openTargetApp(force = true) }

        val report = AppLauncher.launch(this, spec.launchPackage, explicitFirst = force && retried)
        diagView.text = report.summary()

        if (!report.installed) {
            statusView.text = "未检测到${spec.launchLabel}，请先安装"
            primaryButton.text = "去应用商店"
            primaryButton.setOnClickListener { AppLauncher.openMarket(this@AlarmRingActivity, spec.launchPackage) }
            return
        }

        if (!report.launched) {
            showBlockedHint("系统直接拒绝了启动请求")
            return
        }

        launchRequested = true
        handler.postDelayed(verifier, VERIFY_DELAY)
    }

    /** 拉起后自检：没有真的切到前台就换策略重试，仍失败则给出可执行的修复路径 */
    private val verifier = object : Runnable {
        override fun run() {
            if (finishing) return

            if (isKeyguardLocked()) {
                waitingUnlock = true
                statusView.text = "${spec.launchLabel}已启动\n解锁后自动置前"
                handler.removeCallbacks(unlockWatcher)
                handler.postDelayed(unlockWatcher, 700L)
                return
            }

            if (!hasWindowFocus()) {
                // 已经切走，说明钉钉（或其它界面）确实上来了
                scheduleFinish()
                return
            }

            if (!retried) {
                retried = true
                statusView.text = "${spec.launchLabel}没到前台，换方式重试…"
                handler.postDelayed({ openTargetApp(force = true) }, 350L)
                return
            }

            showBlockedHint("系统拦截了跨应用跳转")
        }
    }

    private fun showBlockedHint(reason: String) {
        launchRequested = false
        statusView.text = "$reason\n需要在系统里允许「后台弹出界面」后重试"
        primaryButton.text = "重试"
        primaryButton.setOnClickListener { openTargetApp(force = true) }
        guideButton.visibility = android.view.View.VISIBLE
    }

    /** 确实离开前台后再退出，避免抢在钉钉前面把界面撤掉 */
    private fun scheduleFinish() {
        if (finishing) return
        finishing = true
        handler.postDelayed({
            if (!isFinishing) {
                AlarmNotifier.cancel(this, spec.id)
                finishAndRemoveTask()
            }
        }, 600L)
    }

    private fun finishAlarm() {
        finishing = true
        // 用户主动关掉提醒，就不该再替他点打卡
        PunchRunner.disarm("user closed the ring page")
        handler.removeCallbacksAndMessages(null)
        AlarmNotifier.cancel(this, spec.id)
        finishAndRemoveTask()
    }
}
