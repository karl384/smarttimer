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

    /** 云端轮询间隔（毫秒）。Doze 下系统可能把它拉长到约 9 分钟 */
    const val POLL_INTERVAL_MS = 5 * 60_000L
}
