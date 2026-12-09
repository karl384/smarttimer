package com.smarttimer.exact

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 云端指令队列的最小 REST 客户端（PostgREST 数据面）。
 *
 * 只用 JDK 自带 HttpURLConnection，不引第三方网络库：
 *  - 鉴权：`apikey` + `Authorization: Bearer`（Supabase publishable key 双头）；
 *  - 读：GET  {base}/st_commands?device=eq.<设备码>&status=eq.pending
 *  - 改：PATCH {base}/st_commands?id=eq.<id>
 *  - 状态上报：POST {base}/st_state + Prefer: resolution=merge-duplicates（upsert）
 */
object CloudApi {

    private const val TAG = "SmartTimer"

    class HttpException(val status: Int, message: String) : Exception("HTTP $status: $message")

    private fun open(method: String, url: String): HttpURLConnection {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = 10_000
        conn.readTimeout = 15_000
        conn.setRequestProperty("apikey", CloudConfig.PUBLISHABLE_KEY)
        conn.setRequestProperty("Authorization", "Bearer ${CloudConfig.PUBLISHABLE_KEY}")
        conn.setRequestProperty("Accept", "application/json")
        return conn
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    /** 拉取待执行指令（最老的在前）；只取本机设备码对应的那一条队列 */
    fun fetchPendingCommands(context: Context, limit: Int = 10): JSONArray {
        // 必须显式 select：加固后 passwd 列对 anon 撤权，SELECT * 会触碰 passwd 报 42501，
        // 导致被控端完全拉不到指令。只选 HMAC 验签所需的列。
        val url = "${CloudConfig.DB_BASE}/st_commands" +
            "?select=id,device,cmd_text,sig,ts,nonce,source,status,created_at" +
            "&device=eq.${encode(RemoteSettings.deviceId(context))}" +
            "&status=eq.pending&order=id.asc&limit=$limit"
        val conn = open("GET", url)
        return try {
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw HttpException(code, body.take(200))
            JSONArray(body)
        } finally {
            conn.disconnect()
        }
    }

    /** 回写指令执行结果 */
    fun finishCommand(id: Long, ok: Boolean, result: String) {
        val url = "${CloudConfig.DB_BASE}/st_commands?id=eq.$id"
        val payload = JSONObject().apply {
            put("status", if (ok) "done" else "failed")
            put("result", result)
            put("executed_at", isoNow())
        }
        val conn = open("PATCH", url)
        try {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            // 不要求 return=representation：加固后 passwd 列对 anon 撤权，
            // PostgREST 回写整行会触碰 passwd 并报 42501，导致执行结果回写失败。
            // PATCH 无返回体即可（HTTP 204），客户端本就不读取回写内容。
            conn.outputStream.use { it.write(payload.toString().toByteArray()) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val body = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                Log.w(TAG, "finishCommand($id) HTTP $code: ${body.take(200)}")
            }
        } finally {
            conn.disconnect()
        }
    }

    /** 上报本机定时列表状态（控制台页面展示用），按设备码区分 */
    fun upsertState(context: Context, payload: JSONObject) {
        val url = "${CloudConfig.DB_BASE}/st_state"
        val row = JSONObject().apply {
            put("device", RemoteSettings.deviceId(context))
            put("payload", payload)
            put("updated_at", isoNow())
        }
        val conn = open("POST", url)
        try {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Prefer", "resolution=merge-duplicates")
            conn.outputStream.use { it.write(row.toString().toByteArray()) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val body = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                Log.w(TAG, "upsertState HTTP $code: ${body.take(200)}")
            }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * 控制端下发指令后调用：向被控手机订阅的 Realtime 频道发一条广播，
     * 它的前台服务收到就会立刻拉取执行。走原生 HTTP 时不受 CORS 影响。
     * 广播不含指令内容，也不参与口令校验，失败时手机端还有 1 分钟轮询兜底。
     */
    fun notifyNewCommand(device: String) {
        val payload = JSONObject().apply {
            put("messages", JSONArray().put(JSONObject().apply {
                put("topic", CloudConfig.NOTIFY_TOPIC_PREFIX + device)
                put("event", "new-command")
                put("payload", JSONObject())
                put("private", false)
            }))
        }
        val conn = open("POST", CloudConfig.BROADCAST_URL)
        try {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(payload.toString().toByteArray()) }
            val code = conn.responseCode
            if (code !in 200..299) Log.w(TAG, "notifyNewCommand HTTP $code")
        } finally {
            conn.disconnect()
        }
    }

    private fun isoNow(): String =
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
            .format(java.util.Date())

    /** 把当前定时列表 + 本机可启动应用整理成上报 JSON */
    fun buildStatePayload(context: Context): JSONObject {
        val timers = JSONArray()
        // 供控制台「远程新增」里选目标应用：包名 + 显示名，最多 200 个
        val apps = JSONArray()
        runCatching {
            AppLauncher.launchableApps(context).take(200).forEach { entry ->
                apps.put(JSONObject().apply {
                    put("label", entry.label)
                    put("pkg", entry.packageName)
                })
            }
        }
        TimerStore.all(context).sortedBy { it.triggerAtMillis }.forEach { spec ->
            timers.put(JSONObject().apply {
                put("id", spec.id)
                put("label", spec.label)
                put("enabled", spec.enabled)
                put("repeat", if (spec.isRepeating) spec.repeat.label() else "仅一次")
                put("time", if (spec.isRepeating) {
                    String.format(
                        java.util.Locale.US, "%02d:%02d",
                        spec.repeat.hour, spec.repeat.minute
                    )
                } else {
                    java.text.SimpleDateFormat("MM-dd HH:mm", Locale.SIMPLIFIED_CHINESE)
                        .format(java.util.Date(spec.baseAtMillis))
                })
                put("next", if (spec.enabled) {
                    java.text.SimpleDateFormat("MM-dd HH:mm", Locale.SIMPLIFIED_CHINESE)
                        .format(java.util.Date(spec.triggerAtMillis))
                } else "")
                put("target", spec.launchLabel)
                put("punch", spec.punch.enabled)
            })
        }
        return JSONObject().apply {
            put("timers", timers)
            put("apps", apps)
            put("reported_at", System.currentTimeMillis())
        }
    }
}
