package com.smarttimer.exact

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.SmsManager
import android.util.Log
import android.provider.Telephony

/**
 * 短信远程控制入口。
 *
 * 收到短信 → 总开关 & 白名单/口令校验 → 解析执行 → 短信回执。
 * 指令必须以「定时器」开头，非白名单号码必须在「定时器」后紧跟口令：
 *   定时器 abc123 启用 打卡
 *
 * 权限：RECEIVE_SMS / SEND_SMS 都要运行时授予（主界面「远程控制」里开启时申请）。
 */
class SmsCommandReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        if (!RemoteSettings.isSmsEnabled(context)) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: return
        val sender = messages.firstOrNull()?.originatingAddress ?: return
        // 多段短信拼回完整内容
        val body = messages.joinToString("") { it.messageBody ?: "" }.trim()
        if (body.isEmpty()) return

        Log.i(TAG, "sms from=$sender len=${body.length} isCommand=${RemoteCommandParser.isCommand(body)}")
        if (!RemoteCommandParser.isCommand(body)) return

        val reply = handle(context, sender, body)
        Log.i(TAG, "sms reply: $reply")
        if (reply.isNotBlank()) sendReply(context, sender, reply)
    }

    /** 校验 + 执行，返回回执文本；返回空串表示不回复 */
    private fun handle(context: Context, sender: String, body: String): String {
        // 白名单号码免口令；其它号码必须带口令
        val trusted = RemoteSettings.isWhitelisted(context, sender)
        var text = body

        if (!trusted) {
            val password = RemoteSettings.password(context)
            if (password.isBlank()) {
                return "未设置控制口令，远程指令被拒绝。请在本机「智能定时器 → 远程控制」里设置口令。"
            }
            val tokens = text.removePrefix("定时器").trimStart()
                .split('#', ' ', '\t', '，')
                .map { it.trim() }
                .filter { it.isNotBlank() }
            if (tokens.isEmpty() || tokens[0] != password) {
                Log.w(TAG, "sms command rejected: wrong password from=$sender")
                return "口令不对，指令被拒绝。格式：定时器 口令 指令，例如「定时器 abc123 状态」"
            }
            // 去掉口令，交给解析器
            text = body.replaceFirst(
                Regex("^定时器[#\\s，]+" + Regex.escape(password) + "[#\\s，]+", RegexOption.IGNORE_CASE),
                "定时器 "
            )
        }

        return try {
            val command = RemoteCommandParser.parseBody(text.removePrefix("定时器"))
            RemoteCommandExecutor.execute(context, command)
        } catch (e: RemoteCommandParser.ParseException) {
            e.message ?: "指令格式不对"
        }
    }

    private fun sendReply(context: Context, address: String, text: String) {
        try {
            val sm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(SmsManager::class.java)
            } else {
                @Suppress("DEPRECATION")
                SmsManager.getDefault()
            } ?: return
            // 长回执自动分段
            val parts = sm.divideMessage(text)
            if (parts.size == 1) {
                sm.sendTextMessage(address, null, text, null, null)
            } else {
                sm.sendMultipartTextMessage(address, null, parts, null, null)
            }
        } catch (t: Throwable) {
            // 没有 SEND_SMS 权限或发送失败都不能崩，只记日志
            Log.e(TAG, "send reply failed", t)
        }
    }

    companion object {
        private const val TAG = "SmartTimer"
        /** 供主界面申请运行时权限用 */
        val REQUIRED_PERMISSIONS =
            arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.SEND_SMS)
    }
}
