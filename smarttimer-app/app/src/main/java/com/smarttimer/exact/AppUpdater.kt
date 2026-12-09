package com.smarttimer.exact

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * 在线更新检查与安装。
 *
 * 版本清单托管在 Cloudflare Pages（国内可达），GitHub raw 作为备用源：
 *   https://smarttimer-console-new.pages.dev/version.json
 *   https://raw.githubusercontent.com/<owner>/<repo>/main/version.json
 *
 * 清单格式：
 * {
 *   "versionCode": 197,
 *   "versionName": "1.9.6",
 *   "apkUrl": "https://smarttimer-console-new.pages.dev/app-release.apk",
 *   "sha256": "可选，APK 的 SHA-256，填写后强制校验",
 *   "notes": "更新说明"
 * }
 *
 * 安装走 FileProvider content:// Uri + ACTION_VIEW，需 REQUEST_INSTALL_PACKAGES 权限。
 */
object AppUpdater {

    const val VERSION_URL = "https://smarttimer-console-new.pages.dev/version.json"
    private const val BACKUP_VERSION_URL =
        "https://raw.githubusercontent.com/karl384/smarttimer/main/smarttimer-console/version.json"
    private const val PREFS = "app_updater"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val AUTO_CHECK_INTERVAL_MS = 24L * 60 * 60 * 1000

    data class Info(
        val versionCode: Int,
        val versionName: String,
        val apkUrl: String,
        val sha256: String,
        val notes: String
    )

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 自动检查：一天最多一次；手动检查不受限 */
    fun checkAuto(context: Context, onFound: ((Info) -> Unit)? = null) {
        val now = System.currentTimeMillis()
        if (now - prefs(context).getLong(KEY_LAST_CHECK, 0L) < AUTO_CHECK_INTERVAL_MS) return
        prefs(context).edit().putLong(KEY_LAST_CHECK, now).apply()
        check(context, manual = false, onFound = onFound)
    }

    fun check(context: Context, manual: Boolean = true, onFound: ((Info) -> Unit)? = null) {
        Thread {
            val info = try {
                fetchInfo()
            } catch (e: Exception) {
                if (manual) uiToast(context, "检查更新失败：${e.message ?: "网络不可用"}")
                null
            }
            if (info == null) return@Thread
            val current = currentVersionCode(context)
            if (info.versionCode > current) {
                if (!manual && isIgnored(context, info)) return@Thread
                if (onFound != null) onFound(info) else (context as? Activity)?.let { showDialog(it, info) }
            } else if (manual) {
                uiToast(context, "已是最新版本（v${currentVersionName(context)}）")
            }
        }.start()
    }

    private fun currentVersionCode(context: Context): Int = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionCode
    } catch (e: Exception) {
        -1
    }

    private fun currentVersionName(context: Context): String = try {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
    } catch (e: Exception) {
        ""
    }

    private fun fetchInfo(): Info? {
        val errors = mutableListOf<String>()
        for (url in listOf(VERSION_URL, BACKUP_VERSION_URL)) {
            try {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.connectTimeout = 12000
                conn.readTimeout = 12000
                conn.requestMethod = "GET"
                val code = conn.responseCode
                if (code !in 200..299) {
                    errors.add("$code $url")
                    continue
                }
                val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(text)
                val apkUrl = json.optString("apkUrl", "")
                if (apkUrl.isBlank()) {
                    errors.add("清单缺少 apkUrl：$url")
                    continue
                }
                return Info(
                    versionCode = json.optInt("versionCode", -1),
                    versionName = json.optString("versionName", ""),
                    apkUrl = apkUrl,
                    sha256 = json.optString("sha256", ""),
                    notes = json.optString("notes", "")
                )
            } catch (e: Exception) {
                errors.add("${e.message ?: e.javaClass.simpleName} $url")
            }
        }
        throw Exception(errors.joinToString("；").take(200))
    }

    private fun showDialog(activity: Activity, info: Info) {
        activity.runOnUiThread {
            if (activity.isFinishing) return@runOnUiThread
            val sizeText = try {
                val c = URL(info.apkUrl).openConnection() as HttpURLConnection
                c.requestMethod = "HEAD"
                c.connectTimeout = 8000
                val len = c.contentLength
                c.disconnect()
                if (len > 0) "（约 ${len / 1024 / 1024} MB）" else ""
            } catch (e: Exception) { "" }
            AlertDialog.Builder(activity)
                .setTitle("发现新版本 v${info.versionName}")
                .setMessage(
                    buildString {
                        append("当前版本 v${currentVersionName(activity)}\n")
                        append("新版本 v${info.versionName}$sizeText\n\n")
                        if (info.notes.isNotBlank()) append("${info.notes}\n\n")
                        append("下载后系统会提示是否安装，请允许「安装未知应用」。")
                    }
                )
                .setPositiveButton("下载更新") { _, _ -> download(activity, info) }
                .setNegativeButton("稍后", null)
                .setNeutralButton("忽略此版本") { _, _ ->
                    prefs(activity).edit().putInt("ignored_code", info.versionCode).apply()
                }
                .show()
        }
    }

    /** 检查是否被用户忽略过该版本 */
    fun isIgnored(context: Context, info: Info): Boolean =
        prefs(context).getInt("ignored_code", -1) == info.versionCode

    fun download(activity: Activity, info: Info) {
        Toast.makeText(activity, "开始下载 v${info.versionName}…", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val dir = File(activity.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "update")
                if (!dir.exists()) dir.mkdirs()
                val apk = File(dir, "smarttimer-v${info.versionName}.apk")
                val conn = URL(info.apkUrl).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 60000
                conn.requestMethod = "GET"
                val code = conn.responseCode
                if (code !in 200..299) throw Exception("下载失败 HTTP $code")
                conn.inputStream.use { input ->
                    FileOutputStream(apk).use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                        }
                    }
                }
                conn.disconnect()
                if (info.sha256.isNotBlank()) {
                    val actual = sha256(apk)
                    if (!actual.equals(info.sha256, ignoreCase = true)) {
                        apk.delete()
                        throw Exception("APK 校验失败，为安全起见已删除。请稍后重试。")
                    }
                }
                activity.runOnUiThread { install(activity, apk) }
            } catch (e: Exception) {
                uiToast(activity, "更新失败：${e.message ?: "未知错误"}")
            }
        }.start()
    }

    private fun install(activity: Activity, apk: File) {
        try {
            if (!apk.exists()) throw Exception("安装包不存在")
            val uri: Uri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", apk)
            } else {
                Uri.fromFile(apk)
            }
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            // Android 8+ 需要用户允许「安装未知应用」，系统安装器会引导授权
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                !activity.packageManager.canRequestPackageInstalls()
            ) {
                try {
                    val settings = Intent(
                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${activity.packageName}")
                    )
                    activity.startActivity(settings)
                    uiToast(activity, "请先允许本应用「安装未知应用」，再点检查更新")
                    return
                } catch (e: Exception) { /* 个别机型无此设置页，继续尝试安装 */ }
            }
            activity.startActivity(intent)
        } catch (e: Exception) {
            uiToast(activity, "无法打开安装器：${e.message ?: "未知错误"}")
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun uiToast(context: Context, text: String) {
        try {
            if (context is Activity) context.runOnUiThread {
                Toast.makeText(context, text, Toast.LENGTH_LONG).show()
            } else Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        } catch (e: Exception) { /* 忽略 */ }
    }
}
