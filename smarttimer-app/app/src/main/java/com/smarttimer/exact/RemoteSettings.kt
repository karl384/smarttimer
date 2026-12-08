package com.smarttimer.exact

import android.content.Context
import kotlin.random.Random

/**
 * 远程控制（短信 + 云端）的配置，SharedPreferences 存储。
 *
 * 安全模型：
 *  - 短信通道：白名单号码发来的指令免口令直接执行；其它号码必须带口令；
 *  - 云端通道：一律要求口令（云端不知道谁在发）。
 *
 * 多设备：每台手机有唯一的「设备码」（deviceId），云端指令按设备码隔离，
 * 避免多台手机抢同一条指令；控制端需同时知道设备码 + 口令才能操作。
 */
object RemoteSettings {

    private const val PREF = "remote_control"
    private const val KEY_SMS_ENABLED = "sms_enabled"
    private const val KEY_CLOUD_ENABLED = "cloud_enabled"
    private const val KEY_WHITELIST = "whitelist_numbers"
    private const val KEY_PASSWORD = "password"
    private const val KEY_LAST_POLL = "last_poll_at"
    private const val KEY_LAST_RESULT = "last_poll_result"
    private const val KEY_DEVICE_ID = "cloud_device_id"

    /** 设备码可用的字符（去掉了易混淆的 0/o/1/l） */
    private const val ID_ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun isSmsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SMS_ENABLED, false)

    fun setSmsEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_SMS_ENABLED, value).apply()
    }

    fun isCloudEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_CLOUD_ENABLED, false)

    fun setCloudEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_CLOUD_ENABLED, value).apply()
    }

    /** 白名单号码，任意分隔（空格/逗号/换行）；号码按纯数字比对 */
    fun whitelist(context: Context): List<String> =
        prefs(context).getString(KEY_WHITELIST, "")
            ?.split(",", " ", ";", "；", "\n")
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?: emptyList()

    fun setWhitelist(context: Context, value: String) {
        prefs(context).edit().putString(KEY_WHITELIST, value).apply()
    }

    /** 控制口令；空串表示尚未设置（此时远程指令一律拒绝） */
    fun password(context: Context): String =
        prefs(context).getString(KEY_PASSWORD, "") ?: ""

    fun setPassword(context: Context, value: String) {
        prefs(context).edit().putString(KEY_PASSWORD, value.trim()).apply()
    }

    fun lastPollAt(context: Context): Long =
        prefs(context).getLong(KEY_LAST_POLL, 0L)

    /**
     * 本机设备码。首次访问时自动生成（st-xxxxxx），之后固定在本地。
     * 控制端必须填这个码，指令才会被本机认领，所以两台手机不会互相干扰。
     */
    fun deviceId(context: Context): String {
        val p = prefs(context)
        val existing = p.getString(KEY_DEVICE_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val generated = "st-" + (1..6)
            .map { ID_ALPHABET[Random.nextInt(ID_ALPHABET.length)] }
            .joinToString("")
        p.edit().putString(KEY_DEVICE_ID, generated).apply()
        return generated
    }

    /** 修改设备码（只保留字母数字和连字符，小写，最长 24 位）；返回最终生效的值 */
    fun setDeviceId(context: Context, value: String): String {
        val cleaned = value.trim().lowercase()
            .filter { it.isLetterOrDigit() || it == '-' }
            .take(24)
        if (cleaned.isNotBlank()) {
            prefs(context).edit().putString(KEY_DEVICE_ID, cleaned).apply()
        }
        return deviceId(context)
    }

    fun markPolled(context: Context, now: Long, result: String) {
        prefs(context).edit()
            .putLong(KEY_LAST_POLL, now)
            .putString(KEY_LAST_RESULT, result)
            .apply()
    }

    fun lastPollResult(context: Context): String =
        prefs(context).getString(KEY_LAST_RESULT, "") ?: ""

    /** 号码是否在白名单：纯数字比对，容忍 +86 前缀 / 尾号 */
    fun isWhitelisted(context: Context, address: String?): Boolean {
        if (address.isNullOrBlank()) return false
        val digits = address.filter { it.isDigit() }
        if (digits.isEmpty()) return false
        return whitelist(context).any { w ->
            val wd = w.filter { it.isDigit() }
            wd.isNotEmpty() && (digits == wd || digits.endsWith(wd) || wd.endsWith(digits))
        }
    }
}
