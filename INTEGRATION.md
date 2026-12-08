# exacttimer —— 精准定时 + 自动前置钉钉 接入说明

> **目标版本：智能定时器 v1.8.4** ｜ 模块版本 1.8.4 ｜ 包名 `com.smarttimer.exact`

一个独立的 Android Library 模块，与你现有 App 的包名、主题、资源完全不冲突。
接进去后调用 3 行代码即可获得：**毫秒级准点触发 → 锁屏亮屏全屏提醒 → 自动把钉钉拉到最前**。

---

## 0. v1.8.4 需求对照

| 需求 | 落地位置 | 说明 |
|---|---|---|
| 增加精准定时权限 | `ExactAlarmScheduler` + `TimerPermissions` | `SCHEDULE_EXACT_ALARM` 已声明，用 `setAlarmClock` 排期；无权限时降级并引导，不静默失败 |
| 到点准点触发 | `AlarmManager.setAlarmClock` | 闹钟通道，免 Doze / 免厂商省电降级 |
| 锁屏也能提醒 | `AlarmNotifier` + `AlarmRingActivity` | 全屏通知，Android 14 单独授权检测 |
| 唤醒钉钉在最前端 | `DingTalkLauncher` | 在全屏页前台时 `startActivity`，把钉钉任务整体提到前台 |
| 权限可视化 | `PermissionGuideActivity` | 7 项自检，一键跳系统页，返回自动刷新 |
| 重启不丢定时 | `BootReceiver` | 开机 / 应用升级后重挂 |

**应用内更新说明（可直接给运营/商店）**：`TimerVersion.releaseNote`

---

## 1. 三步接入

**① 把 `exacttimer/` 目录拷到你工程的根目录（和 `app/` 同级）**

**② `settings.gradle(.kts)` 里注册模块**

```kotlin
include(":app", ":exacttimer")
```

**③ `app/build.gradle(.kts)` 里加依赖**

```kotlin
dependencies {
    implementation(project(":exacttimer"))
}
```

Manifest **不用手改**：权限、Activity、Receiver 全部由模块 Manifest 合并进来（含 Android 11+ 的钉钉包可见性声明）。

> 如果你的工程还是 Groovy DSL，把 `exacttimer/build.gradle.kts` 换成 `build.gradle`：
>
> ```groovy
> plugins {
>     id 'com.android.library'
>     id 'org.jetbrains.kotlin.android'
> }
> android {
>     namespace 'com.smarttimer.exact'
>     compileSdk 34
>     defaultConfig { minSdk 24 }
>     compileOptions {
>         sourceCompatibility JavaVersion.VERSION_17
>         targetCompatibility JavaVersion.VERSION_17
>     }
>     kotlinOptions { jvmTarget = '17' }
> }
> dependencies { implementation 'androidx.core:core-ktx:1.13.1' }
> ```

> 如果 `app` 的 `targetSdk` 是 34，确认 `compileSdk >= 34`；`minSdk` 低于 24 的话把模块里的 `minSdk 24` 改成你的值即可。

---

## 2. 用法

### 2.1 排一个定时（到点自动开钉钉）

```kotlin
val spec = TimerSpec(
    id = (System.currentTimeMillis() % Int.MAX_VALUE).toInt(),  // 每条定时唯一
    label = "打开钉钉打卡",
    triggerAtMillis = targetTimeMillis,   // 绝对时间戳，比如 09:00
    launchDingTalk = true,                // 到点自动把钉钉拉最前
    autoOpenSeconds = 3                   // 全屏页倒计时 3 秒后自动拉起，0 = 立即
)
TimerStore.upsert(this, spec)

when (val r = ExactAlarmScheduler.schedule(this, spec)) {
    ExactAlarmScheduler.Result.Exact ->
        toast("已设定精准定时")
    ExactAlarmScheduler.Result.InexactFallback -> {
        toast("精确闹钟权限未开启，可能延迟几分钟")
        startActivity(Intent(this, PermissionGuideActivity::class.java))
    }
    is ExactAlarmScheduler.Result.Failed ->
        toast("设置失败：${r.reason}")
}
```

### 2.2 取消

```kotlin
ExactAlarmScheduler.cancel(this, spec.id)
TimerStore.remove(this, spec.id)
```

### 2.3 权限引导页（首次使用必进一次）

```kotlin
startActivity(Intent(this, PermissionGuideActivity::class.java))
```

页内 7 项自检：精准闹钟 / 通知 / 全屏通知 / 电池白名单 / 悬浮窗 / 自启动 / 钉钉是否安装，点一下直达对应系统页面，返回自动刷新。

### 2.4 首页角标（可选）

```kotlin
val ready = TimerPermissions.readiness(this)      // 0..5
if (ready < TimerPermissions.READINESS_TOTAL) {
    // 显示「定时可能不准，去开启权限」
}
```

---

## 3. 真我 GT Neo5（realme UI 5.0 / Android 14）必须手动开的 4 个开关

realme UI 的省电策略是三家里最激进的，只做代码不做设置，钉钉一定拉不起来。

| 开关 | 路径 | 不开的后果 |
|---|---|---|
| 精准闹钟 | 设置 → 应用 → 特殊应用权限 → 闹钟和提醒 → 你的 App | 到点延迟 1~15 分钟 |
| 通知 + 全屏通知 | 设置 → 应用 → 你的 App → 通知 → 允许通知 / 全屏通知 | 不弹窗、不亮屏 |
| 电池优化白名单 | 设置 → 电池 → 更多设置 → 睡眠待机优化（关闭）/ 应用耗电管理 → 你的 App → 允许后台活动 | 息屏 5 分钟后进程被冻 |
| 自启动 | 手机管家 → 权限隐私 → 自启动管理 → 你的 App 打开 | 重启后定时全丢 |

**钉钉这边也要放行**（关键，很多人漏这步）：
设置 → 电池 → 应用耗电管理 → 钉钉 → **允许后台活动**；并关闭「智能省电」「应用速冻」。
否则 `startActivity` 虽然返回成功，钉钉被冻住会白屏或立刻又退回后台。

---

## 4. 为什么这样能保证钉钉在最前（链路原理）

```
定时时刻
  └─ AlarmManager.setAlarmClock       ← 闹钟通道：免 Doze、免省电降级、免厂商拦截
       └─ AlarmReceiver（广播，进程被杀也能唤醒）
            └─ 高优先级通知 + fullScreenIntent
                 └─ AlarmRingActivity（锁屏也直接亮屏弹出，成为合法前台）
                      └─ startActivity(钉钉 LAUNCHER Intent)
                           ★ 只有应用自己在前台时才允许启动别的应用界面
```

三个技术要点：

1. **`setAlarmClock` 而不是 `setExact`**：只有它会被系统当成"用户明确要求的准点事件"，Doze、应用待机分组、厂商省电全都绕开。
2. **全屏通知（Full-Screen Intent）是后台弹界面的唯一合法通道**，Android 14 起要单独授权 `USE_FULL_SCREEN_INTENT`，代码里已做 `canUseFullScreenIntent()` 检测 + 设置页跳转。
3. **钉钉必须在"我们前台"时拉起**。Android 10+ 禁止后台应用启动别的应用界面；`AlarmRingActivity` 由全屏通知拉起属于前台，此刻 `startActivity` 到钉钉是合法的。若全屏通知被拒，则退化为依赖 `SYSTEM_ALERT_WINDOW`（悬浮窗）豁免——这正是引导页要你开悬浮窗的原因。

---

## 5. 排障对照表

| 现象 | 原因 | 处理 |
|---|---|---|
| 到点完全没反应 | 通知权限被关 / 进程被冻 | 引导页第 2、4 项；realme 关「智能省电」 |
| 弹窗了但晚 3~10 分钟 | 精准闹钟未授权 | 引导页第 1 项（必须开） |
| 锁屏时只响铃不亮屏 | 全屏通知未授权 | 引导页第 3 项 |
| 全屏页一闪而过，钉钉没起来 | 钉钉被冻结/后台活动被禁 | 设置-电池-应用耗电管理-钉钉-允许后台活动 |
| 提示"未检测到钉钉" | 包可见性被裁 / 钉钉真没装 | 模块 Manifest 已声明 `<queries>`；确认包名 `com.alibaba.android.rimet` |
| 重启后定时消失 | 自启动被禁 | 手机管家-自启动管理打开 |

### 命令行验证（连着手机时）

```bash
# 1) 看闹钟是否真的挂上（应能看到你的包名 + alarm clock 类型）
adb shell dumpsys alarm | grep -A 3 com.smarttimer.exact

# 2) 验证钉钉本身能否被拉起
adb shell monkey -p com.alibaba.android.rimet -c android.intent.category.LAUNCHER 1
```

不想等真实时间点，用自带的测试工具（放在调试入口调用即可）：

```kotlin
TimerTester.scheduleIn(this, seconds = 5)   // 5 秒后完整走一遍：亮屏 → 全屏 → 拉钉钉
TimerTester.fireNow(this)                   // 只测「全屏 + 拉钉钉」这一段
Log.d("timer", TimerTester.pendingSummary(this))
```

> 一次性说明：`AlarmReceiver` 触发后会从 `TimerStore` 移除该条任务（一次性定时器语义）。
> 如果你原来是「每天 9:00」这类重复定时，在排期成功后自行再排下一次即可（`TimerStore.upsert` 用同一个 id）。

---

## 6. 两个政策提醒

1. **`USE_EXACT_ALARM`**：如果你的 App 主功能就是闹钟/计时器，把模块 Manifest 里那条注释打开，安装即授予、用户零操作，比 `SCHEDULE_EXACT_ALARM` 体验好得多。但如果要上 Google Play，该权限只允许闹钟/日历类应用使用，审核会看主功能。
2. **`QUERY_ALL_PACKAGES` 不需要**。这里只声明了钉钉单个包名，属于合规的最小可见性声明，别为了省事改成全量查询。

---

## 文件清单

```
exacttimer/
├─ build.gradle.kts                     模块构建脚本（compileSdk 34 / minSdk 24）
├─ consumer-rules.pro                    混淆保留
└─ src/main/
   ├─ AndroidManifest.xml                权限 + 组件（自动合并）
   ├─ res/drawable/ic_timer.xml          通知小图标
   └─ java/com/smarttimer/exact/
      ├─ TimerSpec.kt                    定时任务数据模型
      ├─ TimerStore.kt                   轻量持久化（SharedPreferences+JSON）
      ├─ ExactAlarmScheduler.kt          精准闹钟排期/取消（setAlarmClock）
      ├─ AlarmReceiver.kt                到点入口
      ├─ AlarmNotifier.kt                全屏通知通道
      ├─ AlarmRingActivity.kt            全屏页 + 倒计时 + 拉起钉钉
      ├─ DingTalkLauncher.kt             钉钉拉起/安装检测/商店兜底
      ├─ TimerPermissions.kt             7 项权限探测 + 系统页跳转
      ├─ PermissionGuideActivity.kt      权限自检页
      ├─ TimerVersion.kt                 版本号 + 更新说明文案（发版只改这里）
      ├─ TimerTester.kt                  真机自测（N 秒后触发 / 立即触发）
      └─ BootReceiver.kt                 重启/升级后重挂定时
```

---

## 版本管理约定

- 版本号单点维护在 `TimerVersion.kt`：`APP_VERSION`（App 版本）、`MODULE_VERSION`（本模块版本）。
- 权限自检页副标题自动带出 `智能定时器 v1.8.4 · 定时模块 1.8.4`，发版后无需再改 UI 文案。
- 应用内更新弹窗直接读 `TimerVersion.releaseNote`，与商店文案同源。

## 更新日志

**v1.8.4**
- 新增精准定时权限适配（`SCHEDULE_EXACT_ALARM` + `setAlarmClock`），到点误差秒级
- 新增全屏通知唤醒，锁屏状态下直接亮屏弹出提醒
- 新增定时到点自动将钉钉唤起到最前台（`com.alibaba.android.rimet`）
- 新增定时权限自检页（7 项，一键跳转 + 回来自动刷新）
- 新增开机 / 应用升级后自动重挂未触发的定时
- 新增 `TimerTester` 真机自测入口
