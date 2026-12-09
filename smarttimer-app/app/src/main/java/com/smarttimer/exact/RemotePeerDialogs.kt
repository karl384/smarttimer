package com.smarttimer.exact

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * 「控制另一台手机」的凭证窗口。
 *
 * - 记住用过的「设备码 + 口令」，下次点开列表即可一键连接，不必重复输入；
 * - 不管是设备码不对还是口令不对，一律在**输入窗口**里显示统一的
 *   「输入错误」红字提示，窗口不关闭，方便原地改；不会用一次性 toast 打发掉。
 *
 * 首页 MainActivity 和内置控制台 RemoteConsoleActivity 共用这一套对话框：
 * 控制台里发现凭证无效时，会重新弹出同一个输入窗口让用户修正。
 */
object RemotePeerDialogs {

    private val ERR_COLOR = 0xFFDC2626.toInt()
    private val TEXT_COLOR = 0xFF111827.toInt()
    private val HINT_COLOR = 0xFF6B7280.toInt()

    /** 统一的错误主文案：不区分是设备码还是口令错，避免把哪个对、哪个错泄露出去 */
    private const val ERR_MAIN = "输入错误：设备码或口令不正确，请检查后重新输入"

    private fun dp(context: Context, v: Int): Int =
        (v * context.resources.displayMetrics.density).toInt()

    private fun label(context: Context, text: String) = TextView(context).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(TEXT_COLOR)
        setPadding(0, dp(context, 10), 0, dp(context, 4))
    }

    private fun note(context: Context, text: String) = TextView(context).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setTextColor(HINT_COLOR)
        setPadding(0, dp(context, 8), 0, 0)
    }

    private fun toast(context: Context, msg: String) =
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()

    /** 已记住设备的显示名：有备注就显示「备注（设备码）」 */
    private fun displayName(p: PeerDevice): String =
        if (p.alias.isBlank()) p.id else "${p.alias}（${p.id}）"

    private fun fmtTime(ms: Long): String =
        if (ms <= 0) "" else
            java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault())
                .format(java.util.Date(ms))

    /**
     * 设备条目用自定义 View 渲染，不用 AlertDialog.setItems()。
     * 原因：部分国产 ROM（如 realme UI）同时设置 setMessage() + setItems() 时，
     * 列表会被系统布局吞掉，只剩提示文字和按钮，导致「记住了却点不到」。
     */
    private fun peerItem(
        context: Context,
        title: String,
        sub: String,
        onClick: () -> Unit
    ): View {
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.topMargin = dp(context, 8)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = lp
            setPadding(dp(context, 14), dp(context, 11), dp(context, 14), dp(context, 11))
            setBackgroundColor(0xFFEFF6FF.toInt())
            addView(TextView(context).apply {
                text = title
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                setTextColor(0xFF1D4ED8.toInt())
            })
            if (sub.isNotBlank()) addView(note(context, sub))
            setOnClickListener { onClick() }
        }
    }

    /** 打开入口：有记录就列出来点选，没有就直接进输入窗口 */
    fun showPicker(activity: Activity, onConnect: (PeerDevice) -> Unit) {
        val peers = RemoteSettings.peerDevices(activity)
        if (peers.isEmpty()) {
            showAddDialog(activity, onConnect = onConnect)
            return
        }
        lateinit var dialog: AlertDialog
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 20), dp(activity, 8), dp(activity, 20), dp(activity, 4))
        }
        box.addView(note(activity, "点设备名直接连接，不用再输设备码和口令；最多记住 12 台。"))
        peers.forEach { p ->
            box.addView(peerItem(
                activity,
                displayName(p),
                "最近使用：" + fmtTime(p.lastUsed),
                onClick = {
                    dialog.dismiss()
                    RemoteSettings.touchPeer(activity, p.id)
                    onConnect(p)
                }
            ))
        }
        dialog = AlertDialog.Builder(activity)
            .setTitle("控制另一台手机 · 已记住 ${peers.size} 台")
            .setView(ScrollView(activity).apply { addView(box) })
            .setPositiveButton("+ 新设备") { _, _ -> showAddDialog(activity, onConnect = onConnect) }
            .setNeutralButton("管理") { _, _ -> showManageDialog(activity, onConnect) }
            .setNegativeButton("取消", null)
            .create()
        dialog.show()
    }

    /** 管理已记住的设备：点条目删除，另有「清除全部」和「+ 新设备」 */
    fun showManageDialog(activity: Activity, onConnect: (PeerDevice) -> Unit) {
        val peers = RemoteSettings.peerDevices(activity)
        if (peers.isEmpty()) {
            toast(activity, "还没有记住任何设备")
            showAddDialog(activity, onConnect = onConnect)
            return
        }
        lateinit var dialog: AlertDialog
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 20), dp(activity, 8), dp(activity, 20), dp(activity, 4))
        }
        box.addView(note(activity, "点某台设备即可删除；口令只保存在本机 App 私有存储里。"))
        peers.forEach { p ->
            box.addView(peerItem(
                activity,
                "删除　${displayName(p)}",
                "点这里移除这台设备",
                onClick = {
                    RemoteSettings.forgetPeer(activity, p.id)
                    toast(activity, "已删除 ${p.id}")
                    dialog.dismiss()
                    showPicker(activity, onConnect)
                }
            ))
        }
        dialog = AlertDialog.Builder(activity)
            .setTitle("管理已记住的设备 · ${peers.size} 台")
            .setView(ScrollView(activity).apply { addView(box) })
            .setPositiveButton("+ 新设备") { _, _ -> showAddDialog(activity, onConnect = onConnect) }
            .setNeutralButton("清除全部") { _, _ ->
                AlertDialog.Builder(activity)
                    .setTitle("清除全部记录")
                    .setMessage("将删除全部 ${peers.size} 台已记住设备的设备码和口令。")
                    .setPositiveButton("确认清除") { _, _ ->
                        RemoteSettings.clearPeers(activity)
                        toast(activity, "已清除全部记录")
                        dialog.dismiss()
                        showAddDialog(activity, onConnect = onConnect)
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            .setNegativeButton("返回") { _, _ -> showPicker(activity, onConnect) }
            .create()
        dialog.show()
    }

    /**
     * 输入窗口。
     *
     * @param preset 预填的凭证（控制台检测到凭证无效回弹时用）
     * @param error  统一「输入错误」提示的补充原因（可空）
     */
    fun showAddDialog(
        activity: Activity,
        preset: PeerDevice? = null,
        error: String? = null,
        onConnect: (PeerDevice) -> Unit
    ) {
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 22), dp(activity, 8), dp(activity, 22), dp(activity, 2))
        }

        val errView = TextView(activity).apply {
            text = buildString {
                append(ERR_MAIN)
                if (!error.isNullOrBlank()) append("\n").append(error)
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setBackgroundColor(ERR_COLOR)
            setPadding(dp(activity, 10), dp(activity, 8), dp(activity, 10), dp(activity, 8))
            visibility = if (error == null) View.GONE else View.VISIBLE
        }
        box.addView(errView)

        box.addView(label(activity, "被控手机的设备码"))
        val idInput = EditText(activity).apply {
            hint = "例如 st-7k3f9a，或直接粘贴 st-7k3f9a:口令"
            inputType = InputType.TYPE_CLASS_TEXT
            setTextColor(TEXT_COLOR)
            setText(preset?.id.orEmpty())
        }
        box.addView(idInput)

        box.addView(label(activity, "被控手机的控制口令"))
        val pwInput = EditText(activity).apply {
            hint = "在被控手机「远程控制」里设置的口令"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(TEXT_COLOR)
            setText(preset?.password.orEmpty())
        }
        box.addView(pwInput)

        val showPw = CheckBox(activity).apply {
            text = "显示口令"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(HINT_COLOR)
        }
        showPw.setOnCheckedChangeListener { _, checked ->
            val s = pwInput.text.toString()
            pwInput.inputType = if (checked) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            pwInput.setText(s)
            pwInput.setSelection(s.length)
        }
        box.addView(showPw)

        box.addView(label(activity, "备注（可选，方便区分多台手机）"))
        val aliasInput = EditText(activity).apply {
            hint = "例如：家里的手机"
            inputType = InputType.TYPE_CLASS_TEXT
            setTextColor(TEXT_COLOR)
            setText(preset?.alias.orEmpty())
        }
        box.addView(aliasInput)

        val remember = CheckBox(activity).apply {
            text = "记住这台设备（下次点开可一键连接）"
            isChecked = true
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(TEXT_COLOR)
            setPadding(0, dp(activity, 8), 0, 0)
        }
        box.addView(remember)

        box.addView(note(activity, "被控手机打开「远程控制台」区块即可看到自己的设备码；口令区分大小写。"))

        val dialog = AlertDialog.Builder(activity)
            .setTitle("控制另一台手机")
            .setView(ScrollView(activity).apply { addView(box) })
            .setPositiveButton("打开控制台", null)
            .setNeutralButton("已记住的设备") { _, _ -> showPicker(activity, onConnect) }
            .setNegativeButton("取消", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                var id = idInput.text.toString().trim().lowercase()
                var pw = pwInput.text.toString().trim()
                // 支持把「设备码:口令」整串粘到第一栏
                val sep = id.indexOfAny(charArrayOf(':', '：'))
                if (sep > 0) {
                    val tail = id.substring(sep + 1).trim()
                    id = id.substring(0, sep).trim()
                    if (pw.isBlank()) pw = tail
                }

                val reason = validate(id, pw)
                if (reason != null) {
                    // 关键：错误留在输入窗口里，窗口不关闭
                    errView.text = "$ERR_MAIN\n$reason"
                    errView.visibility = View.VISIBLE
                    idInput.error = "输入错误"
                    pwInput.error = "输入错误"
                    return@setOnClickListener
                }
                idInput.error = null
                pwInput.error = null

                if (remember.isChecked) {
                    RemoteSettings.rememberPeer(activity, id, pw, aliasInput.text.toString())
                } else {
                    // 不记住 = 顺手清掉这台设备的旧记录，避免下次仍用旧口令连上
                    RemoteSettings.forgetPeer(activity, id)
                }
                dialog.dismiss()
                onConnect(PeerDevice(id, pw, aliasInput.text.toString().trim()))
            }
        }
        dialog.show()
    }

    /** 本地校验：只判断「填没填对格式」，口令是否正确由云端结果回传后再提示 */
    private fun validate(id: String, pw: String): String? = when {
        id.isBlank() || pw.isBlank() -> "设备码和口令都不能为空"
        id.length !in 3..24 -> "设备码长度应为 3–24 位"
        !id.all { it.isLetterOrDigit() || it == '-' } -> "设备码只能包含字母、数字和连字符"
        else -> null
    }
}
