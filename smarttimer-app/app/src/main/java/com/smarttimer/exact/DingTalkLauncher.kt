package com.smarttimer.exact

import android.content.Context

/**
 * 钉钉专用便捷入口，内部全部转给通用的 [AppLauncher]。
 * 保留这个对象只是为了不让权限自检页等旧调用点改得到处都是；
 * 新的「任意应用」能力请直接用 AppLauncher + TimerSpec.launchPackage。
 */
object DingTalkLauncher {

    /** 钉钉各变体的包名（标准版、专属版、国际版都命中前缀） */
    private const val PKG_PREFIX = AppLauncher.DINGTALK_PACKAGE

    fun installedPackages(context: Context): List<String> {
        val pm = context.packageManager
        val found = linkedSetOf<String>()
        runCatching {
            val probe = android.content.Intent(android.content.Intent.ACTION_MAIN)
                .addCategory(android.content.Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(probe, 0).forEach { ri ->
                val p = ri.activityInfo?.packageName ?: return@forEach
                if (p.startsWith(PKG_PREFIX)) found.add(p)
            }
        }
        runCatching { pm.getPackageInfo(PKG_PREFIX, 0) }.onSuccess { found.add(PKG_PREFIX) }
        return found.toList()
    }

    fun isInstalled(context: Context): Boolean = installedPackages(context).isNotEmpty()

    fun launch(context: Context, explicitFirst: Boolean = false): AppLauncher.Report =
        AppLauncher.launch(context, PKG_PREFIX, explicitFirst)

    fun openMarket(context: Context) = AppLauncher.openMarket(context, PKG_PREFIX)

    fun openAppSettings(context: Context) = AppLauncher.openAppSettings(context, context.packageName)

    /** 钉钉自己的应用详情页（允许后台活动 / 关闭应用速冻） */
    fun openDingTalkAppSettings(context: Context) = AppLauncher.openAppSettings(context, PKG_PREFIX)
}
