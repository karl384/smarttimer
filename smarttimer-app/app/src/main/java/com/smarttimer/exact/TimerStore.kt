package com.smarttimer.exact

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 极轻量的定时任务存储（SharedPreferences + JSON），不引 Room、不碰你的数据库。
 * 进程被杀后到点广播仍能按 id 找回任务信息。
 */
object TimerStore {

    private const val PREF = "smart_timer_store"
    private const val KEY = "timers"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun all(context: Context): List<TimerSpec> {
        val raw = prefs(context).getString(KEY, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { TimerSpec.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
    }

    fun find(context: Context, id: Int): TimerSpec? = all(context).firstOrNull { it.id == id }

    fun upsert(context: Context, spec: TimerSpec) {
        val list = all(context).filterNot { it.id == spec.id } + spec
        save(context, list)
    }

    fun remove(context: Context, id: Int) {
        save(context, all(context).filterNot { it.id == id })
    }

    /** 开机后重新挂载全部未过期的任务 */
    fun pending(context: Context, now: Long = System.currentTimeMillis()): List<TimerSpec> =
        all(context).filter { it.triggerAtMillis > now }

    fun clearExpired(context: Context, now: Long = System.currentTimeMillis()) {
        save(context, all(context).filter { it.triggerAtMillis > now })
    }

    private fun save(context: Context, list: List<TimerSpec>) {
        val arr = JSONArray()
        list.forEach { arr.put(it.toJson()) }
        prefs(context).edit().putString(KEY, arr.toString()).apply()
    }

    internal fun dump(context: Context): String =
        all(context).joinToString("\n") { it.toJson().toString() }
}
