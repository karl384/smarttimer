# 智能定时器 v1.8.9 —— APK 构建说明（v1.8.9：每条定时独立开关）

## 已产出的 APK

`D:/2026-11-14-10-50-55/智能定时器_v1.8.9.apk`（约 1.6 MB）

> v1.8.4 ~ v1.8.8 的 APK 仍在同一目录，可作对比。v1.8.9 新增每条定时的启用/停用开关。

| 项 | 值 |
|---|---|
| 包名 | `com.smarttimer.exact` |
| versionName / Code | 1.8.9 / 189 |
| minSdk / targetSdk | 24（Android 7.0）/ 34（Android 14） |
| 签名 | 自建密钥库 `smarttimer-app/keystore/smarttimer.jks`，V2 签名，已通过 `apksigner verify` |
| 启动入口 | `com.smarttimer.exact.MainActivity` |

## App 内有什么

- 主页：时钟 + 权限就绪度（x/5）+ 定时列表 + 新建定时（名称 + 时间选择 + 是否自动开钉钉）
- `5 秒后测试` 按钮：验证整条链路（亮屏 → 全屏 → 拉钉钉）
- 权限设置页：7 项自检一键跳转
- 到点链路：`setAlarmClock` → 全屏通知 → `AlarmRingActivity` → `startActivity` 钉钉

## 安装

手机连电脑后执行：

```bash
adb install -r D:/2026-11-14-10-50-55/智能定时器_v1.8.5.apk
```

或者直接把 APK 传到手机（微信文件传输/网盘）点开安装。安装后先打开 App 点「权限设置」把 7 项开满，再用「5 秒后测试」验证。

> 注意：签名密钥是本地新建的，与任何已有安装不同包签名。若之前装过同包名的旧版，需先卸载再装。

## 如何重新构建

工具链（已就位，无需再下载）：

- JDK 17：`D:/android-toolchain/jdk-17.0.21+9`
- Gradle 8.7：`D:/android-toolchain/gradle-8.7`
- Android SDK：`D:/android-toolchain/sdk`（platform-34 + build-tools 34.0.0）

```bash
export JAVA_HOME="D:\\android-toolchain\\jdk-17.0.21+9"
cd D:/2026-11-14-10-50-55/smarttimer-app
D:/android-toolchain/gradle-8.7/bin/gradle assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

工程源码：`D:/2026-11-14-10-50-55/smarttimer-app/`（`app/src/main/java/com/smarttimer/exact/` 里即 exacttimer 模块全部代码 + MainActivity）。

签名口令：store/key 均为 `smarttimer184`，alias `smarttimer`。正式发布前建议换成你自己的密钥库。

## v1.8.5 修复了什么（拉起钉钉失败）

三个真实原因，均已在代码里处理：

1. **自己撤得太早**：旧版 `startActivity` 成功后立刻 `finishAndRemoveTask()`，比钉钉上前的动画更早，
   系统回落到桌面/锁屏，看起来就是「没拉起」。现在由 `onPause` / `hasWindowFocus()` 判定确实离开前台后，
   再延时 600ms 退出。
2. **锁屏挡住**：钉钉没有 `showWhenLocked`，锁着屏拉起只会停在锁屏后面。现在锁屏时暂停倒计时，
   `requestDismissKeyguard` + 解锁监听，解锁瞬间再拉起。
3. **realme 私有开关**：`后台弹出界面` 关闭时 `startActivity` 不抛异常也不生效。现在拉起后 900ms 自检焦点，
   没变化就用显式组件重试一次，仍失败则明确提示去开哪个开关。

排查入口：主页「测试拉起钉钉」会弹出每一步的真实结果（用了哪个策略、目标组件、异常信息）。
主界面能拉起、到点拉不起 → 时序问题；两处都拉不起 → 系统权限问题。

## 真机验证结论（真我 GT Neo5 / realme UI 5.0，2026-11-14）

「到点拉不起钉钉」在这台手机上有两层原因，都已定位并验证：

1. **代码层（已修）**：旧版拉起钉钉后立刻 `finishAndRemoveTask()`，自己撤得比钉钉上前更快，
   系统回落到原界面。v1.8.5 改为确认离开前台后延时退出，并加了重试。
2. **系统层（关键！）**：realme UI 把全屏通知**静默降级**为普通通知（即使「发送全屏通知」开关是开的），
   到点不会自动弹界面。真正的钥匙是隐藏较深的
   **「设置 → 应用 → 应用管理 → 智能定时器 → 权限管理 → 特殊应用权限 → 后台弹出界面」**。
   打开它之后，到点会直接把提醒页顶出来，随即拉起钉钉。

修复后的真机日志（完整链路，息屏触发）：

```
14:28:12 alarm fired: id=..., label=定时提醒          ← 闹钟准点触发
14:28:12 background ring start: true                 ← 后台拉起到点页面
14:28:15 DingTalk launch ok via launcher-intent      ← 3 秒倒计时结束自动拉钉钉
topResumedActivity = com.alibaba.android.rimet/.biz.LaunchHomeActivity   ← 钉钉在最前
```

## adb 排查入口（无需等待真实时间点）

```bash
# 直接触发到点页面（验证 拉起钉钉 这一段）
adb shell am start -n com.smarttimer.exact/.MainActivity --ez dev_ring true

# 3 秒后走完整真实链路（setAlarmClock → 通知 → 到点页面 → 钉钉）
adb shell am start -S -n com.smarttimer.exact/.MainActivity --ez dev_alarm true
```

注意：手机设置了锁屏密码时，到点页面会在解锁后才拉钉钉（系统限制，App 已自动等待解锁）。

## v1.8.6 新增：重复定时（每天 / 工作日 / 周末 / 自定义星期）

- 数据层：新增 `RepeatRule.kt`（模式 + 每天时刻 + 星期位掩码 bit0=周日…bit6=周六），
  `TimerSpec` 挂上 `repeat` 字段，旧数据自动落到「仅一次」，升级不丢已有定时。
- 到点重排：`AlarmReceiver` 触发后对重复任务算出下一次并重新 `setAlarmClock`；
  一次性任务照旧删除。手机重启后 `BootReceiver` 对重复任务跳过错过的那次、
  重排下一次（不会因为重启一次就永久消失）。
- 界面：新建定时一屏完成——名称 / 重复（仅一次、每天、工作日、周末、点星期即自定义多选）/
  时间 / 预览「下次触发：… 日期 星期 时间」；列表显示重复规则与下次时间；删除有二次确认。

### 顺手修掉的一个老 bug（重要）

旧版闹钟 `PendingIntent` 里没写任务信息，`AlarmReceiver` 一直拿的是兜底任务
（日志里 label 恒为「定时提醒」就是症状）。v1.8.6 把完整任务写进闹钟 Intent，
`AlarmReceiver` 按 Intent → Store → 兜底 三级取值。真机已验证：

```
14:51:00 alarm fired: id=47978, label=每天测试      ← 任务信息正确
14:51:00 rescheduled: id=47978 at=明天14:51  Exact  ← 自动排下一次
14:51:02 DingTalk launch ok                        ← 钉钉照常前置
dumpsys alarm 里挂着明天同时刻的下一条闹钟
```

### adb 自测入口（新增）

```bash
adb shell am start -n com.smarttimer.exact/.MainActivity --ez dev_daily true
# 建「每天」定时，时间 = 1 分钟后，验证到点重排
```

## v1.8.7 新增：触发精度（随机偏移）+ 拉起任意应用

### 触发精度

新建定时的「触发精度」可选：**准时 / 提前 1~2 分钟 / 延后 1~2 分钟**。

- 提前/延后在 60~120 秒区间内**随机取整秒**，每次排期重新掷一次，
  重复定时每天不在同一秒（更像真人操作，也不易被识别为脚本）。
- 数据层新增 `JitterRule`；`TimerSpec` 区分「基准时刻 baseAtMillis」
  （界面上显示的设定时间）与「实际触发时刻 triggerAtMillis」（交给 AlarmManager）。
- 到点页会显示「设定 09:00:00 · 提前 1 分 23 秒」，不会让人疑惑为什么不是整点。
- 重排 / 重启恢复时：提前触发导致时刻落在过去 → 自动退回准时或顺延下一次。
- 已知边界：定时设得离现在太近（不足提前量）时，保存会提示把时间往后调。

### 拉起任意应用

- 新增 `AppLauncher`：通用「把任意应用拉到最前」，钉钉逻辑全部泛化
  （launcher-intent → 包内所有 LAUNCHER 活动 → MAIN/LAUNCHER → 钉钉经验组件兜底）。
  `DingTalkLauncher` 保留为薄封装，权限自检页等旧调用不受影响。
- 新建定时「到点打开」一栏：勾选「自动打开」+ 当前应用 + 「更换」，
  点击列出本机所有带桌面图标的应用（需 QUERY_ALL_PACKAGES，已加进 Manifest）。
- 列表、通知、到点页文案全部跟随所选应用显示（如「正在唤醒微信…」）。
- 主界面「测试拉起应用」：先选应用再拉起，弹窗逐步显示真实结果。

### 真机验证（真我 GT Neo5，2026-11-14）

```
15:07:40 创建：每天 15:08 · 延后 1~2 分 · 目标=设置(com.android.settings)
dumpsys alarm: origWhen = 15:09:51        ← base 15:08:00 + 随机延后 111 秒
15:09:51 alarm fired: id=..., label=每天测试
15:09:51 rescheduled: base=明天15:08 at=明天15:09:10 shift=70s   ← 下一次重新随机
15:09:53 app launch ok via launcher-intent -> com.android.settings/.Settings
```

### adb 自测入口（v1.8.7 扩展）

```bash
# 每天 + 延后 1~2 分钟 + 拉起「设置」
adb shell am start -n com.smarttimer.exact/.MainActivity --ez dev_daily true \
  --ei dev_jitter 2 --es dev_pkg com.android.settings
# dev_jitter: 1=提前 1~2 分，2=延后 1~2 分，缺省=准时
```

## v1.8.8 自动打卡 —— 状态：开发暂停（2026-11-14 17:13）

### 已完成并验证
- 界面：新建定时多出「到点自动打卡」区（开关 + 无障碍状态提示 + 进入方式/关键词设置），仅钉钉目标生效；列表显示「· 自动打卡」。
- 服务：`PunchService`（无障碍）+ `PunchRunner` 状态机 + `PunchRule` 配置；结果走通知（`smart_timer_punch` 通道）。
- 已跑通的链路（真机日志）：arm → 拉起钉钉 → 点击 → 结果通知；「测试自动打卡」为试运行（找到按钮即报告、不点击，防止测试时真打上卡）。

### 卡住的地方（恢复开发从这里继续）
- 钉钉首页/工作台是无障碍视角的「黑盒」：整棵树只暴露 ~29 个节点（还常是抽屉/个人页内容），「工作台」「考勤打卡」宫格拿不到，
  文本驱动的导航不稳定。已确认过的可行路径：17:01 那次从冷启动首页点到了「打卡」入口并打开了考勤页（ariver 容器）。
- 改进方向（按优先级）：
  1. 拿 corpId / 打卡小程序 agentId，用 `dingtalk://` 深链直达考勤页（最稳，绕过导航）；
  2. 图像模板匹配点击（MediaProjection 截屏 + 找「打卡」按钮图案）；
  3. 保持现在文本方案，但把扫描窗口加大并在失败时重启钉钉再试。
- ⚠️ 重要风险：该公司的钉钉考勤带防作弊监测（手机上「安全违规记录」里有「非考勤常用手机打卡」判违规的先例），
  自动点击打卡可能被判违规。恢复开发前先想清楚这点；默认只做「提醒 + 拉到考勤页」是最安全的形态。
- 测试副作用备忘：`adb shell am start -S`（强停）会把无障碍服务标成 crashed 并停止重绑；重装 APK 会重置无障碍授权；
  ColorOS 还会撤销 adb 直接写入的授权，必须走设置界面开。测试请用 `am start -n ... --activity-clear-task --ez dev_punch true`。

## v1.8.9 新增：每条定时独立启用 / 停用开关（2026-11-19）

### 功能行为

- 定时列表每行右侧新增 Switch 开关，「删除」按钮左边。
- **停用**：立刻取消该 id 的闹钟（含 showIntent），配置原样保留在 Store；
  列表标题/副标题变灰，副标题以「已停用 · 」开头且不再显示「下次」。
- **启用**：以当前时间为锚按重复规则重算下一次（重复任务重新掷随机偏移；
  一次性任务若已过期则提示「时间已过，无法启用，请删除后重新新建」并回弹开关），
  upsert 后重新走 `ExactAlarmScheduler.schedule`（精确 / 降级不精确 / 失败三种结果都有提示）。
- 列表汇总变为「共 N 条 · 停用 M 条」（有停用时）；列表仍按 triggerAtMillis 排序，停用任务沉底与否取决于其旧时刻。
- 停用状态随 spec 持久化（JSON `enabled` 字段，默认 true 旧数据兼容），
  重启、覆盖安装（`MY_PACKAGE_REPLACED`）后 BootReceiver 跳过停用任务，保持停用。

### 代码改动点

| 文件 | 改动 |
|---|---|
| `TimerSpec.kt` | 新增 `enabled: Boolean = true`；JSON key `enabled`（fromJson 默认 true）；Intent extra `EXTRA_ENABLED`（默认 true），writeTo/from 全链路携带 |
| `MainActivity.kt` | `timerRow` 加 Switch + 停用置灰；新增 `toggleTimer(spec, enable)`；`timerSubtitle` 停用前缀；summary 统计停用条数 |
| `AlarmReceiver.kt` | 兜底：`!spec.enabled` 时记日志直接 return（防取消竞态导致停用任务响铃） |
| `BootReceiver.kt` | 重启重挂时跳过停用任务 |
| `TimerVersion.kt` | 1.8.9 / 189，releaseNote 已更新 |
| `exacttimer/` 镜像 | 以上 5 个文件已同步 cp |

### 验证待办（下次真机部署时）

- [ ] 开关关闭 → `dumpsys alarm` 中该 id 消失；到点不响。
- [ ] 开关打开 → 重复任务挂上下一次（含新随机偏移），一次性过期任务正确提示。
- [ ] 停用一条后重启手机 → 开关仍是关、闹钟未重挂。
- [ ] 老版本升级安装 → 原有定时全部保持启用。

## v1.8.10 新增：点击编辑定时 + 5 分钟随机窗口 + 一次性任务顺延（2026-11-19）

### 功能行为

- **点击编辑**：点定时条目本体（开关/删除除外）打开编辑对话框，与新建共用
  `timerDialog(existing)`：名称/重复/时间/触发精度/目标应用/自动打卡全部预填。
  保存沿用原 id 原地更新，先 `ExactAlarmScheduler.cancel` 旧闹钟再按新配置重排；
  编辑停用中的任务保存后保持停用（提示「保持停用，打开开关后生效」）。
- **5 分钟随机**：`JitterRule.early()/late()` 从 60~120s 改为 0~300s（5 分钟内随机取一秒）；
  新建对话框文案与预览区间同步更新。已有定时存的是旧区间值，需编辑重存才换新区间。
- **一次性任务顺延**：停用期间过了触发点再启用，`toggleTimer` 里 `withNextOccurrence`
  返回 null 时调 `postponeOnce`（baseAt 顺延一天 + 重掷偏移），不再要求删除重建。

### 代码改动点

| 文件 | 改动 |
|---|---|
| `MainActivity.kt` | `newTimerDialog` 重构为 `timerDialog(existing: TimerSpec?)`；timerRow 卡片点击进编辑；`toggleTimer` 加 `postponeOnce` 顺延；jitter 文案/预览区间更新 |
| `JitterRule.kt` | early()/late() → 0~300s；默认值 0/300 |
| `TimerVersion.kt` | 1.8.10 / 190，releaseNote 已更新 |
| `exacttimer/` 镜像 | TimerSpec/JitterRule/MainActivity/TimerVersion/AlarmReceiver/BootReceiver 已同步 |

### 验证待办

- [ ] 点条目弹出编辑框且字段预填正确；改时间保存后 dumpsys alarm 反映新时刻。
- [ ] 编辑停用中的任务 → 保存后开关仍是关。
- [ ] 提前 5 分钟内：设 18:30 触发，实际落在 18:25:00–18:30:00 之间随机。
- [ ] 一次性定时设 1 分钟后 → 停用 → 过点 → 启用 → 顺延到明天同一时刻。

## v1.9.0 新增：远程控制（短信指令 + 云端指令 + 网页控制台）（2026-11-21）

### 两条控制通道

**短信通道**：任意手机给本机发短信，`SmsCommandReceiver` 收到后解析执行并短信回执。
- 权限：RECEIVE_SMS / SEND_SMS（运行时授权，主界面「远程控制」里开启时申请）。
- 安全：白名单号码（RemoteSettings 按"纯数字 + 容忍 +86/尾号"比对）免口令；
  其它号码必须「定时器 口令 …」；口令未设置则全部拒绝。

**云端通道**：WorkBuddy 云数据库指令队列。
- 应用：wbapp_HCa7McjOnJEXd3C6C6OCEJ（endpoint https://smart-timer-remote.app.workbuddy.host，
  publishableKey 已内置 CloudConfig.kt；publishableKey 只标识应用不承担鉴权）。
- 表：`st_commands`（id/device/cmd_text/passwd/status/result/created_at/executed_at，
  status: pending→done|failed）、`st_state`（device 主键，payload JSONB 定时列表快照）。
- 访问：PostgREST 风格 `{ENDPOINT}/.cloud/database/rest/<表>`，请求头
  `x-wb-webapp-access-key: <publishableKey>`（从 SDK index.global.js 里确认的头名）。
  手机端用 HttpURLConnection 直连（无 JS SDK 可用），已用 curl 全链路验证
  select/insert/PATCH/upsert。匿名可读写（RLS 未开 + GRANT anon），真正的门是手机端口令校验。
- 轮询：`CloudCommandPoller` 用 setExactAndAllowWhileIdle 每 5 分钟一拍
  （Doze 下系统拉长约 9 分钟），`CloudPollReceiver` goAsync 子线程执行：
  取 pending → 逐条验口令 → 执行 → 回写结果 → upsert 最新定时列表到 st_state。
  开机 / 开关切换时 reschedule。

**网页控制台**：https://smart-timer-remote.app.workbuddy.host/?sharecode=UWZHIY2DCS
- 源码 `smarttimer-console/console.html`（CDN SDK Form B），口令存浏览器 localStorage。
- 功能：下发指令（含快捷按钮）、一键启用/停用某条定时、查看手机上报的定时列表、
  最近 15 条指令执行结果，15 秒自动刷新。
- 注意：直接访问 /console.html 会 403「链接不完整」，必须带 sharecode 进入。

### 指令语法（短信/云端同一套，`RemoteCommandParser` + `RemoteCommandExecutor`）

```
定时器 状态 | 帮助 | 全部启用 | 全部停用
定时器 启用|停用|删除 <名称>          （名称子串模糊匹配，多命中会回执候选列表）
定时器 时间 <名称> 08:30 / 8点半
定时器 重复 <名称> 每天|工作日|周末|仅一次|周一三五
非白名单：定时器 <口令> 启用 打卡（分隔符支持空格/#/逗号）
```
执行逻辑与界面一致：启用复用重算+顺延，编辑改规则先 cancel 旧闹钟再重排，
停用/全部停用会回执完整结果。云端通道指令无论谁发都必须带口令。

### 代码改动点

| 文件 | 说明 |
|---|---|
| `CloudConfig.kt` | endpoint / publishableKey / device / 轮询间隔 |
| `RemoteSettings.kt` | 短信开关、云端开关、白名单、口令、上次轮询时间 |
| `RemoteCommandParser.kt` | 指令语法解析（时间/重复规则识别） |
| `RemoteCommandExecutor.kt` | 指令执行 + 回执文本（与 UI 同一套数据操作） |
| `SmsCommandReceiver.kt` | 短信入口 + 白名单/口令校验 + 回执（分段发送） |
| `CloudApi.kt` | PostgREST 最小客户端（fetch pending / PATCH / upsert state） |
| `CloudCommandPoller.kt` | 轮询执行 + 调度 + `CloudPollReceiver` |
| `MainActivity.kt` | 「远程控制」状态卡 + 设置对话框（RC_SMS 权限申请） |
| `BootReceiver.kt` | 重启后恢复云端轮询 |
| Manifest | +INTERNET / RECEIVE_SMS / SEND_SMS，注册两个 receiver |
| `exacttimer/` 镜像 | 全部 .kt + Manifest 已同步 |

### 验证待办（真机）

- [ ] App 内开启远程控制 → 设置口令 + 白名单 → 用另一手机发「定时器 状态」→ 收到回执。
- [ ] 非白名单发「定时器 启用 打卡」→ 被拒；带口令后成功。
- [ ] App 内打开云端控制 → 控制台页面下发「定时器 状态」→ ≤5 分钟内 results 变已完成，状态列表出现。
- [ ] 手机锁屏/Doze 下发指令 → 最长约 9 分钟执行（setExactAndAllowWhileIdle 限制）。

## v1.9.1 重做自动打卡：坐标点击 + 截图比对（自动点击默认关闭）（2026-11-21）

### 为什么重做（真机实测结论）

钉钉考勤打卡是 H5 小程序：无障碍整棵树只有 41 个节点，中间的打卡按钮在
WebView + m0 渲染层里**完全没有节点**，只有原生底栏（打卡/统计/设置，viewId
`h5_tabbaritem_txticon`）。v1.8.8 的文本点击根本点不到按钮 —— 这是结构性限制。
但真机确认了两条稳定可用的通道：
1. 钉钉首页顶部快捷入口「打卡」是原生节点（`im_ding_kit_item_txt`），可点；
2. 无障碍截图（Android 11+，`canTakeScreenshot`，无需录屏授权）可用，
   可以「截图定位 + 坐标点击 + 前后截图像素比对验证」。

### 功能行为

- **校准**：主界面「校准打卡位置」→ 开始校准 → 自动切到钉钉（约 2s 时若还停
  在首页会自动点顶部「打卡」快捷入口）→ 4.5s 无障碍截图 → 自动跳回校准页
  （FLAG_ACTIVITY_REORDER_TO_FRONT）→ 用户在截图上点一下按钮 → 保存相对坐标
  （百分比，存 SharedPreferences + 截图缓存 filesDir/punch_calibration.png）。
  真机已完整跑通：识别到考勤页、截图、跳回、保存 50%·61%。
- **自动点击默认关闭**（用户明确要求）：`PunchRule.autoClick = false`；
  旧数据升级后一律按「不点击」，到点只把钉钉拉到考勤页。
  需要点击：编辑定时里勾选「自动点一下打卡按钮」+ 已校准。
- **运行链路**（PunchRunner v2）：确认在考勤页（底栏 h5_tabbaritem ≥2）→
  若不在「打卡」tab 先点 tab → 点校准坐标一次 → 2.2s 后再截图 →
  与点击前比对按钮附近区域（±22% 宽 ±14% 高，步长 4px，通道差 >48），
  差异 ≥2% 判「打卡已执行」，否则报「点击可能没生效（可能偏了/需定位人脸）」。
  只点一次，绝不连点；总时限 90s。
- **兜底**：无校准 → 降级为只打开考勤页并通知；导航兜底顺序 = 首页快捷入口
  「打卡」→ 工作台 → 考勤打卡。

### 代码改动点

| 文件 | 说明 |
|---|---|
| `PunchCalibration.kt` 新 | 相对坐标存储 + 校准截图缓存 |
| `PunchCalibrateActivity.kt` 新 | 校准页（自动切钉钉/截图/跳回/点选/保存） |
| `PunchService.kt` | +`capture()`（API 30+ takeScreenshot，wrapHardwareBuffer→ARGB 拷贝） |
| `punch_service.xml` | +`android:canTakeScreenshot="true"` |
| `PunchRunner.kt` | 重写：WAIT→考勤页判定→tab 归位→坐标点击→截图比对；+isOnAttendancePage/openAttendanceEntry 供校准页复用 |
| `PunchRule.kt` | +autoClick（默认 false，JSON key `click`）；OPEN_ONLY/ON 常量 |
| `TimerSpec.kt` | Intent extra `EXTRA_PUNCH_CLICK` 全链路携带 |
| `MainActivity.kt` | 编辑框勾选「自动点一下打卡按钮」+「校准打卡按钮位置 ›」；主界面校准按钮（refresh 更新状态） |
| Manifest | 注册 PunchCalibrateActivity（portrait，不导出） |
| `exacttimer/` 镜像 | 全部 .kt + Manifest + punch_service.xml 已同步 |

### 真机验证（真我 GT Neo5 / Android 16，2026-11-21）

- [x] 编译安装 v1.9.1（versionCode 192）成功
- [x] adb 恢复无障碍授权后服务连接正常（punch service connected）
- [x] 校准全链路：切钉钉 → 快捷入口进考勤页 → 截图 → 跳回 → 保存 50%·61%
- [x] 测试自动打卡（dryRun）：识别考勤页 + 报告校准位置，不点击
- [ ] 真实点击验证：勾选自动点击后等一次到点（上班已打过，下一班 13:17/19:02）
- [ ] ColorOS 是否会撤销 adb 写入的无障碍授权（旧经验：会；请到设置里手动开一次）

## v1.9.2 自动点击推广到任意应用 / 网页（2026-11-21）

### 功能行为

- 「到点自动点击」不再限于钉钉：任何应用、浏览器网页都可以
  「指定时间 → 拉起应用 → 等页面渲染 → 按校准位置点一下 → 截图比对结果」。
- 校准**按应用分套保存**（`cal_<pkg>_*`），每个应用各自的按钮位置与截图缓存互不干扰；
  v1.9.1 的钉钉单槽位数据读取时自动迁移。
- 校准入口两处：主界面「校准点击位置（选应用 → 截图 → 点按钮）」先选应用；
  编辑定时里「校准点击位置 ›」直接用当前目标应用。
- 钉钉保留考勤页特判（底栏 h5_tabbaritem 判定 + 首页「打卡」快捷入口导航）；
  其它应用：前台出现 → 等 settleMs（≥2s）→ 点坐标 → 前后截图像素比对（≥2% 判成功）。
- 自动点击仍默认关闭；未校准的应用自动降级为「只打开应用」。

### 代码改动点

| 文件 | 说明 |
|---|---|
| `PunchCalibration.kt` | 按包名分键存储 + 旧数据迁移；PunchCalibration 增加 pkg 字段 |
| `PunchCalibrateActivity.kt` | 接受 EXTRA_PKG/EXTRA_LABEL，任意应用可校准 |
| `PunchRunner.kt` | Plan+dingFlow；arm 去掉钉钉限制；新增 onGenericForeground 通用流程 |
| `MainActivity.kt` | 编辑框/列表/主界面文案与逻辑泛化；换应用不再强制关掉自动点击 |
| `AlarmRingActivity.kt` | 到点页提示按 autoClick 区分 |
| `exacttimer/` 镜像 | 已同步 |

### 真机验证（2026-11-21）

- [x] 安装 v1.9.2（versionCode 193）
- [x] 旧校准迁移：钉钉 calib=50%·61% 正常读出
- [x] 钉钉 dryRun：首页快捷入口 → 考勤页 → 试运行成功
- [ ] 通用应用真实点击（逻辑与钉钉共用 tap/比对核心，风险低）

### 已知边界

- 一个应用只存一套按钮位置（同一应用要在两个不同页面点不同按钮，暂时需要分成两条定时分开校准/使用时切换）。
- 浏览器网页：要求该页面是浏览器最后停留页（到点拉起浏览器会恢复它）；
  若需要「到点打开指定网址再点」，后续可给定时的目标应用加可选 URL 字段。

## v1.9.3 云端通道迁 Supabase 永久免费层（2026-12-06）

### 背景
用户要求找长期免费云服务替代 WorkBuddy 云。调研结论：Supabase 永久免费层
（500MB Postgres / 2 项目 / 50k MAU），同为 PostgREST 数据面迁移成本最低；
"7 天闲置暂停"坑对本项目无效（App 每 5 分钟轮询保持活跃）。用户在自己的
Edge 浏览器打开 Supabase 控制台，助手接管页面全程操作。

### Supabase 项目信息
- 项目 URL：`https://jhhbvgtpwkawklucyyiv.supabase.co`（区域未确认，默认）
- publishable key：`sb_publishable_MIMO5C44FF_YdXGCeSd_VQ_FRr7cKXN`（可公开，走 anon 角色）
- 建表脚本：`smarttimer-app/supabase-setup.sql`（st_commands + st_state + GRANT + RLS，幂等）
- REST：`{URL}/rest/v1/<表>`，鉴权头 `apikey: <key>` + `Authorization: Bearer <key>`
  （新 key 不是 JWT，必须放 apikey 头；2027 初旧 anon/service_role 废弃）

### 改动点
| 文件 | 改动 |
|---|---|
| `CloudConfig.kt` | ENDPOINT/PUBLISHABLE_KEY 换 Supabase，DB_BASE 改 `/rest/v1` |
| `CloudApi.kt` | 鉴权头 `x-wb-webapp-access-key` → `apikey` + `Authorization: Bearer` |
| `MainActivity.kt` | 新增 adb 调试入口 `--ez dev_poll true`（立即轮询一次，不必等 5 分钟） |
| `TimerVersion.kt` / build.gradle | 1.9.3 / 194 |
| `smarttimer-console/console.html` | CDN 换 `@supabase/supabase-js@2` UMD，初始化 `supabase.createClient()`；原 WorkBuddy SDK 的 `from().insert()/select().eq().maybeSingle()/order().limit()` 语法与 supabase-js 完全兼容，业务代码未改 |
| `exacttimer/` 镜像 | 已同步 |

### 真机验证（2026-12-06，真我 GT Neo5）
- [x] Supabase REST 直连：select/insert/patch/upsert 全通（curl 验证，国内可达且快）
- [x] 安装 v1.9.3，云端控制开关保持开启，口令 kf7579669
- [x] `am start --ez dev_poll true` 触发轮询 → st_commands id=3 从 pending 变 done，
      result 返回真实 4 条定时列表（口令校验 + 指令执行 + 结果回写全通）
- [x] st_state 状态快照成功上报（手机端 4 条定时正确写入）
- [x] 云端测试数据已清理

### 网页控制台部署（2026-12-08 完成，Cloudflare Pages）
- 线上地址：`https://smarttimer-console.pages.dev`
- 平台：Cloudflare Pages（静态资源免费、无限带宽，长期可用）；账号 kltscx8@gmail.com
- account_id：`f1f4c6ba2525e14f87566a15ada298a9`；项目名 `smarttimer-console`
- API 令牌：名称 `smarttimer-console`，权限 Workers Scripts / Pages 编辑，永久有效，
  在 Cloudflare 控制台「我的个人资料 → API 令牌」可查看或吊销
- 更新方式：`CF_TOKEN=<令牌> smarttimer-console/deploy.sh`（把 console.html 作为
  index.html 重新发布）
- 页面特性：零 CDN 依赖（原生 fetch 直连 Supabase REST），按钮式操作，
  本地双击 console.html 与线上行为一致
- 已验证：HTTP 200 + `text/html`，浏览器正常渲染，成功读取 st_state（手机上报时间可见）
- 已弃用：Cloudflare Worker 版 `https://smarttimer-console.kltscx8.workers.dev`
  部署成功但国内 DNS 污染不可达，故改走 Pages；Worker 脚本仍在 `worker.js` 备查
- 已排除：Supabase 免费域名托管 HTML 不可行（Storage 与 Edge Function 的 GET 都
  强制把 `text/html` 改写为 `text/plain`，官方限制，需付费自定义域名才例外）

### 待办 / 已知问题
- [x] 网页控制台已上线（见上，Cloudflare Pages）
- [x] 远程「新增定时」App 端未实现，控制台已如实标注，需后续升级 App 才支持
- [ ] Supabase 免费项目区域非新加坡（用户注册时默认区域），国内速度已实测可达，长期观察。

---

## v1.9.4 — 远程控制台内置进 App + 每台设备独立设备码（2026-12-08）

### 需求
把网页控制台搬进 App；另一台手机装同款 App，打开「远程控制台」输入凭证即可远程控制本机。

### 设计
- **设备码（deviceId）**：`RemoteSettings.deviceId()` 首次访问生成 `st-xxxxxx`
  （字母表去掉 0/o/1/l），存 `remote_control` SharedPreferences。
  `st_commands` / `st_state` 全部按设备码隔离 → 多台手机不会抢同一条指令。
  可在「远程控制」设置里改，自动清洗为小写字母数字+连字符、最长 24 位。
- **云端 API 参数化**：`CloudApi.fetchPendingCommands(context)` /
  `upsertState(context, payload)` 内部读 `RemoteSettings.deviceId()`，
  `CloudConfig.DEVICE` 常量不再参与请求。
- **App 内置控制台**：新增 `RemoteConsoleActivity`
  - 加载 `assets/console.html`（与网页版同一份文件）
  - `loadDataWithBaseURL("https://smarttimer.local/", html, ...)` 给页面一个 https 来源，
    fetch 走正常网页通道；Supabase CORS 对该 Origin 回显允许（preflight 返回 `*`）
  - 设备码/口令通过 `window.__ST_PARAMS__` 注入；`embed=1` 时隐藏「被控设备码」卡片
  - 必须设 `WebChromeClient`，否则页面里的 prompt()/confirm() 不弹
- **入口**：首页「远程控制台」卡片 → 「控制本机」/「控制另一台手机」
  - 后者弹窗输入设备码+口令，支持粘贴 `设备码:口令` 整串自动拆分
- **网页版兼容**：`console.html` 支持 `?device=&pw=&embed=1`，并新增「被控设备码」输入框
  （记 localStorage）；无参数时仍退回 `main`，旧链接行为不变

### 验证（真机 realme，安卓）
- [x] `adb install -r` 升级成功，启动后 `st_state` 出现新设备码 `st-fpfvrb`（上报 4 条定时）
- [x] 插入 `device=st-fpfvrb` 的「定时器 状态」指令 → `dev_poll` → pending 变 done，
      result 返回真实 4 条定时（设备隔离 + 口令校验 + 执行全通）
- [x] `--ez dev_console true` 打开内置控制台：设备码、口令自动填入，
      页面显示「手机上次上报 09:33」（WebView 内 fetch + CORS 成功）
- [x] 首页「远程控制台」卡片与两个按钮正常渲染；App 内「被控设备码」卡片按预期隐藏
- [x] 线上 `https://smarttimer-console.pages.dev` 重新发布，12998 字节，含 deviceCard

### 产物
- `智能定时器_v1.9.4.apk`（versionCode 195，已安装真机）
- `smarttimer-console/console.html` + `smarttimer-app/app/src/main/assets/console.html`（同源）
- `exacttimer/src/main/java/...` 已同步（29 个 kt 完全一致）

### 注意
- 升级后设备码变为随机值（本机 `st-fpfvrb`）；网页版需填设备码才能看到新数据，
  旧 `main` 记录因 RLS 无 DELETE 权限删不掉（无害，已清空其指令队列）
- `st_commands` 的 DELETE 权限未开放（RLS 只给 anon insert/update/select），
  控制台不做「删除指令记录」，只删除定时器

---

## v1.9.5 修复：后台被清理后远程控制失效（2026-12-08）

### 现象
另一台手机下发指令后一直不执行。查云端 `st_commands` 发现两条问题：

1. 指令 `passwd=s7579669`（少了首字母 `k`，正确应为 `kf7579669`），
   被控端回写「口令不对，指令被拒绝」——这是控制端手输口令时的笔误。
2. 被控端 `st_state` 从 09:33 到 10:21 近 48 分钟未上报，说明云端轮询闹钟已丢失。
   根因：轮询闹钟只在「开机」和「保存远程设置」时排程，**进程被 force-stop /
   用户清理后台后不会自动恢复**，而 `MainActivity.onCreate` 没有调用 `reschedule`。

### 改动
- `MainActivity.onCreate` 末尾无条件调用 `CloudCommandPoller.reschedule(this)`：
  每次重新打开 App 都恢复轮询闹钟（内部按开关判断，关闭时安全 no-op）
- 远程控制设置弹窗新增 **「立即轮询」** 中性按钮：下发指令后可手动触发一次，
  不必等 5 分钟；未开启云端控制时给出提示
- `console.html`：口令框提示「区分大小写，输错会在指令日志里显示」；
  发送后 toast 明确指向日志；日志里含「口令/拒绝/未设置」的结果用红色显示

### 验证（真机 realme）
- [x] v1.9.5 安装后 force-stop → 正常启动（不带 dev_poll），
      `dumpsys alarm` 出现 `ACTION_CLOUD_POLL` 的 RTC_WAKEUP 闹钟 → 启动恢复生效
- [x] 用正确口令插入「定时器 状态」→ dev_poll → pending 变 done，
      result 返回真实 4 条定时；错误口令的测试指令已删除
- [x] 网页控制台重新发布，线上页面含新提示；测试指令已清空

### 产物
- `智能定时器_v1.9.5.apk`（versionCode 196，已安装真机）
- `smarttimer-console/console.html` 与 `smarttimer-app/app/src/main/assets/console.html` 已同步
- `exacttimer/` 镜像源码已同步

### 给使用者的结论
- 口令必须**完全一致**：`kf7579669`（不要把首字母 k 漏掉）
- 被控手机**必须升级到 v1.9.5**，否则后台被清理后收不到指令
- 下发后可在控制台「指令日志」看执行结果；被控端设置里有「立即轮询」可强制同步

---

## v1.9.6 新增：在线更新（2026-12-08）

### 功能
- 每日自动检查一次（`onResume` 触发，24 小时内不重复），首页新增「检查更新」手动按钮
- 发现新版本弹窗：当前版本 / 新版本 / 更新说明 / 体积，按钮「下载更新」「稍后」「忽略此版本」
- 下载到 `getExternalFilesDir(Download/update)`，**强制校验 SHA-256**，不一致直接删除并报错
- 安装走 `FileProvider`（`${applicationId}.fileprovider`）+ `ACTION_VIEW`；
  Android 8+ 若未授权「安装未知应用」，先跳 `ACTION_MANAGE_UNKNOWN_APP_SOURCES`

### 更新源（关键决策）
- 清单：`https://smarttimer-console.pages.dev/version.json`（Cloudflare Pages，国内实测可达）
- 备用源：GitHub raw（国内常不可达，仅作兜底）
- APK：`https://smarttimer-console.pages.dev/app-release.apk`，MIME 正确返回
  `application/vnd.android.package-archive`
- 选 Pages 而非 GitHub Releases 的原因：`github.com` 在本机代理下 502、
  `raw.githubusercontent.com` 000，手机端同样不稳；Pages 已验证可直连下载

### 代码改动
- 新增 `AppUpdater.kt`：fetch 清单 → 版本比对 → 弹窗 → 下载 → SHA-256 校验 → 安装
- `AndroidManifest.xml`：加 `REQUEST_INSTALL_PACKAGES`、FileProvider、networkSecurityConfig
- `res/xml/file_paths.xml`、`res/xml/network_security_config.xml`（禁明文）
- `MainActivity.onResume` 调 `checkAuto`，首页加「检查更新」按钮
- `smarttimer-console/deploy.sh` 现在同时发布 `console.html` + `version.json` + APK
- 版本号 197 / 1.9.6

### 真机验证（realme）
- [x] 首页「检查更新」按钮渲染正常，点击有 Toast（logcat 有 TOAST 记录）
- [x] 手机 `curl` 可直连 Pages 取 `version.json`、下载 APK（PK 头正确）
- [x] 临时把清单改成 `1.9.7-test` → 弹窗正确显示「发现新版本 v1.9.7-test」+ 三个按钮
- [x] 点「下载更新」→ APK 落盘 `/sdcard/Android/data/.../Download/update/`，
      SHA-256 校验通过（清单里的哈希与线上文件一致）
- [x] 系统弹出「安装未知应用」授权页（预期行为，用户开启即可安装）
- [x] 恢复正式清单后线上 `versionCode=197`、APK 200/1712953 字节；真机已装 v1.9.6

### GitHub 发布状态
- 本地已 `git init -b main`，4 个提交，101 个文件；签名口令/keystore/APK 均已排除
- `github.com` 与浏览器访问均超时（代理 502 / ERR_CONNECTION_TIMED_OUT），
  **但 `api.github.com` 与 `uploads.github.com` 可达**
- 已写好 `publish-github.sh`：走 Git Data API（blob→tree→commit→ref）建仓推送，
  并创建 Release 上传 APK。需要 `GH_TOKEN=<带 repo 权限的 PAT>` 才能执行
- 待用户提供令牌后一条命令完成发布

---

## v1.9.7：设备记忆 + 输入错误提示 + 远程新增（2026-12-08）

### 需求
1. 「控制另一台手机」每次都要重输设备码和控制口令 → 要记住
2. 不管设备码不对还是口令不对，都要在**输入窗口**统一提示「输入错误」
3. 补上此前一直没做的「远程新增定时」

### 设备记忆
- `RemoteSettings` 新增 `peer_devices`（JSON 数组，最多 12 台），字段 `id / pw / alias / last`，
  按最近使用倒序；`rememberPeer` / `touchPeer` / `forgetPeer` / `clearPeers`
- 新增 `RemotePeerDialogs.kt`：`showPicker`（已记住设备列表，点一下直连）、
  `showAddDialog`（新设备表单）、`showManageDialog`（删单台 / 清除全部）
- 表单新增：备注、显示口令开关、「记住这台设备」勾选（取消勾选会顺手清掉旧记录，避免用旧口令连上）
- `MainActivity` 首页按钮改为 `showPicker`；`RemoteConsoleActivity` 顶栏加「切换」，
  抽出 `loadConsole()` 复用同一 WebView 换被控设备

### 输入错误统一在窗口里提醒
- 输入窗口用 `setOnShowListener` 接管「打开控制台」按钮：校验失败时**不关闭对话框**，
  顶部红条显示「输入错误：设备码或口令不正确，请检查后重新输入」+ 具体原因，
  两个输入框同时 `setError`；不再用一次性 toast
- 云端两类错误都回传到同一个窗口：
  - 控制台页面查 `st_state` 查不到该设备码 → `onInputError('设备码查不到对应手机…')`
  - 指令结果里最新一条含「口令 / 拒绝 / 未设置」→ `onInputError('控制口令不正确…')`
  - `console.html` 通过 `window.__ST_ANDROID__.onInputError()` 桥（`@JavascriptInterface`）回传，
    App 重新弹出输入窗口并预填原凭证；网页版退化为页面顶部红条
  - 页面侧 `inputErrorShown` 一次性标志防止 15 秒轮询反复弹窗；重新 loadConsole 会重置

### 远程新增
- `RemoteCommandParser` 新增 `Kind.ADD`：`定时器 新增 <名称> 08:30 [工作日|每天|周末|仅一次|周一三五]`
  （重复可省略，默认仅一次；别名 添加 / 新加 / 增加）
- `RemoteCommandExecutor.add()`：重名拒绝（避免「启用 打卡」匹配多条）→ 分配 `TimerStore.newId()` →
  构造 `TimerSpec`（准时 `JitterRule()`、拉起钉钉、`PunchRule.OFF`、启用）→
  `withNextOccurrence` → `TimerStore.upsert` → `ExactAlarmScheduler.schedule`
- `TimerStore.newId()` 抽公共方法，`MainActivity.nextId()` 改为调用它
- 网页控制台新增「远程新增定时」表单（名称 / 时间 / 重复下拉）+ banner 文案更新；
  `assets/console.html` 已同步；`exacttimer/` 镜像全量同步

### 版本与产物
- versionCode **198** / versionName **1.9.7**，`TimerVersion.kt` 与 releaseNote 同步
- `智能定时器_v1.9.7.apk`：1,722,793 字节，
  SHA-256 `bd333f72416803094d6d8b8337c63f8bcded45ee7e69ecdca1087b3b6f86727f`
- 返工一次：控制台首次会把历史里那条「口令不对」的旧日志当新错误再弹一次窗口；
  改为用 `baselineLogId` 只对**本次连接之后新产生**的指令报口令错误，
  并在 `showInputError` 里挡掉 `isFinishing / isDestroyed`（结果迟到时不再弹窗）。
  重新编译、重新部署 Pages、替换 Release 附件后哈希以本行为准
- `aapt dump badging` 确认 198 / 1.9.7；`apksigner verify` 证书与 v1.9.6 一致（可直接覆盖安装）
- `gradle assembleRelease` 编译通过，仅 AppUpdater 一条 `versionCode` 弃用警告

### GitHub 发布状态（更正上面 v1.9.6 的旧结论）
- 已登录 `karl384`，`github.com` 恢复可达；改用原生 `git push`（空仓库首次 blob 会 409，
  REST Data API 脚本 `publish-github.sh` 仅作备用）
- 仓库 https://github.com/karl384/smarttimer 已公开，Release v1.9.6 已发布
- v1.9.7 已发布 Release（198 / 1.9.7）；Cloudflare Pages 的 `version.json` / `index.html` /
  `app-release.apk` 已同步部署，线上 APK 与本地 SHA-256 一致，已装设备可在线升级
- 线上 `version.json` 会被 CDN 缓存（旧哈希会让新 APK 校验失败）→ `deploy.sh` 生成
  `dist/_headers` 给 `/version.json` 加 `Cache-Control: no-store, must-revalidate`；
  实测无参数请求连续 3 次都返回最新哈希，响应头带 no-store

---

## v1.9.8：实时执行 + 按编号精确操作 + 远程新增完整配置（2026-12-08）

### 起因
- 排查「17 点后发的口令没成功」：云端 id=8 显示口令校验通过、手机也在线，
  失败原因是手机上 4 条定时同名「打开钉钉打卡」，`matchOne()` 命中多条直接拒绝。
  同时 18:05 下发、18:16 才执行（5 分钟轮询 + Doze 推迟），用户要求改为立即执行。
- 用户追加：远程新增不能只有名称/时间/重复三项，要像被控端手动新增一样能选任意 App。

### 实时指令（核心改动）
- 放弃 Supabase `postgres_changes`：实测 join 后收到
  `system / "Unable to subscribe to changes... Realtime is enabled"` →
  表 `st_commands` 不在 publication `supabase_realtime`，开通需要去 Dashboard 执行 SQL。
- 改用 **Realtime Broadcast**：
  - 控制端 POST 指令成功后 `POST /realtime/v1/api/broadcast`
    `{messages:[{topic:"st-notify-<设备码>",event:"new-command",payload:{},private:false}]}` → 202
  - 手机端 WebSocket 连 `wss://<project>.supabase.co/realtime/v1/websocket?apikey=..&vsn=1.0.0`，
    join topic `realtime:st-notify-<设备码>`，实测能收到 broadcast
  - CORS：preflight 与实际 POST 均回 `Access-Control-Allow-Origin: *`，网页版可直接发
  - App 内置控制台另加 `__ST_ANDROID__.notifyCommand(device)` 原生桥（`CloudApi.notifyNewCommand`），
    用 HttpURLConnection 发，完全绕开 WebView 跨域
- 新增 `CloudRealtimeService.kt`：前台服务（`foregroundServiceType=dataSync`、
  `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_DATA_SYNC` 权限）+ OkHttp WebSocket，
  25 秒 Phoenix 心跳 + 25 秒 OkHttp ping，断线指数退避重连（1s→30s），
  连接建立时补跑一次防漏单；`START_STICKY` + 开机/更新广播 + `onResume` 拉起。
  广播只是「提醒去拉」，真正执行仍过手机端口令校验，伪造广播无安全影响。
- `CloudCommandPoller.pollOnce` 加 `@Synchronized`（实时回调与兜底闹钟并发不会重复执行）；
  `CloudConfig.POLL_INTERVAL_MS` 5 分钟 → **1 分钟**，仅作兜底。
- `MainActivity` 云端开关保存时启停服务；设备码变化由服务在 `onStartCommand` 检测并换频道。
- 实测（Node 端到端模拟）：指令写入 201 → 广播到达 WebSocket **1025 ms** →
  手机拉取执行 + 回写完成 **2051 ms**；清理测试行 204。

### 按编号精确操作
- `RemoteCommandParser.targetId()` 识别 `#552382` / `id:552382` / 纯数字；
  注意 `parseBody` 的 split 把 `#` 当分隔符，所以 `#552382` 会落成纯数字 token，仍可识别。
- `RemoteCommandExecutor.match()` 编号优先按 `TimerSpec.id` 精确匹配；
  多条同名时回执列出每条的 `#编号` 并提示「定时器 停用 #xxx」；
  `statusText()` 每条带 `#编号`，`helpText()` 补充语法。
- 控制台每条定时显示 `#编号` 标签，启用/停用/删除/改时间/改重复一律按编号下发。

### 远程新增完整配置
- 指令新增可选项（顺序不限）：`应用=包名或应用名`、`精度=准时/提前/延后`、`打开=是/否`。
  `Command` 增加 launchPackage / jitter / launchApp 三个可选字段。
- `CloudApi.buildStatePayload()` 上报 `apps`（`AppLauncher.launchableApps()` 前 200 个，包名+显示名），
  控制台「打开应用」下拉直接选被控手机上的任意 App；手输栏支持包名/应用名。
- `RemoteCommandExecutor.add()`：`resolveApp()` 先按包名 `isInstalled`，再按显示名匹配；
  手机上没装就拒绝；`JitterRule.early()/late()` 对应提前/延后 5 分钟内随机；
  `launchApp=false` 表示仅提醒；自动打卡仍需本机校准，远程一律 `PunchRule.OFF`。

### 依赖与产物
- 引入 `com.squareup.okhttp3:okhttp:4.12.0`（唯一第三方网络库；`readTimeout=0` 长连接），
  `smarttimer-app` 与 `exacttimer` 镜像的 build.gradle.kts 同步。
- versionCode **199** / versionName **1.9.8**；`智能定时器_v1.9.8.apk`
  2,141,512 字节，SHA-256 `676e43bb53e4adee09f1c974434c3e6559c85743faab0c1c6301ed0696b712d1`；
  `aapt` 确认 199/1.9.8，`apksigner verify --print-certs` 证书与 v1.9.6/1.9.7 一致，可覆盖安装。
- 顺手把 id=7（设备码误写 `st-fpfyrb` 的永久 pending）PATCH 成 done 并写明原因，云端 pending 清零。

---

## v1.9.9：修复设备列表不显示 + 应用列表主动拉取下拉选（2026-12-09）

### 起因（用户真机截图反馈）
1. 「控制另一台手机」里已记住 1 台设备，但点开只有「管理 / 取消 / +新设备」——**设备条目没渲染出来**，
   存了却点不到、用不了。
2. 远程新增里「打开应用」只有「钉钉（默认）」+ 手填包名框，用户要的是**凭证正确后自动拉取
   被控手机的应用列表、直接下拉选**，而不是手填包名/应用名。

### 修复 1：设备列表不显示
- 根因：`AlertDialog.Builder.setMessage()` + `setItems()` 组合在部分国产 ROM（realme UI）上
  被系统布局吞掉列表，只剩 message 文本和按钮。
- `RemotePeerDialogs.showPicker` / `showManageDialog` 改为自定义 `LinearLayout + TextView` 条目
  （`peerItem()`），用 `setView(ScrollView)` 承载，`setOnClickListener` 处理连接 / 删除，
  不再依赖 `setItems`。镜像已同步。

### 修复 2：应用列表主动拉取 + 下拉选择
- 被控端 `RemoteCommandParser` 新增 `Kind.APPS`，别名「应用列表 / 应用 / 应用清单 / apps」；
  `RemoteCommandExecutor.appsText()` 返回 `APPS|<JSON数组>|<可读文本>`，JSON 里是
  `{label, pkg}`（取 `AppLauncher.launchableApps()` 前 200 个）。
- 控制台 `console.html`：
  - 删除手输框 `newAppManual`，`addTimer` 只取下拉值；
  - 凭证（设备码 + 口令）就绪后 `requestApps()` 自动静默下发 `定时器 应用列表`；
    设备码 / 口令变更、点「刷新应用列表」都会重新拉取；
  - `loadLogs()` 识别 `APPS|` 前缀 → `JSON.parse` → `fillApps()` 按中文名排序填下拉，
    日志里只显示可读文本；口令错时手机回「口令不对」→ 沿用既有输入错误弹窗逻辑；
  - 新增 `appStatus` 行显示拉取状态。
- 因此「凭证正确才拉到列表」天然成立：口令错 → 指令被拒 → 弹输入错误，不会填出应用。

### 产物
- versionCode **200** / versionName **1.9.9**；`智能定时器_v1.9.9.apk` 2,143,528 字节，
  SHA-256 `7a9dcc91b14231ba9182b1ecb64388077366245b88ac1d2eb11bd8a7635aca8e`；
  aapt 确认 200/1.9.9，apksigner 证书与旧版一致，可覆盖安装。
- `assets/console.html` 与 `smarttimer-console/console.html` 同步；JS 语法 `node --check` 通过。
- 依赖不变（okhttp 4.12.0）；`gradle assembleRelease` 编译通过。

---

## v1.9.10：修复应用下拉被定时刷新反复重建、无法选择（2026-12-09）

### 起因
用户反馈：远程新增里「打开应用」下拉在选择时反复刷新，页面不断重置，根本选不中。
根因：`console.html` 的 `fillApps()` 被 `loadLogs()`（5 秒）和 `loadTimers()`（15 秒）
无条件调用，每次都重写 `sel.innerHTML` 重建整个 `<select>`，直接把正在展开的下拉关掉；
日志里有多条 APPS 回执时一次刷新还会重建多次。

### 修复（console.html；网页版与 App 内置副本同步）
- `fillApps()` 加内容指纹（按包名排序拼接）：列表没变化就完全不碰 DOM，直接返回。
- 加用户交互保护：`mousedown/touchstart/focus` 时置 `appsSelectOpen=true`，期间不重建下拉，
  最新列表暂存 `pendingApps`，`blur/change` 后再补填 —— 选择动作绝不被定时刷新打断。
- 抽出 `applyApps()` 负责真正重建；`loadLogs()` 一次刷新只解析最新那条 APPS 回执。
- 切换设备 / 改口令 / 点「刷新应用列表」时重置指纹，仍能重新拉取。
- JS `new Function()` 语法校验通过。

### 产物
- versionCode **201** / versionName **1.9.10**；`智能定时器_v1.9.10.apk` 2,144,224 字节，
  SHA-256 `749c17fea913f478ffb03ca366e6b51462ee40ce4feeb3ccd14d82d6abdc931f`；
  aapt 确认 201/1.9.10，`gradle assembleRelease` 编译通过，签名证书不变可覆盖安装。
- `smarttimer-console/version.json`、`deploy.sh` 默认 APK 路径、README 版本号同步；
  镜像工程 `TimerVersion.kt` 同步。

---

## v1.9.11：安全加固（口令不再明文上云）（2026-12-09）

### 起因
用户问「成千上万人用，服务器能否扛住」。核查发现比容量更严重的安全问题：
`supabase-setup.sql` 里两张表 RLS 都是 `USING(true)` 对 anon 全放行，publishable key
硬编码在 APK/网页里可公开获取，且指令表 `passwd` 列**明文存控制口令** ——
任何人拿到 key 就能读到所有人的口令、伪造指令控制任意手机。

### 修复：HMAC 签名替代明文口令
- 新增 `CommandAuth.kt`（被控端）：`canonical(device|cmd|ts|nonce)` + `hmacSha256Hex`；
  `verify()` 做签名恒定时间比对，并校验时间戳 ±5 分钟、nonce 未用过（防重放）。
- `CloudCommandPoller.kt`：不再读 `passwd`，改读 `sig/ts/nonce` 走 `CommandAuth.verify`，
  通过才执行；失败原因带「口令/拒绝/过期」字样沿用输入错误弹窗。
- `console.html`：`sendCommand` 用 `crypto.subtle` 算 HMAC 随指令下发，不再带明文口令；
  App 内嵌优先走原生桥 `signCommand()`（`RemoteConsoleActivity` 新增），避开 WebView
  安全上下文限制。网页版与内置副本同步。
- 验证：Kotlin JCE 与 Web Crypto 对中文口令/中文指令的 HMAC 完全一致（多组向量 PASS）；
  Kotlin `compileReleaseKotlin` 通过；JS `new Function` 语法通过。

### 服务端加固
- 新增 `smarttimer-app/supabase-security.sql`（幂等）：加 `sig/ts/nonce` 三列、清空历史明文口令、
  撤销表级权限改列级授权（passwd 列完全不授权）、重建 RLS（不含 DELETE）、
  pg_cron 每天清理 7 天前指令。**需用户先在 Supabase SQL Editor 执行**。

### 升级顺序（重要）
1. 先执行 `supabase-security.sql`；2. 再升级被控手机；3. 最后升级控制端（App/网页）。
两端版本必须一致，旧版控制台发明文指令会被新版拒绝（安全优先）。

### 产物
- versionCode **202** / versionName **1.9.11**；`智能定时器_v1.9.11.apk` 2,147,036 字节，
  SHA-256 `a7228e72be949dfba8ca162e3b542b693a33b203dc7271b3a86406d2a1729f2e`；
  apksigner 确认证书 SHA-256 `2c5e68a5...` 与旧版一致，可覆盖安装。
- 镜像工程同步 `CommandAuth.kt` / `CloudCommandPoller.kt` / `RemoteConsoleActivity.kt` /
  `TimerVersion.kt`；`version.json` / `deploy.sh` / README / dist 同步。
- **待办**：Cloudflare Pages 线上发布需用户提供 API 令牌（本机无缓存）。

### 规模化建议（未实施，供后续）
- 容量硬顶：Realtime 免费版 200 并发连接、egress 5GB/月、库 500MB；每分钟全量上报状态
  会随人数线性爆炸；指令表只增不删。
- 建议：① 已在做的 HMAC + RLS + 过期清理（安全优先）；② 引入账号体系 RLS 按 auth.uid() 隔离；
  ③ 用系统推送替代常驻 WebSocket 长连接；④ 状态变更才上报、日志定期清理。

### v1.9.12 安全加固兼容性修复（2026-12-09）
- 已在 Supabase SQL Editor 执行 `supabase-security.sql` 核心语句，成功；通过 API 清空历史明文口令并复查为空。
- 修复加固后列级权限引入的两个致命问题：`fetchPendingCommands` 的 `SELECT *` 会触碰被撤权 passwd 列报 42501，
  改显式列 SELECT；`finishCommand` 的 `return=representation` 回写整行失败，改无返回体 PATCH（204）。
- 产物 versionCode **203** / 1.9.12，SHA-256 `a9068e3ebb19c6efbf179211c0870d7be0ff53a4712ba5daab33d342eff79c77`，
  签名证书与旧版一致；GitHub Release v1.9.12 已上传。

### v1.9.13 在线更新域名迁移（2026-12-09）
- 旧 `smarttimer-console.pages.dev` 属于旧 Cloudflare 账户 `f1f4c6ba...`（kltscx8@gmail.com）。
- 当前登录账户 `547905851@qq.com`（account ID `54c98b40444761adfbbdda8ac1a63f26`）下无旧项目；
  用户选择在当前账户新建项目，创建 `smarttimer-console-new`，生产域名 **https://smarttimer-console-new.pages.dev**。
- `AppUpdater.VERSION_URL` 与 `version.json.apkUrl` 已迁到新域名；GitHub raw 备用源保持不变。
- 部署验证：index HTTP 200；version.json 为 v204 / 1.9.13；`Cache-Control: no-store` 生效；
  服务器 APK SHA-256 与本地完全一致。
- 产物 versionCode **204** / 1.9.13，SHA-256 `584543b4b44923a0d21dd907c9f5ea5251203bb7f9e06cc8f5b97d9112f4073c`。
- **旧版用户需手动安装 v1.9.13 一次**，因为旧 App 仍检查旧域名；安装后后续更新走新域名。
