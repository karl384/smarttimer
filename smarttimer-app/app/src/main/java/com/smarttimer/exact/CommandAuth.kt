package com.smarttimer.exact

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * 云端指令的身份认证（v1.9.11 安全加固）。
 *
 * 旧版把控制口令明文写进 st_commands.passwd，而 Supabase 的 publishable key
 * 是公开的、RLS 又全放行 —— 任何人都能读到所有人的口令、伪造指令控制任意手机。
 *
 * 新版改为 HMAC-SHA256：
 *  - 口令只留在控制端（浏览器/App）和被控端本地，永不上云；
 *  - 控制端对 `device|cmd_text|ts|nonce` 用口令算签名，云端只存签名+时间戳+nonce；
 *  - 被控端用本地口令重算签名比对，一致才执行。
 *
 * 另加两道防重放：时间戳超过 5 分钟拒绝；同一 nonce 用过即拒绝（本地记录）。
 * 即使攻击者把一条合法指令原样重发，也会因 nonce 重复被拒。
 */
object CommandAuth {

    /** 允许的时间偏差窗口：5 分钟（兼顾两台手机时钟误差与防重放） */
    const val WINDOW_MS = 5 * 60 * 1000L

    private const val PREF = "cmd_auth"
    private const val KEY_USED_NONCES = "used_nonces"
    private const val MAX_NONCES = 200

    sealed class VerifyResult {
        object Ok : VerifyResult()
        data class Rejected(val reason: String) : VerifyResult()
    }

    /** 规范的待签名文本，必须与控制台 hmacHex 的拼接顺序完全一致 */
    fun canonical(device: String, cmd: String, ts: Long, nonce: String): String =
        "$device|$cmd|$ts|$nonce"

    /** HMAC-SHA256，输出 64 位小写十六进制，与网页端保持一致 */
    fun hmacSha256Hex(key: String, data: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(data.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /**
     * 校验一条指令。必须在子线程调用（内部有 SharedPreferences 读写，量很小）。
     * 失败原因一律带「口令/拒绝/过期」等字样，控制台据此弹出输入错误提示。
     */
    fun verify(
        context: Context,
        localPassword: String,
        device: String,
        cmd: String,
        ts: Long,
        nonce: String,
        sig: String,
        now: Long = System.currentTimeMillis()
    ): VerifyResult {
        if (localPassword.isBlank()) {
            return VerifyResult.Rejected("未设置控制口令，指令被拒绝。请在本机「远程控制」里设置口令。")
        }
        if (sig.isBlank() || ts <= 0 || nonce.isBlank()) {
            return VerifyResult.Rejected("指令未带有效签名（控制端版本过低），指令被拒绝。请把两台手机都升级到 v1.9.11。")
        }
        if (abs(now - ts) > WINDOW_MS) {
            return VerifyResult.Rejected("指令已过期或两台手机时间不同步，指令被拒绝。")
        }
        val expected = hmacSha256Hex(localPassword, canonical(device, cmd, ts, nonce))
        if (!constantTimeEquals(expected, sig.trim().lowercase())) {
            return VerifyResult.Rejected("口令不对（签名校验失败），指令被拒绝。")
        }
        if (nonceUsed(context, nonce, now)) {
            return VerifyResult.Rejected("指令重复发送（nonce 已使用），指令被拒绝。")
        }
        markNonce(context, nonce, now)
        return VerifyResult.Ok
    }

    /** 恒定时间比较，避免通过耗时差异推断签名前缀 */
    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /** 只保留时间窗口内的 nonce，过期自动清除，避免无限增长 */
    private fun loadNonces(context: Context, now: Long): JSONArray {
        val raw = prefs(context).getString(KEY_USED_NONCES, "[]") ?: "[]"
        val src = try { JSONArray(raw) } catch (e: Exception) { JSONArray() }
        val kept = JSONArray()
        for (i in 0 until src.length()) {
            val o = src.optJSONObject(i) ?: continue
            if (now - o.optLong("t", 0) <= WINDOW_MS) kept.put(o)
        }
        return kept
    }

    private fun nonceUsed(context: Context, nonce: String, now: Long): Boolean {
        val arr = loadNonces(context, now)
        for (i in 0 until arr.length()) {
            if (arr.optJSONObject(i)?.optString("n") == nonce) return true
        }
        return false
    }

    private fun markNonce(context: Context, nonce: String, now: Long) {
        val arr = loadNonces(context, now)
        arr.put(JSONObject().put("n", nonce).put("t", now))
        while (arr.length() > MAX_NONCES) arr.remove(0)
        prefs(context).edit().putString(KEY_USED_NONCES, arr.toString()).apply()
    }
}
