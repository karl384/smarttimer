package com.smarttimer.exact

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random

/**
 * 一台「被控手机」的凭证。控制端（App 首页「控制另一台手机」）会把用过的
 * 设备码 + 口令记在本地，下次点开可一键连接，不必重复输入。
 *
 * 注意：口令以明文保存在 App 私有的 SharedPreferences 里（和本机自己的
 * `password` 一样），只有本 App 能读；清除记录请用控制台里的「管理」。
 */
data class PeerDevice(
    val id: String,
    val password: String,
    val alias: String = "",
    val lastUsed: Long = 0L
)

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
    private const val KEY_PEER_DEVICES = "peer_devices"
    private const val MAX_PEER_DEVICES = 12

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

    // ---------------------------------------------------------------------
    // 被控设备记忆：控制端（另一台手机）用过的「设备码 + 口令」本地留存。
    // JSON 数组存在同一份 SharedPreferences 里，最多保留 MAX_PEER_DEVICES 台，
    // 按最近使用时间倒序，超出时丢掉最久没用的那台。
    // ---------------------------------------------------------------------

    fun peerDevices(context: Context): List<PeerDevice> {
        val raw = prefs(context).getString(KEY_PEER_DEVICES, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").trim()
                if (id.isBlank()) return@mapNotNull null
                PeerDevice(
                    id = id,
                    password = o.optString("pw"),
                    alias = o.optString("alias"),
                    lastUsed = o.optLong("last", 0L)
                )
            }.sortedByDescending { it.lastUsed }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun savePeers(context: Context, list: List<PeerDevice>) {
        val arr = JSONArray()
        list.take(MAX_PEER_DEVICES).forEach {
            arr.put(JSONObject().apply {
                put("id", it.id)
                put("pw", it.password)
                put("alias", it.alias)
                put("last", it.lastUsed)
            })
        }
        prefs(context).edit().putString(KEY_PEER_DEVICES, arr.toString()).apply()
    }

    /** 保存（或更新）一台被控设备，并把它置顶为「最近使用」 */
    fun rememberPeer(context: Context, id: String, password: String, alias: String = "") {
        val cleanId = id.trim().lowercase()
        if (cleanId.isBlank()) return
        val list = peerDevices(context).filterNot { it.id.equals(cleanId, true) }.toMutableList()
        list.add(0, PeerDevice(cleanId, password, alias.trim(), System.currentTimeMillis()))
        savePeers(context, list)
    }

    /** 只是点了一下已有记录：刷新最近使用时间，不改口令 */
    fun touchPeer(context: Context, id: String) {
        val list = peerDevices(context).toMutableList()
        val idx = list.indexOfFirst { it.id.equals(id, true) }
        if (idx < 0) return
        list[idx] = list[idx].copy(lastUsed = System.currentTimeMillis())
        savePeers(context, list.sortedByDescending { it.lastUsed })
    }

    fun forgetPeer(context: Context, id: String) {
        savePeers(context, peerDevices(context).filterNot { it.id.equals(id, true) })
    }

    fun clearPeers(context: Context) {
        prefs(context).edit().remove(KEY_PEER_DEVICES).apply()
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
