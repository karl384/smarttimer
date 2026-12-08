package com.smarttimer.exact

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Log

/**
 * 通用「把任意应用拉到最前」。
 *
 * 现实约束（这也是之前钉钉拉不起来的原因）：
 *  1. Android 10+ 禁止后台应用启动别的应用界面 —— 必须由「已经在前台的界面」发起，
 *     所以只能在 AlarmRingActivity / MainActivity 里调用，不能在 BroadcastReceiver 里调；
 *  2. realme UI / ColorOS 还有一道私有开关「后台弹出界面」，关着时 startActivity
 *     **不抛异常也不生效**，调用方必须自己校验「是否真的到前台」；
 *  3. 各家 Launcher Activity 不一定是 MAIN/LAUNCHER，getLaunchIntentForPackage 偶尔返回 null，
 *     因此这里把「launcher intent → 包内所有 LAUNCHER 活动 → MAIN+CATEGORY_LAUNCHER」全试一遍。
 *
 * launch() 只负责按顺序尝试并如实返回每一步结果，是否成功切前台由调用方判定。
 */
object AppLauncher {

    private const val TAG = "SmartTimer"

    const val DINGTALK_PACKAGE = "com.alibaba.android.rimet"
    const val DINGTALK_LABEL = "钉钉"

    /** 可被拉起的应用（桌面有图标的） */
    data class AppEntry(val label: String, val packageName: String)

    data class Step(
        val strategy: String,
        val target: String,
        val ok: Boolean,
        val error: String? = null
    )

    data class Report(
        val packageName: String,
        val appLabel: String,
        val installed: Boolean,
        val launched: Boolean,
        val component: String?,
        val steps: List<Step>
    ) {
        fun summary(): String = buildString {
            append("目标：").append(appLabel).append("（").append(packageName).append("）\n")
            if (!installed) {
                append("未检测到该应用，可能已被卸载或改名")
                return@buildString
            }
            append(if (launched) "已发出启动请求" else "启动请求全部失败")
            component?.let { append("\n实际目标：").append(it) }
            steps.forEach { s ->
                append("\n· ").append(s.strategy).append(if (s.ok) " ✓ " else " ✗ ").append(s.target)
                s.error?.let { append(" → ").append(it) }
            }
        }
    }

    // ---------- 应用列表 ----------

    /** 列出所有带桌面图标的应用，按名称排序。需要 Manifest 里的 QUERY_ALL_PACKAGES 权限 */
    fun launchableApps(context: Context): List<AppEntry> {
        val pm = context.packageManager
        val probe = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val found = linkedMapOf<String, AppEntry>()
        runCatching {
            pm.queryIntentActivities(probe, 0).forEach { ri ->
                val ai = ri.activityInfo ?: return@forEach
                val pkg = ai.packageName ?: return@forEach
                if (pkg == context.packageName) return@forEach
                val label = runCatching { ai.loadLabel(pm).toString() }.getOrNull()
                    ?.takeIf { it.isNotBlank() } ?: pkg
                found.putIfAbsent(pkg, AppEntry(label, pkg))
            }
        }
        return found.values.sortedBy { it.label.lowercase() }
    }

    fun labelOf(context: Context, pkg: String): String? = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrNull()?.takeIf { it.isNotBlank() }

    fun isInstalled(context: Context, pkg: String): Boolean {
        val pm = context.packageManager
        val direct = runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess
        return direct || runCatching { pm.getLaunchIntentForPackage(pkg) }.getOrNull() != null
    }

    // ---------- 拉起 ----------

    /**
     * @param explicitFirst true 时跳过 launcher intent，直接用显式组件。
     *        用于重试：ROM 静默吞掉 launcher intent 是最常见的失败形态。
     */
    fun launch(context: Context, pkg: String, explicitFirst: Boolean = false): Report {
        val label = labelOf(context, pkg) ?: pkg
        if (!isInstalled(context, pkg)) {
            return Report(pkg, label, installed = false, launched = false, component = null, steps = emptyList())
        }

        val steps = mutableListOf<Step>()
        for ((name, intent) in strategies(context, pkg, explicitFirst)) {
            val target = intent.component?.flattenToShortString() ?: "$pkg (action=${intent.action})"
            try {
                context.startActivity(intent)
                steps.add(Step(name, target, true))
                Log.i(TAG, "app launch ok via $name -> $target")
                return Report(pkg, label, installed = true, launched = true, component = target, steps = steps)
            } catch (t: Throwable) {
                val msg = t.javaClass.simpleName + (t.message?.let { ": $it" } ?: "")
                steps.add(Step(name, target, false, msg))
                Log.w(TAG, "app launch failed via $name -> $target : $msg")
            }
        }
        return Report(pkg, label, installed = true, launched = false, component = null, steps = steps)
    }

    /** 按优先级生成候选 Intent；全部带 NEW_TASK，保证从非 Activity 上下文也能启动 */
    private fun strategies(context: Context, pkg: String, explicitFirst: Boolean): List<Pair<String, Intent>> {
        val pm = context.packageManager
        val out = mutableListOf<Pair<String, Intent>>()

        fun base(intent: Intent) = intent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        )

        if (!explicitFirst) {
            pm.getLaunchIntentForPackage(pkg)?.let { out.add("launcher-intent" to base(it)) }
        }

        // 包内所有声明了 LAUNCHER 的活动，逐个显式试（覆盖 getLaunchIntent 返回 null 的情况）
        runCatching {
            val probe = Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setPackage(pkg)
            pm.queryIntentActivities(probe, 0).forEach { ri ->
                val cls = ri.activityInfo?.name ?: return@forEach
                val cn = ComponentName(pkg, cls)
                out.add(
                    "explicit:$cls" to Intent().setComponent(cn).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                    )
                )
            }
        }

        // 钉钉各版本历史上出现过非 LAUNCHER 的入口，保留经验值兜底
        if (pkg.startsWith(DINGTALK_PACKAGE)) {
            DINGTALK_LAUNCHERS.forEach { cls ->
                val cn = ComponentName(pkg, cls)
                if (runCatching { pm.getActivityInfo(cn, 0) }.isSuccess) {
                    out.add(
                        "known:$cls" to Intent().setComponent(cn).addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                        )
                    )
                }
            }
        }

        out.add(
            "main-launcher" to base(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(pkg)
            )
        )

        return out
    }

    private val DINGTALK_LAUNCHERS = listOf(
        // 真机（钉钉 7.x，真我 GT Neo5）实测的启动 Activity
        "com.alibaba.android.rimet.biz.LaunchHomeActivity",
        "com.alibaba.android.rimet.biz.LaunchInitActivity",
        "com.alibaba.android.rimet.biz.SplashActivity",
        "com.alibaba.android.rimet.biz.HomeActivity"
    )

    // ---------- 兜底跳转 ----------

    fun openMarket(context: Context, pkg: String) {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://appgallery.huawei.com/search/$pkg"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(market) }
            .onFailure { runCatching { context.startActivity(web) } }
    }

    /** 任意应用的应用详情页（允许后台活动 / 关闭应用速冻都从这里进） */
    fun openAppSettings(context: Context, pkg: String) {
        val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.parse("package:$pkg"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(i) }
    }

    @Suppress("unused")
    private fun pmOf(context: Context): PackageManager = context.packageManager
}
