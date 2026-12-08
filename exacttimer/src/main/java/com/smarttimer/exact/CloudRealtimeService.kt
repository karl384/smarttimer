package com.smarttimer.exact

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 远程指令「立即执行」通道（v1.9.8）。
 *
 * 之前靠 AlarmManager 每 5 分钟轮询一次，Doze 下实测能拖到 11 分钟。现在改成：
 *  - 控制端 POST 指令成功后，再向 Supabase Realtime 的 REST 广播端点发一条通知；
 *  - 本机这个前台服务常驻 WebSocket 订阅 `st-notify-<设备码>` 频道，
 *    收到通知立刻执行 [CloudCommandPoller.pollOnce]（通常 1 秒内完成）；
 *  - WebSocket 断开会自动重连，连接刚建立时也补跑一次，防止断线期间的漏单；
 *  - AlarmManager 轮询缩短到 1 分钟，仅作兜底，实时通道不通时仍能收到指令。
 *
 * 广播只是「提醒去拉一次」，真正的指令仍要过手机端口令校验，任何人伪造广播
 * 都执行不了操作，最多让手机多查一次队列。
 */
class CloudRealtimeService : Service() {

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var httpClient: OkHttpClient? = null
    private var socket: WebSocket? = null
    private var connectedDevice: String? = null
    private var backoffMs = 1_000L
    private var heartbeatRef = 0
    private var stopped = false
    private var reconnectTask: Runnable? = null

    private val heartbeatTask = object : Runnable {
        override fun run() {
            if (stopped) return
            sendHeartbeat()
            mainHandler.postDelayed(this, HEARTBEAT_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val note = buildNotification("正在连接实时通道…")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(NOTIFICATION_ID, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION_ID, note)
            }
        } catch (t: Throwable) {
            // Android 12+ 后台启动前台服务可能被系统拒绝：服务退出，仍有 1 分钟轮询兜底
            Log.w(TAG, "startForeground failed: ${t.message}")
            stopped = true
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (stopped || !RemoteSettings.isCloudEnabled(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val device = RemoteSettings.deviceId(this)
        // 设备码改了要换订阅频道；否则复用已有连接，避免每次进 App 都重连
        if (socket == null || connectedDevice != device) {
            closeSocket()
            connectedDevice = device
            connect(device)
        }
        pollAsync()   // 进 App / 服务被拉起时先补一次漏
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopped = true
        closeSocket()
        runCatching { httpClient?.dispatcher?.executorService?.shutdown() }
        httpClient = null
        super.onDestroy()
    }

    // ---------------- WebSocket ----------------

    private fun connect(device: String) {
        if (stopped) return
        val topic = CloudConfig.NOTIFY_TOPIC_PREFIX + device
        val http = OkHttpClient.Builder()
            // WebSocket 是长连接，读超时必须为 0；ping 帧由 OkHttp 每 25 秒自动发
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .connectTimeout(10, TimeUnit.SECONDS)
            .pingInterval(25, TimeUnit.SECONDS)
            .build()
        httpClient = http
        val req = Request.Builder().url(CloudConfig.REALTIME_WS_URL).build()

        socket = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                backoffMs = 1_000L
                updateNotification("实时在线 · 远程指令立即执行")
                val join = JSONObject().apply {
                    put("topic", "realtime:$topic")
                    put("event", "phx_join")
                    put("payload", JSONObject().apply {
                        put("config", JSONObject().apply {
                            put("broadcast", JSONObject().put("self", false))
                            put("presence", JSONObject().put("key", ""))
                            put("private", false)
                        })
                    })
                    put("ref", "1")
                    put("join_ref", "1")
                }
                runCatching { webSocket.send(join.toString()) }
                mainHandler.removeCallbacks(heartbeatTask)
                mainHandler.postDelayed(heartbeatTask, HEARTBEAT_MS)
                Log.i(TAG, "realtime joined $topic")
                pollAsync()   // 刚连上，补跑断线期间可能漏掉的指令
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching {
                    val msg = JSONObject(text)
                    val payload = msg.optJSONObject("payload")
                    if (msg.optString("event") == "broadcast" &&
                        payload?.optString("event") == "new-command"
                    ) {
                        Log.i(TAG, "realtime: new command -> poll now")
                        pollAsync()
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                scheduleReconnect("failure: ${t.message}")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                scheduleReconnect("closed: $reason")
            }
        })
    }

    /** Phoenix 应用层心跳，服务端约 60 秒无心跳会踢连接 */
    private fun sendHeartbeat() {
        val ws = socket ?: return
        heartbeatRef += 1
        val hb = JSONObject().apply {
            put("topic", "phoenix")
            put("event", "heartbeat")
            put("payload", JSONObject())
            put("ref", heartbeatRef.toString())
        }
        runCatching { ws.send(hb.toString()) }
    }

    private fun scheduleReconnect(reason: String) {
        if (stopped) return
        Log.w(TAG, "realtime $reason, reconnect in ${backoffMs}ms")
        closeSocket()
        updateNotification("连接断开 · 自动重连中（1 分钟轮询兜底）")
        val delay = backoffMs
        backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
        val task = Runnable { connect(RemoteSettings.deviceId(this@CloudRealtimeService)) }
        reconnectTask = task
        mainHandler.postDelayed(task, delay)
    }

    private fun closeSocket() {
        mainHandler.removeCallbacks(heartbeatTask)
        reconnectTask?.let { mainHandler.removeCallbacks(it) }
        reconnectTask = null
        runCatching { socket?.cancel() }
        socket = null
    }

    /** 网络请求必须在子线程；pollOnce 自带同步锁，实时回调与兜底闹钟并发也安全 */
    private fun pollAsync() {
        Thread {
            try {
                CloudCommandPoller.pollOnce(applicationContext)
            } catch (t: Throwable) {
                Log.w(TAG, "realtime poll failed: ${t.message}")
            }
        }.start()
    }

    // ---------------- 通知 ----------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID, "远程控制实时通道", NotificationManager.IMPORTANCE_LOW
            ).apply { description = "保持远程指令即时接收" }
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("智能定时器 · 远程控制")
            .setContentText(text)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()

    private fun updateNotification(text: String) {
        runCatching {
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification(text))
        }
    }

    companion object {
        private const val TAG = "SmartTimer"
        private const val CHANNEL_ID = "cloud_realtime"
        private const val NOTIFICATION_ID = 20260808
        private const val HEARTBEAT_MS = 25_000L

        /** 云端控制开关打开 / App 回到前台 / 开机后调用 */
        fun start(context: Context) {
            if (!RemoteSettings.isCloudEnabled(context)) return
            val i = Intent(context, CloudRealtimeService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(i)
                } else {
                    context.startService(i)
                }
            } catch (t: Throwable) {
                // Android 12+ 后台启动前台服务可能被限制；此时仍有 1 分钟轮询兜底
                Log.w(TAG, "start realtime service failed: ${t.message}")
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, CloudRealtimeService::class.java)) }
        }
    }
}
