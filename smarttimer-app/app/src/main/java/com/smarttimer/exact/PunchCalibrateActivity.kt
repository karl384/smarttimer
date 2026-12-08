package com.smarttimer.exact

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 校准「打卡按钮」在屏幕上的位置。
 *
 * 为什么要在界面里点一下：钉钉考勤页的按钮是 H5 画的，无障碍树里没有它，
 * 只能记坐标。而坐标必须来自真实页面，所以流程是：
 *   点「开始」→ 自动切到钉钉（它会恢复上次的考勤页）→ 无障碍截一张图 →
 *   回到这里显示截图 → 你在图上点一下按钮 → 记下相对坐标。
 *
 * 存的是百分比（不是像素），换分辨率后仍然有效。
 */
class PunchCalibrateActivity : Activity() {

    companion object {
        const val EXTRA_PKG = "com.smarttimer.exact.extra.CALIB_PKG"
        const val EXTRA_LABEL = "com.smarttimer.exact.extra.CALIB_LABEL"

        /** 不传 pkg 默认校准钉钉 */
        fun intent(context: Context, pkg: String? = null, label: String? = null): Intent =
            Intent(context, PunchCalibrateActivity::class.java).apply {
                putExtra(EXTRA_PKG, pkg)
                putExtra(EXTRA_LABEL, label)
            }
    }

    private val handler = Handler(Looper.getMainLooper())

    private lateinit var hintView: TextView
    private lateinit var stageView: CalibView
    private lateinit var startButton: Button
    private lateinit var saveButton: Button

    private var captured: Bitmap? = null

    private val targetPkg: String by lazy {
        intent.getStringExtra(EXTRA_PKG)?.takeIf { it.isNotBlank() }
            ?: AppLauncher.DINGTALK_PACKAGE
    }
    private val targetLabel: String by lazy {
        intent.getStringExtra(EXTRA_LABEL)?.takeIf { it.isNotBlank() }
            ?: AppLauncher.DINGTALK_LABEL
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildUi()
        showStartState()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF0B1120.toInt())
            setPadding(dp(16), dp(20), dp(16), dp(16))
        }

        root.addView(label("校准打卡按钮位置", 20f, Color.WHITE, Typeface.BOLD))
        hintView = label("", 13f, 0xFF9CA3AF.toInt(), Typeface.NORMAL).apply {
            setPadding(0, dp(8), 0, dp(10))
            setLineSpacing(dp(3).toFloat(), 1f)
        }
        root.addView(hintView)

        stageView = CalibView(this).apply {
            visibility = View.GONE
        }
        root.addView(stageView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        }
        startButton = Button(this).apply {
            text = "开始校准"
            isAllCaps = false
            setOnClickListener { startCapture() }
        }
        saveButton = Button(this).apply {
            text = "保存位置"
            isAllCaps = false
            isEnabled = false
            setOnClickListener { saveAndFinish() }
        }
        row.addView(startButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(saveButton, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            leftMargin = dp(8)
        })
        root.addView(row)

        root.addView(Button(this).apply {
            text = "取消"
            isAllCaps = false
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })

        setContentView(root)
    }

    // ---------- 状态 ----------

    private fun showStartState() {
        stageView.visibility = View.GONE
        saveButton.isEnabled = false
        startButton.isEnabled = true
        startButton.text = "开始校准"
        val calib = PunchCalibrationStore.load(this, targetPkg)
        hintView.text = buildString {
            append("校准目标：$targetLabel\n\n步骤：\n")
            append("1. 先在${targetLabel}里打开目标页面（含那个按钮），停在那里\n")
            append("2. 点下面的「开始校准」，3 秒后自动切过去并截图\n")
            append("3. 截完图会自动跳回来，在截图上点一下目标按钮\n\n")
            if (calib != null) {
                append("当前已校准：${calib.positionText()}（${calib.savedAtText()}）")
            } else {
                append("当前未校准 —— 未校准时，到点只会打开${targetLabel}，不会自动点击。")
            }
        }
    }

    private fun startCapture() {
        if (!PunchService.isEnabled(this)) {
            hintView.text = "还没开启无障碍服务，截不了屏。\n\n" +
                "到 设置 → 无障碍 → 已下载的应用 →「智能定时器 · 自动打卡」打开它，再回来。"
            PunchService.openSettings(this)
            return
        }
        startButton.isEnabled = false
        startButton.text = "正在切到钉钉…"
        var left = 3
        hintView.text = "3 秒后自动切到钉钉截图…不要离开本页面"
        val tick = object : Runnable {
            override fun run() {
                left--
                if (left > 0) {
                    hintView.text = "$left 秒后自动切到钉钉截图…"
                    handler.postDelayed(this, 1000L)
                } else {
                    doLaunchAndCapture()
                }
            }
        }
        handler.postDelayed(tick, 1000L)
    }

    private fun doLaunchAndCapture() {
        val report = AppLauncher.launch(this, targetPkg)
        if (!report.launched) {
            hintView.text = "钉钉没拉起来：${report.summary()}\n\n" +
                "到「权限自检」里确认「后台弹出界面」已允许，然后重试。"
            startButton.isEnabled = true
            startButton.text = "重试"
            return
        }
        // 给钉钉留出恢复页面的时间：
        //   ~2.0s 时若还停在首页，点一下顶部原生「打卡」快捷入口直达考勤小程序；
        //   ~4.5s 截图。此时本页在后台，但进程还活着。
        handler.postDelayed({
            PunchService.instance()?.let { svc ->
                // 只有钉钉需要点首页「打卡」快捷入口；其它应用等页面自己渲染
                if (PunchRunner.isDingTalk(targetPkg) && !PunchRunner.isOnAttendancePage()) {
                    PunchRunner.openAttendanceEntry(svc)
                }
            }
        }, 2000L)
        handler.postDelayed({ captureShot() }, 4500L)
    }

    private fun captureShot() {
        val service = PunchService.instance()
        if (service == null) {
            hintView.text = "无障碍服务还没连上，请稍等几秒再点「重新截图」。"
            startButton.isEnabled = true
            startButton.text = "重新截图"
            return
        }
        service.capture { bitmap ->
            handler.post {
                if (bitmap == null) {
                    bringSelfToFront()
                    hintView.text = "截图失败（系统拒绝了本次截屏）。\n请确认无障碍服务仍然开启，再点「重新截图」。"
                    return@post
                }
                bringSelfToFront()
                showShot(bitmap)
            }
        }
    }

    /** 截图发生在钉钉前台时，本页在后台 —— 截完要把自己带回前台 */
    private fun bringSelfToFront() {
        runCatching {
            startActivity(intent.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            ))
        }
    }

    private fun showShot(bitmap: Bitmap) {
        captured = bitmap
        PunchCalibrationStore.saveShot(this, targetPkg, bitmap)

        stageView.bitmap = bitmap
        stageView.pointX = -1f
        stageView.pointY = -1f
        stageView.visibility = View.VISIBLE
        stageView.invalidate()

        startButton.isEnabled = true
        startButton.text = "重新截图"
        saveButton.isEnabled = false
        hintView.text = "这是刚才截到的画面（${bitmap.width}×${bitmap.height}）。\n" +
            "在图上点一下目标按钮的中心位置，然后点「保存位置」。\n" +
            "如果画面不是目标页面，请先去${targetLabel}里打开该页，再点「重新截图」。"
    }

    private fun saveAndFinish() {
        val bitmap = captured ?: return
        val nx = stageView.pointX
        val ny = stageView.pointY
        if (nx < 0 || ny < 0) {
            toast("请先在截图上点一下打卡按钮的位置")
            return
        }
        PunchCalibrationStore.save(
            this,
            targetPkg,
            PunchCalibration(
                pkg = targetPkg,
                x = nx,
                y = ny,
                screenW = bitmap.width,
                screenH = bitmap.height,
                savedAt = System.currentTimeMillis()
            )
        )
        toast("已保存（$targetLabel）：${(nx * 100).toInt()}% · ${(ny * 100).toInt()}")
        finish()
    }

    private fun toast(msg: String) =
        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_SHORT).show()

    private fun label(text: String, size: Float, color: Int, style: Int): TextView =
        TextView(this).apply {
            this.text = text
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(color)
            typeface = Typeface.create(Typeface.DEFAULT, style)
        }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    /**
     * 把截图按 FIT_CENTER 画出来，并记录用户点的相对位置（0~1，相对图片本身）。
     * 用相对位置而不是控件坐标，这样点击目标换算到真实屏幕时不受缩放影响。
     */
    private class CalibView(context: Context) : View(context) {

        var bitmap: Bitmap? = null
        var pointX = -1f
        var pointY = -1f

        private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true }
        private val dst = RectF()
        private val marker = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f
            color = 0xFFEF4444.toInt()
        }
        private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2f
            color = 0xFFFFFFFF.toInt()
        }

        private fun computeDst() {
            val bmp = bitmap ?: return
            val scale = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
            val w = bmp.width * scale
            val h = bmp.height * scale
            val left = (width - w) / 2f
            val top = (height - h) / 2f
            dst.set(left, top, left + w, top + h)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val bmp = bitmap ?: return
            computeDst()
            canvas.drawBitmap(bmp, null, dst, bitmapPaint)
            if (pointX >= 0f && pointY >= 0f) {
                val cx = dst.left + pointX * dst.width()
                val cy = dst.top + pointY * dst.height()
                canvas.drawCircle(cx, cy, 30f, cross)
                canvas.drawCircle(cx, cy, 12f, marker)
                canvas.drawLine(cx - 46f, cy, cx + 46f, cy, cross)
                canvas.drawLine(cx, cy - 46f, cx, cy + 46f, cross)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (bitmap == null) return false
            computeDst()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> return true
                MotionEvent.ACTION_UP -> {
                    val nx = (event.x - dst.left) / dst.width()
                    val ny = (event.y - dst.top) / dst.height()
                    if (nx in 0f..1f && ny in 0f..1f) {
                        pointX = nx
                        pointY = ny
                        parent?.requestDisallowInterceptTouchEvent(false)
                        invalidate()
                        (context as? PunchCalibrateActivity)?.onPointPicked()
                    }
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    internal fun onPointPicked() {
        saveButton.isEnabled = true
        hintView.text = "已选：${(stageView.pointX * 100).toInt()}% · ${(stageView.pointY * 100).toInt()}\n" +
            "确认对准按钮中心后，点「保存位置」。点错了就再点一次。"
    }
}
