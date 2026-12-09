package com.smarttimer.exact

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import org.json.JSONObject

/**
 * 云端指令执行：
 *  1. 拉取 st_commands 里 status=pending 的指令；
 *  2. 逐条校验口令（云端来源一律要求口令）→ 执行 → 回写结果；
 *  3. 把本机定时列表 upsert 到 st_state，供控制台页面展示。
 *
 * v1.9.8 起主触发方式是 CloudRealtimeService 的 WebSocket 广播（指令一发出就执行），
 * 这里的 AlarmManager 轮询只作断线 / 后台被清理时的兜底，间隔 1 分钟。
 * pollOnce 加 @Synchronized：实时回调和兜底闹钟可能同时到达，避免同一条指令被跑两次。
 */
object CloudCommandPoller {

    private const val TAG = "SmartTimer"
    const val ACTION_POLL = "com.smarttimer.exact.ACTION_CLOUD_POLL"

    /** 供 CloudPollReceiver / CloudRealtimeService 调；必须在子线程调用（内部走网络） */
    @Synchronized
    fun pollOnce(context: Context) {
        if (!RemoteSettings.isCloudEnabled(context)) return
        val password = RemoteSettings.password(context)
        val summary = try {
            val commands = CloudApi.fetchPendingCommands(context)
            var executed = 0
            for (i in 0 until commands.length()) {
                val row = commands.optJSONObject(i) ?: continue
                val id = row.optLong("id", -1L)
                val text = row.optString("cmd_text", "")
                if (id < 0 || text.isBlank()) continue

                // v1.9.11 安全加固：不再读明文口令，改用 HMAC 签名校验。
                // 云端只存签名/时间戳/nonce，口令留在两端本地，数据库泄露也拿不到口令。
                val device = RemoteSettings.deviceId(context)
                val ts = row.optLong("ts", 0L)
                val nonce = row.optString("nonce", "")
                val sig = row.optString("sig", "")
                val verified = CommandAuth.verify(context, password, device, text, ts, nonce, sig)
                val result = when (verified) {
                    is CommandAuth.VerifyResult.Rejected -> verified.reason
                    is CommandAuth.VerifyResult.Ok -> try {
                        val cmd = RemoteCommandParser.parseBody(text.removePrefix("定时器"))
                        RemoteCommandExecutor.execute(context, cmd)
                    } catch (e: RemoteCommandParser.ParseException) {
                        e.message ?: "指令格式不对"
                    }
                }
                CloudApi.finishCommand(id, ok = verified is CommandAuth.VerifyResult.Ok, result = result)
                Log.i(TAG, "cloud command #$id executed: ${result.take(80)}")
                executed += 1
            }
            // 不管有没有新指令，都顺手把最新状态推上去（控制台看的是这个）
            CloudApi.upsertState(context, CloudApi.buildStatePayload(context))
            "ok, executed=$executed"
        } catch (t: Throwable) {
            Log.w(TAG, "cloud poll failed: ${t.message}")
            "failed: ${t.message ?: t.javaClass.simpleName}"
        }
        RemoteSettings.markPolled(context, System.currentTimeMillis(), summary)
    }

    // ---------------- 轮询调度 ----------------

    fun scheduleNext(context: Context) {
        if (!RemoteSettings.isCloudEnabled(context)) return
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = pollPendingIntent(context)
        val at = System.currentTimeMillis() + CloudConfig.POLL_INTERVAL_MS
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            am.setExact(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    fun cancel(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        am.cancel(pollPendingIntent(context))
    }

    /** 开关切换 / 开机后调用：按需恢复轮询 */
    fun reschedule(context: Context) {
        if (RemoteSettings.isCloudEnabled(context)) scheduleNext(context) else cancel(context)
    }

    private fun pollPendingIntent(context: Context): PendingIntent {
        val i = Intent(context, CloudPollReceiver::class.java).setAction(ACTION_POLL)
        return PendingIntent.getBroadcast(
            context, 1001, i,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

/** 轮询闹钟的入口；网络必须在子线程，用 goAsync 撑住广播生命周期 */
class CloudPollReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != CloudCommandPoller.ACTION_POLL) return
        val result = goAsync()
        val appContext = context.applicationContext
        Thread {
            try {
                CloudCommandPoller.pollOnce(appContext)
            } finally {
                CloudCommandPoller.scheduleNext(appContext)
                result.finish()
            }
        }.start()
    }
}
