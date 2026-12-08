package com.smarttimer.exact

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.provider.Settings
import android.text.TextUtils
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent

/**
 * 自动打卡的无障碍服务。
 *
 * 为什么必须用它：Android 上没有任何「跨应用点击按钮」的公开 API，
 * 唯一合法通道就是用户主动开启的辅助功能。因此本服务：
 *  - 只有在定时带「自动打卡」时才会被 arm，平时不监听任何东西；
 *  - 监听范围在 arm 时收窄到目标包名（钉钉），不读其它应用；
 *  - 只按文字/描述定位「工作台 / 考勤打卡 / 打卡」这类按钮，不采集内容、不联网。
 */
class PunchService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        current = this
        // 默认先收窄到钉钉，避免无事时观察整个系统
        restrictTo(AppLauncher.DINGTALK_PACKAGE)
        Log.i(TAG, "punch service connected")
        PunchRunner.onServiceConnected()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        PunchRunner.onEvent(event.packageName?.toString())
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        if (current === this) current = null
        Log.i(TAG, "punch service unbound")
        PunchRunner.onServiceLost()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (current === this) current = null
        PunchRunner.onServiceLost()
        super.onDestroy()
    }

    /**
     * 收窄事件监听范围。传 null 表示不再限定包名（服务空闲时用默认钉钉，恢复监听）。
     * 注意：这个设置是「让系统不把别的事件发给我」，比在代码里过滤更彻底。
     */
    fun restrictTo(pkg: String?) {
        val info = serviceInfo ?: return
        info.packageNames = if (pkg.isNullOrBlank()) arrayOf(AppLauncher.DINGTALK_PACKAGE) else arrayOf(pkg)
        serviceInfo = info
    }

    /**
     * 截当前屏幕（Android 11+ 的无障碍截图，不需要 MediaProjection 授权弹窗）。
     *
     * 用途只有一个：钉钉考勤页是 H5，无障碍读不到打卡按钮，
     * 只能靠截图来判断「按钮在哪」「点完之后页面有没有变化」。
     * 截图只在本机内存/私有目录里用，不上传。
     */
    fun capture(onResult: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            onResult(null)
            return
        }
        val callback = object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                val bitmap = runCatching {
                    val buffer = result.hardwareBuffer
                    val copy = Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)
                        ?.copy(Bitmap.Config.ARGB_8888, false)
                    buffer.close()
                    copy
                }.getOrNull()
                onResult(bitmap)
            }

            override fun onFailure(errorCode: Int) {
                Log.i(TAG, "screenshot failed: error=$errorCode")
                onResult(null)
            }
        }
        runCatching {
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, callback)
        }.onFailure {
            Log.i(TAG, "screenshot threw: ${it.message}")
            onResult(null)
        }
    }

    /** 坐标点击兜底：页面是 H5/RN 时节点不可点，只能按屏幕坐标点 */
    fun tap(x: Int, y: Int): Boolean = gesture { path ->
        path.moveTo(x.toFloat(), y.toFloat())
    }

    /** 工作台宫格一屏放不下时上滑一次 */
    fun swipeUp(): Boolean {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels / 2f
        val from = dm.heightPixels * 0.72f
        val to = dm.heightPixels * 0.38f
        return gesture(260L) { path ->
            path.moveTo(cx, from)
            path.lineTo(cx, to)
        }
    }

    private fun gesture(duration: Long = 60L, build: (Path) -> Unit): Boolean {
        val path = Path().apply(build)
        val description = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, duration))
            .build()
        return runCatching { dispatchGesture(description, null, null) }.getOrDefault(false)
    }

    companion object {
        private const val TAG = "SmartTimer"

        @Volatile
        private var current: PunchService? = null

        fun instance(): PunchService? = current

        fun isConnected(): Boolean = current != null

        /** 是否已在系统设置里勾选本服务（不依赖服务是否已连接） */
        fun isEnabled(context: Context): Boolean {
            val raw = runCatching {
                Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                )
            }.getOrNull()
            android.util.Log.i(TAG, "a11y check raw=$raw")
            if (raw.isNullOrBlank()) return false
            val component = ComponentName(context, PunchService::class.java)
            val full = component.flattenToString()
            val short = component.flattenToShortString()
            val splitter = TextUtils.SimpleStringSplitter(':')
            splitter.setString(raw)
            while (splitter.hasNext()) {
                val item = splitter.next()
                android.util.Log.i(TAG, "a11y item=[$item] full=[$full] short=[$short]")
                if (item.equals(full, true) || item.equals(short, true)) return true
            }
            return false
        }

        fun openSettings(context: Context): Boolean = runCatching {
            context.startActivity(
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            true
        }.getOrDefault(false)
    }
}
