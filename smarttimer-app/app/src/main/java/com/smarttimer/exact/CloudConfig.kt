package com.smarttimer.exact

/**
 * 云端指令通道的接入配置。
 *
 * v1.9.3 起从 WorkBuddy 云迁到 Supabase（永久免费层）：
 *  - 同为 PostgREST 数据面，表结构与查询语法完全复用；
 *  - publishable key（sb_publishable_...）只标识项目、承担 anon 角色，
 *    配合表的 RLS 策略放行；真正的门禁仍是手机端口令校验（RemoteSettings.PASSWORD）。
 */
object CloudConfig {

    /** Supabase 项目 URL（Dashboard → Project Settings → General → Project URL） */
    const val ENDPOINT = "https://jhhbvgtpwkawklucyyiv.supabase.co"

    /** Publishable key（可公开，非 secret key） */
    const val PUBLISHABLE_KEY = "sb_publishable_MIMO5C44FF_YdXGCeSd_VQ_FRr7cKXN"

    /** 本机在指令队列里的设备标识；多台手机可各占一个 device */
    const val DEVICE = "main"

    /** Supabase PostgREST 数据面路径 */
    const val DB_BASE = "$ENDPOINT/rest/v1"

    /**
     * 兜底轮询间隔（毫秒）。实时通道在线时指令由 WebSocket 立刻触发，
     * 这里只在连接断开 / 进程被系统清理 / 控制端没发通知时补漏。
     * 从 v1.9.8 前的 5 分钟缩短到 1 分钟。
     */
    const val POLL_INTERVAL_MS = 60_000L

    /** Supabase Realtime WebSocket（Phoenix 协议），手机端订阅本机设备码的通知频道 */
    const val REALTIME_WS_URL =
        "wss://jhhbvgtpwkawklucyyiv.supabase.co/realtime/v1/websocket" +
            "?apikey=$PUBLISHABLE_KEY&vsn=1.0.0"

    /** 控制端下发指令后调用的广播端点（REST，控制端不需要 WebSocket 客户端） */
    const val BROADCAST_URL = "$ENDPOINT/realtime/v1/api/broadcast"

    /** 通知频道前缀；完整 topic = 前缀 + 设备码，只有被控手机自己订阅 */
    const val NOTIFY_TOPIC_PREFIX = "st-notify-"
}
