package com.smarttimer.exact

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject

/**
 * App 内置远程控制台。
 *
 * 复用 `assets/console.html`（与网页版同一份页面），把它塞进 WebView：
 *  - 用 loadDataWithBaseURL 给页面一个 https 来源，浏览器才会正常执行 fetch，
 *    也能让 Supabase 的 CORS 回显生效（实测 preflight 返回 *）；
 *  - 设备码 / 口令通过 window.__ST_PARAMS__ 注入，无需手输；
 *  - WebChromeClient 必须设置，否则页面里的 prompt()/confirm() 不会弹出；
 *  - 页面通过 __ST_ANDROID__.onInputError() 把「设备码 / 口令不对」回传，
 *    App 会重新弹出输入窗口，原地提示「输入错误」并让用户改，不跳页面。
 *
 * 两种用法：
 *  - 控制本机：device = 本机设备码，口令取本机设置；
 *  - 控制另一台手机：从「已记住的设备」里一键选，或在输入窗口新填。
 *    顶栏「切换」可以在控制台里直接换被控设备。
 */
class RemoteConsoleActivity : Activity() {

    private var web: WebView? = null
    private var deviceView: TextView? = null
    private var currentDevice: String = ""
    private var currentPw: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val device = intent.getStringExtra(EXTRA_DEVICE)?.trim().orEmpty()
            .ifBlank { RemoteSettings.deviceId(this) }
        val password = intent.getStringExtra(EXTRA_PW) ?: RemoteSettings.password(this)

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.WHITE)
            setPadding(dp(14), dp(10), dp(10), dp(10))
        }
        val titleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titleBox.addView(TextView(this).apply {
            text = "远程控制台"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFF111827.toInt())
        })
        deviceView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextColor(0xFF6B7280.toInt())
            setPadding(0, dp(2), 0, 0)
        }
        titleBox.addView(deviceView)
        bar.addView(titleBox, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(TextView(this).apply {
            text = "切换"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(0xFF2563EB.toInt())
            setPadding(dp(12), dp(6), dp(6), dp(6))
            setOnClickListener {
                RemotePeerDialogs.showPicker(this@RemoteConsoleActivity) { peer ->
                    loadConsole(peer.id, peer.password)
                }
            }
        })
        bar.addView(TextView(this).apply {
            text = "关闭"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(0xFF2563EB.toInt())
            setPadding(dp(12), dp(6), dp(6), dp(6))
            setOnClickListener { finish() }
        })

        val view = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.cacheMode = WebSettings.LOAD_DEFAULT
            settings.mediaPlaybackRequiresUserGesture = true
            // prompt()/confirm() 依赖 WebChromeClient，默认实现会直接返回 null/false
            webChromeClient = WebChromeClient()
            webViewClient = WebViewClient()
            setBackgroundColor(0xFFF4F5F7.toInt())
            addJavascriptInterface(AndroidBridge(), JS_BRIDGE)
        }
        web = view

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFFF4F5F7.toInt())
        }
        root.addView(bar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        root.addView(view, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        setContentView(root)

        loadConsole(device, password)
    }

    /** 载入（或重新载入）某个被控设备的控制台；切换设备时复用同一个 WebView */
    private fun loadConsole(device: String, password: String) {
        currentDevice = device
        currentPw = password
        deviceView?.text = "被控设备：$device"

        val html = try {
            assets.open("console.html").bufferedReader().use { it.readText() }
        } catch (e: Exception) {
            null
        }

        val view = web ?: return
        if (html == null) {
            view.loadDataWithBaseURL(
                BASE_URL,
                "<html><body style='padding:24px;font-family:sans-serif'>控制台页面缺失（assets/console.html）。</body></html>",
                "text/html", "UTF-8", null
            )
            return
        }
        val params = JSONObject().apply {
            put("device", device)
            put("pw", password)
            put("embed", true)
        }
        val inject = "<script>window.__ST_PARAMS__=$params</script>"
        val page = if (html.contains("<head>")) {
            html.replaceFirst("<head>", "<head>$inject")
        } else {
            inject + html
        }
        view.loadDataWithBaseURL(BASE_URL, page, "text/html", "UTF-8", null)
    }

    /**
     * 网页端在两种情况下回调：
     *  1. 查不到该设备码的状态上报（设备码不存在 / 手机没开云端控制）；
     *  2. 指令结果里出现「口令不对 / 拒绝 / 未设置」。
     * 统一在输入窗口里提示「输入错误」，并预填刚才的凭证方便原地修改。
     */
    private fun showInputError(reason: String) {
        // 结果可能迟到：页面已经关掉时别再弹窗
        if (isFinishing || isDestroyed) return
        RemotePeerDialogs.showAddDialog(
            activity = this,
            preset = PeerDevice(currentDevice, currentPw),
            error = reason,
            onConnect = { peer -> loadConsole(peer.id, peer.password) }
        )
    }

    /** 供页面 JS 调用的桥；方法必须标注 @JavascriptInterface */
    private inner class AndroidBridge {
        @JavascriptInterface
        fun onInputError(reason: String) {
            runOnUiThread { showInputError(reason) }
        }

        /** App 内置控制台走原生 HTTP 发实时通知，绕开 WebView 的跨域限制 */
        @JavascriptInterface
        fun notifyCommand(device: String) {
            Thread {
                runCatching { CloudApi.notifyNewCommand(device) }
            }.start()
        }

        /**
         * App 内置控制台用原生 HMAC 给指令签名，不依赖 WebView 的 crypto.subtle
         * 是否处于安全上下文。网页版没有这个桥，走页面内的 Web Crypto。
         * 拼接顺序与被控端 CommandAuth.canonical 一致：device|cmd|ts|nonce
         */
        @JavascriptInterface
        fun signCommand(pw: String, device: String, cmd: String, ts: Long, nonce: String): String {
            return CommandAuth.hmacSha256Hex(pw, CommandAuth.canonical(device, cmd, ts, nonce))
        }
    }

    override fun onDestroy() {
        web?.apply {
            loadUrl("about:blank")
            destroy()
        }
        web = null
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val EXTRA_DEVICE = "device"
        private const val EXTRA_PW = "pw"
        private const val JS_BRIDGE = "__ST_ANDROID__"

        /** 给页面一个稳定来源，让 fetch / CORS 走正常网页通道 */
        private const val BASE_URL = "https://smarttimer.local/"

        fun intent(context: Context, device: String, password: String): Intent =
            Intent(context, RemoteConsoleActivity::class.java)
                .putExtra(EXTRA_DEVICE, device)
                .putExtra(EXTRA_PW, password)
    }
}
