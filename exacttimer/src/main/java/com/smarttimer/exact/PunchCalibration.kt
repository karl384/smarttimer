package com.smarttimer.exact

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「指定按钮位置」的校准数据 —— 按应用各存一套。
 *
 * 为什么需要它：第三方应用里的按钮（钉钉考勤的 H5、浏览器网页、小程序等）
 * 大多不在无障碍树里，读不到控件，只能「截一张真实页面 → 用户点一下按钮
 * → 记住相对坐标 → 到点按坐标点」。
 *
 * 存相对坐标（0~1）而不是像素：换分辨率、改字体大小、开分屏之后仍然指向同一个位置。
 * 按包名分键（v1.9.2 起支持任意应用，不再只有钉钉）。
 */
data class PunchCalibration(
    val pkg: String,
    val x: Float,
    val y: Float,
    val screenW: Int,
    val screenH: Int,
    val savedAt: Long
) {
    val isValid: Boolean
        get() = x in 0.01f..0.99f && y in 0.01f..0.99f && screenW > 0 && screenH > 0

    /** 「52% · 68%」 */
    fun positionText(): String = "${(x * 100).toInt()}% · ${(y * 100).toInt()}%"

    fun savedAtText(): String =
        SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(savedAt))
}

object PunchCalibrationStore {

    private const val PREF = "punch_calibration"
    private const val PREFIX = "cal_"

    private fun key(pkg: String, field: String) = "$PREFIX${pkg}_$field"

    /** 校准截图缓存（每个应用一张，覆盖式） */
    private fun shotFile(context: Context, pkg: String): File =
        File(context.filesDir, "punch_calibration_${pkg.hashCode().toUInt()}.png")

    fun shotPath(context: Context, pkg: String): String = shotFile(context, pkg).absolutePath

    fun saveShot(context: Context, pkg: String, bitmap: Bitmap): String? = runCatching {
        val file = shotFile(context, pkg)
        file.outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 92, out)
        }
        file.absolutePath
    }.getOrNull()

    fun loadShot(context: Context, pkg: String): Bitmap? = runCatching {
        val file = shotFile(context, pkg)
        if (!file.exists()) return null
        BitmapFactory.decodeFile(file.absolutePath)
    }.getOrNull()

    fun load(context: Context, pkg: String): PunchCalibration? {
        val p = prefs(context)
        val data = PunchCalibration(
            pkg = pkg,
            x = p.getFloat(key(pkg, "x"), -1f),
            y = p.getFloat(key(pkg, "y"), -1f),
            screenW = p.getInt(key(pkg, "w"), 0),
            screenH = p.getInt(key(pkg, "h"), 0),
            savedAt = p.getLong(key(pkg, "at"), 0L)
        )
        if (data.isValid) return data

        // 旧版本（v1.9.1）只有钉钉一套，迁移过来
        if (pkg.startsWith(AppLauncher.DINGTALK_PACKAGE)) {
            val legacy = PunchCalibration(
                pkg = pkg,
                x = p.getFloat("x", -1f),
                y = p.getFloat("y", -1f),
                screenW = p.getInt("w", 0),
                screenH = p.getInt("h", 0),
                savedAt = p.getLong("at", 0L)
            )
            if (legacy.isValid) {
                save(context, pkg, legacy)
                return legacy
            }
        }
        return null
    }

    fun save(context: Context, pkg: String, calib: PunchCalibration) {
        prefs(context).edit()
            .putFloat(key(pkg, "x"), calib.x)
            .putFloat(key(pkg, "y"), calib.y)
            .putInt(key(pkg, "w"), calib.screenW)
            .putInt(key(pkg, "h"), calib.screenH)
            .putLong(key(pkg, "at"), calib.savedAt)
            .apply()
    }

    fun clear(context: Context, pkg: String) {
        val p = prefs(context)
        p.edit()
            .remove(key(pkg, "x")).remove(key(pkg, "y"))
            .remove(key(pkg, "w")).remove(key(pkg, "h"))
            .remove(key(pkg, "at"))
            .apply()
        runCatching { shotFile(context, pkg).delete() }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)
}
