package com.smarttimer.exact

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 「到点处理钉钉」的状态机（v2：坐标点击）。
 *
 * 为什么改成坐标：钉钉考勤页的小程序内容是 H5（WebView + m0 渲染层），
 * 无障碍里只有原生底栏（打卡/统计/设置）三个 tab，中间那个打卡按钮没有任何节点。
 * 所以文本点击根本点不到 —— 只能：
 *   1. 确认当前确实停在考勤页（靠底栏 tab 的 viewId 判断）；
 *   2. 按用户校准好的相对坐标点一下；
 *   3. 点前/点后各截一张图做像素比对，判断「到底点没点上」。
 *
 * 三个刻意的保守设计：
 *  - 自动点击默认关闭，只有定时里显式打开、且做过校准才会点；
 *  - 只点一次（点完就进验证，不会连点，避免重复打卡）；
 *  - 总时限 90 秒，超时立刻收手并通知，不在后台无限乱点。
 */
object PunchRunner {

    private const val TAG = "SmartTimer"

    /** 从拉起到放弃的总时限 */
    private const val TOTAL_WINDOW_MS = 90_000L
    /** 目标应用多久还没到前台就放弃 */
    private const val LAUNCH_TIMEOUT_MS = 25_000L
    private const val RETRY_MS = 800L

    private const val STEP_WAIT = 0
    private const val STEP_NAVIGATE = 1
    private const val STEP_TAP = 2
    private const val STEP_VERIFY = 3

    /** 打卡按钮候选里要排除的词：「考勤打卡」入口、记录页、补卡申请等都不该点 */
    private val PUNCH_EXCLUDE = listOf(
        "考勤", "记录", "设置", "规则", "统计", "帮助", "申请", "补卡", "排班", "管理", "提醒", "说明", "异常"
    )

    /** 真正执行打卡的按钮文案（强按钮）；泛化的「打卡」只当导航入口用 */
    private val STRONG_KEYWORDS = listOf("上班打卡", "下班打卡", "立即打卡", "极速打卡")

    private data class Plan(
        val context: Context,
        val pkg: String,
        val label: String,
        /** 是否真的点按钮（false = 只把目标应用拉起来） */
        val autoClick: Boolean,
        /** 钉钉走考勤页特判（底栏 tab / 快捷入口）；其它应用到前台就点 */
        val dingFlow: Boolean,
        val navigate: Boolean,
        val strongKeys: List<String>,
        val settleMs: Long,
        val deadline: Long,
        val startedAt: Long,
        val calib: PunchCalibration?,
        /** 试运行：走到按钮就停，只报告不点击 */
        val dryRun: Boolean
    )

    private val handler = Handler(Looper.getMainLooper())

    private var plan: Plan? = null
    private var step = STEP_WAIT
    private var attempts = 0
    private var navClicks = 0
    private var tabSwitchTries = 0
    private var tapped = false
    private var genericSettled = false
    private var lastScheduleAt = 0L

    @Volatile
    private var running = false

    private val scanTask = Runnable { scan() }

    fun isRunning(): Boolean = running

    /**
     * 拉起目标应用前先登记。返回 false 表示这次不会有任何钉钉操作（并已提示原因）。
     * 必须在「已经在前台」的界面里调用（到点页 / 主界面），否则拉起本身会被系统拒绝。
     */
    fun arm(context: Context, spec: TimerSpec, dryRun: Boolean = false): Boolean {
        val rule = spec.punch
        if (!rule.enabled) return false

        if (!PunchService.isEnabled(context)) {
            report(
                context,
                "自动点击未执行",
                "无障碍服务没开。打开：设置 → 无障碍 → 已下载的应用 → 智能定时器 · 自动打卡"
            )
            return false
        }

        val dingFlow = isDingTalk(spec.launchPackage)
        val calib = PunchCalibrationStore.load(context, spec.launchPackage)
        var autoClick = rule.autoClick
        if (autoClick && calib == null) {
            // 没有校准位置就退化成「只打开应用」，绝不瞎点
            autoClick = false
            report(
                context,
                "还没校准按钮位置",
                "这次只把${spec.launchLabel}打开。要做自动点击：编辑这条定时 →「校准点击位置」"
            )
        }

        val now = System.currentTimeMillis()
        plan = Plan(
            context = context.applicationContext,
            pkg = spec.launchPackage,
            label = spec.launchLabel,
            autoClick = autoClick,
            dingFlow = dingFlow,
            navigate = rule.navigate,
            strongKeys = (STRONG_KEYWORDS + rule.keywordList()).filter { it != "打卡" }.distinct(),
            settleMs = rule.settleMs.coerceIn(400L, 5000L),
            deadline = now + TOTAL_WINDOW_MS,
            startedAt = now,
            calib = calib,
            dryRun = dryRun
        )
        step = STEP_WAIT
        attempts = 0
        navClicks = 0
        tabSwitchTries = 0
        tapped = false
        genericSettled = false
        running = true
        handler.removeCallbacks(scanTask)
        PunchService.instance()?.restrictTo(spec.launchPackage)
        Log.i(
            TAG,
            "punch armed: pkg=${spec.launchPackage} autoClick=$autoClick nav=${rule.navigate} " +
                "dryRun=$dryRun calib=${calib?.positionText()}"
        )
        schedule(1500L)
        return true
    }

    fun disarm(reason: String? = null) {
        if (!running && plan == null) return
        running = false
        plan = null
        handler.removeCallbacks(scanTask)
        PunchService.instance()?.restrictTo(AppLauncher.DINGTALK_PACKAGE)
        reason?.let { Log.i(TAG, "punch stopped: $it") }
    }

    // ---------- 来自服务的回调 ----------

    internal fun onServiceConnected() {
        if (running) schedule(300L)
    }

    internal fun onServiceLost() {
        if (!running) return
        val ctx = plan?.context
        disarm("service lost")
        if (ctx != null) report(ctx, "自动打卡中断", "无障碍服务被系统关闭了，这次没有完成")
    }

    internal fun onEvent(pkg: String?) {
        if (!running) return
        val p = plan ?: return
        if (pkg != p.pkg) return
        schedule(450L)
    }

    // ---------- 主循环 ----------

    private fun schedule(delay: Long) {
        val now = System.currentTimeMillis()
        if (delay < RETRY_MS && now - lastScheduleAt < 220L) return
        lastScheduleAt = now
        handler.removeCallbacks(scanTask)
        handler.postDelayed(scanTask, delay)
    }

    private fun scan() {
        val p = plan ?: return
        if (!running || tapped) return

        val now = System.currentTimeMillis()
        if (now > p.deadline) {
            finish("打卡未完成", "等了 90 秒也没走到位，请手动打开钉钉打卡")
            return
        }
        val service = PunchService.instance()
        if (service == null) {
            schedule(1200L)
            return
        }
        val roots = rootsOf(service, p.pkg)
        if (roots.isEmpty()) {
            if (now - p.startedAt > LAUNCH_TIMEOUT_MS) {
                finish("没打开${p.label}", "应用没有到前台，可能被系统拦截了；请检查「后台弹出界面」权限")
            } else {
                schedule(RETRY_MS)
            }
            return
        }

        // 钉钉走考勤页特判；其它应用：到前台、等页面渲染完就点
        if (!p.dingFlow) {
            onGenericForeground(service, p)
            return
        }

        // 已经在考勤页：直接进入动作
        if (isAttendancePage(roots)) {
            onAttendance(service, roots, p)
            return
        }

        // 只打开模式：钉钉到前台就算完成，不强行导航
        if (!p.autoClick) {
            if (now - p.startedAt > 6000L) {
                finish("已打开${p.label}", "自动点击是关闭的，请手动点一下「打卡」")
            } else {
                schedule(RETRY_MS)
            }
            return
        }

        // 自动点击模式：文本导航兜底（钉钉恢复不了考勤页时用）
        if (step == STEP_WAIT) {
            step = STEP_NAVIGATE
            attempts = 0
        }
        navigateByText(service, roots, p)
    }

    /**
     * 收集目标应用的所有窗口根节点。
     * 只看 rootInActiveWindow 会踩坑：钉钉的抽屉/弹层会成为「活动窗口」，
     * 而主窗口内容（底栏、宫格）根本不在里面。
     */
    private fun rootsOf(service: PunchService, pkg: String): List<AccessibilityNodeInfo> {
        val out = mutableListOf<AccessibilityNodeInfo>()
        runCatching {
            service.windows.forEach { w ->
                val r = runCatching { w.root }.getOrNull() ?: return@forEach
                if (r.packageName?.toString() == pkg) out.add(r)
            }
        }
        if (out.isEmpty()) {
            val active = service.rootInActiveWindow ?: return emptyList()
            if (active.packageName?.toString() == pkg) out.add(active)
        }
        return out
    }

    /**
     * 是否停在考勤打卡页。
     * 判据用的是考勤小程序的底栏：native tab 的 viewId 含 h5_tabbaritem（打卡/统计/设置），
     * 这是唯一稳定暴露给无障碍的东西。没有 viewId 权限时退回「三个文字同时出现」。
     */
    private fun isAttendancePage(roots: List<AccessibilityNodeInfo>): Boolean {
        var tabItems = 0
        val tabTexts = mutableSetOf<String>()

        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 40) return
            val vid = node.viewIdResourceName ?: ""
            if (vid.contains("h5_tabbaritem")) {
                tabItems++
                node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { tabTexts.add(it) }
            }
            for (i in 0 until node.childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                walk(child, depth + 1)
            }
        }
        roots.forEach { walk(it, 0) }
        if (tabItems >= 2) return true
        return tabTexts.containsAll(listOf("打卡", "统计", "设置"))
    }

    /** 找考勤页底栏的某个 tab（原生 TextView，可点） */
    private fun findTab(roots: List<AccessibilityNodeInfo>, name: String): AccessibilityNodeInfo? {
        var hit: AccessibilityNodeInfo? = null
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (hit != null || depth > 40) return
            val vid = node.viewIdResourceName ?: ""
            if (vid.contains("h5_tabbaritem") && node.text?.toString()?.trim() == name) {
                hit = node
                return
            }
            for (i in 0 until node.childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                walk(child, depth + 1)
            }
        }
        roots.forEach { walk(it, 0) }
        return hit
    }

    // ---------- 到达考勤页之后 ----------

    /**
     * 通用流程（任意应用 / 浏览器网页）：目标应用已到前台，
     * 等页面渲染完（settleMs，至少 2 秒），按校准位置点一下。
     */
    private fun onGenericForeground(service: PunchService, p: Plan) {
        if (!p.autoClick) {
            finish("已打开${p.label}", "自动点击是关闭的，请手动操作")
            return
        }
        val calib = p.calib
        if (calib == null) {
            finish("还没校准按钮位置", "请先编辑这条定时 →「校准点击位置」")
            return
        }
        if (p.dryRun) {
            finish(
                "试运行成功",
                "${p.label}已到前台，将点击 ${calib.positionText()}（试运行不点击）"
            )
            return
        }
        if (!genericSettled) {
            genericSettled = true
            schedule(p.settleMs.coerceAtLeast(2000L))
            return
        }
        tapPunch(service, p, calib)
    }

    private fun onAttendance(
        service: PunchService,
        roots: List<AccessibilityNodeInfo>,
        p: Plan
    ) {
        if (!p.autoClick) {
            finish("已打开考勤页", "自动点击是关闭的（默认），请手动点一下「打卡」")
            return
        }
        val calib = p.calib
        if (calib == null) {
            finish("还没校准打卡位置", "请先到 App 主界面点「校准打卡按钮位置」")
            return
        }
        if (p.dryRun) {
            finish(
                "试运行成功",
                "已停在考勤页，校准位置 ${calib.positionText()}。正式执行时会点这里（试运行不点击）"
            )
            return
        }

        // 先确保停在「打卡」这个 tab 上，别把按钮点在统计页上
        val tab = findTab(roots, "打卡")
        if (tab != null && tabSwitchTries < 2 && !tab.isSelected) {
            if (click(service, tab)) {
                tabSwitchTries++
                Log.i(TAG, "punch: 切到「打卡」tab")
                schedule(p.settleMs)
                return
            }
        }

        tapPunch(service, p, calib)
    }

    private fun tapPunch(service: PunchService, p: Plan, calib: PunchCalibration) {
        tapped = true
        step = STEP_VERIFY
        val dm = service.resources.displayMetrics
        val x = (calib.x * dm.widthPixels).toInt().coerceIn(2, dm.widthPixels - 3)
        val y = (calib.y * dm.heightPixels).toInt().coerceIn(2, dm.heightPixels - 3)
        Log.i(TAG, "punch: 准备点击 ($x,$y) 屏幕 ${dm.widthPixels}x${dm.heightPixels}")

        service.capture { before ->
            handler.postDelayed({
                val ok = service.tap(x, y)
                Log.i(TAG, "punch: tap dispatched=$ok")
                if (!ok) {
                    finish("点击失败", "系统拒绝了手势注入，请在无障碍设置里确认本服务仍然开启")
                    return@postDelayed
                }
                handler.postDelayed({
                    service.capture { after -> judge(p, before, after, x, y) }
                }, 2200L)
            }, 160L)
        }
    }

    /** 点完对比前后截图的局部差异，判断「按钮到底点没点上」 */
    private fun judge(p: Plan, before: Bitmap?, after: Bitmap?, x: Int, y: Int) {
        if (before == null || after == null) {
            finish("已点击打卡按钮", "截图失败，无法自动确认结果，请打开钉钉看一眼")
            return
        }
        val ratio = regionDiff(before, after, x, y)
        Log.i(TAG, "punch: 点击前后差异=${String.format(java.util.Locale.US, "%.4f", ratio)}")
        if (ratio >= 0.02f) {
            finish(
                "打卡已执行",
                "已按校准位置点击，页面出现变化。如需定位 / 人脸，请在钉钉里补完"
            )
        } else {
            finish(
                "点击可能没生效",
                "页面几乎没变化：可能按钮位置偏了，或需要先定位/人脸。请到 App 里重新校准，或手动打卡"
            )
        }
    }

    /** 按钮附近区域的像素差异比例（0~1），采样步长 4 像素、通道阈值 48 */
    private fun regionDiff(a: Bitmap, b: Bitmap, cx: Int, cy: Int): Float {
        val halfW = (a.width * 0.22f).toInt().coerceAtLeast(60)
        val halfH = (a.height * 0.14f).toInt().coerceAtLeast(60)
        val left = (cx - halfW).coerceAtLeast(0)
        val top = (cy - halfH).coerceAtLeast(0)
        val right = (cx + halfW).coerceAtMost(minOf(a.width, b.width) - 1)
        val bottom = (cy + halfH).coerceAtMost(minOf(a.height, b.height) - 1)
        if (right <= left || bottom <= top) return 0f

        var total = 0
        var changed = 0
        var yy = top
        while (yy <= bottom) {
            var xx = left
            while (xx <= right) {
                total++
                val pa = runCatching { a.getPixel(xx, yy) }.getOrDefault(0)
                val pb = runCatching { b.getPixel(xx, yy) }.getOrDefault(0)
                val dr = kotlin.math.abs((pa shr 16 and 0xFF) - (pb shr 16 and 0xFF))
                val dg = kotlin.math.abs((pa shr 8 and 0xFF) - (pb shr 8 and 0xFF))
                val db = kotlin.math.abs((pa and 0xFF) - (pb and 0xFF))
                if (dr + dg + db > 48) changed++
                xx += 4
            }
            yy += 4
        }
        return if (total == 0) 0f else changed.toFloat() / total
    }

    // ---------- 文本导航（兜底） ----------

    private fun navigateByText(service: PunchService, roots: List<AccessibilityNodeInfo>, p: Plan) {
        // 1) 钉钉首页顶部快捷入口「打卡」（native TextView，viewId im_ding_kit_item_txt）——
        //    这是全链路里最稳的一个原生节点，点了直接进考勤小程序
        val quick = find(roots, listOf("打卡"), PUNCH_EXCLUDE)
        if (quick != null && click(service, quick)) {
            Log.i(TAG, "punch: 点首页快捷入口「打卡」")
            navClicks++
            attempts = 0
            schedule(p.settleMs + 600L)
            return
        }
        val node = find(roots, listOf("工作台"), emptyList())
        if (node != null && click(service, node)) {
            Log.i(TAG, "punch: 点「工作台」")
            navClicks++
            attempts = 0
            schedule(p.settleMs)
            return
        }
        val attendance = find(roots, listOf("考勤打卡", "考勤"), emptyList())
        if (attendance != null && click(service, attendance)) {
            Log.i(TAG, "punch: 点「考勤打卡」")
            navClicks++
            attempts = 0
            schedule(p.settleMs + 400L)
            return
        }
        if (attempts == 2) service.swipeUp()
        attempts++
        if (attempts >= 8 || navClicks >= 3) {
            logSample(roots, "navigate")
            finish(
                "没进入考勤页",
                "钉钉恢复不到考勤打卡页。请先在钉钉里手动打开一次「考勤打卡」，之后再让定时触发（它会恢复该页面）"
            )
        } else {
            schedule(RETRY_MS)
        }
    }

    // ---------- 供校准页复用的探测 ----------

    /** 当前前台是不是钉钉的考勤打卡页（按考勤小程序底栏的 h5_tabbaritem 判断） */
    internal fun isOnAttendancePage(): Boolean {
        val service = PunchService.instance() ?: return false
        val roots = rootsOf(service, AppLauncher.DINGTALK_PACKAGE)
        if (roots.isEmpty()) return false
        return isAttendancePage(roots)
    }

    /** 在钉钉首页找「打卡」快捷入口并点击；找到并点了返回 true */
    internal fun openAttendanceEntry(service: PunchService): Boolean {
        val roots = rootsOf(service, AppLauncher.DINGTALK_PACKAGE)
        if (roots.isEmpty()) return false
        val quick = find(roots, listOf("打卡"), PUNCH_EXCLUDE) ?: return false
        return click(service, quick)
    }

    private fun finish(title: String, message: String) {
        val ctx = plan?.context
        disarm("finished: $title")
        if (ctx != null) report(ctx, title, message)
    }

    private fun report(context: Context, title: String, message: String) {
        Log.i(TAG, "punch result: $title | $message")
        AlarmNotifier.showPunchResult(context, title, message)
    }

    // ---------- 节点查找 / 点击 ----------

    private fun find(
        roots: List<AccessibilityNodeInfo>,
        keywords: List<String>,
        exclude: List<String>
    ): AccessibilityNodeInfo? {
        val candidates = mutableListOf<Pair<String, AccessibilityNodeInfo>>()
        roots.forEach { collect(it, candidates, 0, 0) }

        var best: AccessibilityNodeInfo? = null
        var bestScore = Int.MAX_VALUE
        for ((raw, node) in candidates) {
            val text = raw.trim()
            if (text.isEmpty()) continue
            if (exclude.any { text.contains(it) }) continue
            for ((index, keyword) in keywords.withIndex()) {
                val tier = when {
                    text == keyword -> 0
                    text.startsWith(keyword) -> 1
                    text.contains(keyword) -> 2
                    else -> -1
                }
                if (tier < 0) continue
                val score = tier * 100 + index
                if (score < bestScore) {
                    bestScore = score
                    best = node
                }
            }
        }
        return best
    }

    private fun collect(
        node: AccessibilityNodeInfo,
        out: MutableList<Pair<String, AccessibilityNodeInfo>>,
        depth: Int,
        count: Int
    ): Int {
        if (depth > 40 || count >= 1500) return count
        node.text?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it to node) }
        node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { out.add(it to node) }

        var scanned = count + 1
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            scanned = collect(child, out, depth + 1, scanned)
            if (scanned >= 1500) break
        }
        return scanned
    }

    /** 自身不可点时向上找可点的祖先；仍不行就按坐标点 */
    private fun click(service: PunchService, node: AccessibilityNodeInfo): Boolean {
        var cursor: AccessibilityNodeInfo? = node
        var depth = 0
        while (cursor != null && depth < 7) {
            val current = cursor
            if (current.isClickable) {
                val ok = runCatching {
                    current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                }.getOrDefault(false)
                if (ok) return true
            }
            cursor = runCatching { current.parent }.getOrNull()
            depth++
        }
        val rect = Rect()
        node.getBoundsInScreen(rect)
        return rect.width() > 0 && rect.height() > 0 && service.tap(rect.centerX(), rect.centerY())
    }

    private fun allText(roots: List<AccessibilityNodeInfo>): String {
        val out = mutableListOf<Pair<String, AccessibilityNodeInfo>>()
        roots.forEach { collect(it, out, 0, 0) }
        return out.joinToString(" ") { it.first }
    }

    /** 找不到目标时，把界面实际暴露给无障碍的文字打出来，方便对症调整 */
    private fun logSample(roots: List<AccessibilityNodeInfo>, tag: String) {
        val out = mutableListOf<Pair<String, AccessibilityNodeInfo>>()
        roots.forEach { collect(it, out, 0, 0) }
        val texts = out.map { it.first.trim() }.filter { it.isNotEmpty() }.distinct().take(25)
        Log.i(TAG, "punch sample[$tag] nodes=${out.size} texts=$texts")
    }

    internal fun isDingTalk(pkg: String): Boolean =
        pkg.startsWith(AppLauncher.DINGTALK_PACKAGE) || pkg.contains("dingtalk", ignoreCase = true)
}
