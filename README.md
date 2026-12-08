# 智能定时器（SmartTimer）

一个 Android 精准定时工具：到点用系统闹钟级别的精度把你需要的 App 拉到最前面，可配合自动点击完成打卡，并支持短信 / 云端双通道远程控制。

> 当前版本 **v1.9.7**（`com.smarttimer.exact`，minSdk 24 / targetSdk 34，versionCode 198）

## 下载

| 渠道 | 地址 |
|---|---|
| APK（最新版） | https://github.com/karl384/smarttimer/releases/latest |
| 源码仓库 | https://github.com/karl384/smarttimer |
| 网页控制台 | https://smarttimer-console.pages.dev |
| 在线更新清单 | https://smarttimer-console.pages.dev/version.json |

## 功能

| 模块 | 说明 |
|---|---|
| 精准定时 | 使用 `AlarmManager.setAlarmClock()`，需要「闹钟和提醒」权限；重启后自动恢复 |
| 到点拉起应用 | 默认拉起钉钉，也可选任意已安装应用（`QUERY_ALL_PACKAGES` + 多策略启动） |
| 重复规则 | 仅一次 / 每天 / 工作日 / 周末 / 自定义星期 |
| 触发精度 | 准时、提前 0–300 秒随机、延后 0–300 秒随机；每次排期重新掷点，避免固定秒数被识别为脚本 |
| 独立开关 | 每条定时单独启用 / 停用；点条目进入编辑 |
| 一次性任务顺延 | 停用期间错过触发点，再次启用时自动顺延到下一天 |
| 自动打卡 | 拉起应用后按校准坐标点击目标按钮，截图比对确认结果。**默认关闭**，需在设置里显式开启 |
| 远程控制 | 短信指令 + 云端指令（Supabase），支持状态 / 新增 / 启用 / 停用 / 删除 / 改时间 / 改重复 / 全部启用 / 全部停用 |
| 内置控制台 | App 内 WebView 直接打开控制台，凭「设备码 + 口令」控制本机或另一台手机 |
| 设备记忆 | 用过的被控设备码 + 口令本地留存（可多台、可备注、可删除），下次点开一键连接；控制台顶栏可随时「切换」 |
| 输入错误提示 | 设备码或口令不对时，统一在输入窗口红字提示「输入错误」，原地修改后重连，不跳页面 |
| 在线更新 | 每天自动检查一次，也可在首页点「检查更新」；下载 APK 后校验 SHA-256 再引导安装 |

## 在线更新

`AppUpdater.kt` 从 `https://smarttimer-console.pages.dev/version.json`（备用源：`https://raw.githubusercontent.com/karl384/smarttimer/main/smarttimer-console/version.json`）读取版本清单：

```json
{
  "versionCode": 198,
  "versionName": "1.9.7",
  "apkUrl": "https://smarttimer-console.pages.dev/app-release.apk",
  "sha256": "APK 的 SHA-256，填写后强制校验",
  "notes": "更新说明"
}
```

- 自动检查每天一次，手动检查随时可用；可在弹窗里「忽略此版本」
- 下载到 `getExternalFilesDir(Download/update)`，校验 SHA-256 通过才安装，防止下载被篡改
- 通过 `FileProvider` 暴露 `content://` URI 给系统安装器；Android 8+ 需用户允许「安装未知应用」
- 发布新版本流程：改 `build.gradle.kts` 版本号与 `TimerVersion.kt` → 编译签名 → 更新 `smarttimer-console/version.json` 的 `versionCode` / `versionName` / `sha256` → 运行 `./deploy.sh <新APK路径>`

## 目录结构

```
smarttimer-app/        Android 工程（Kotlin，无第三方 UI 依赖）
  app/src/main/java/com/smarttimer/exact/   源码
  app/src/main/assets/console.html          App 内置控制台页面
  supabase-setup.sql                        云端建表脚本（st_commands / st_state）
smarttimer-console/    网页版远程控制台（纯静态，零外部依赖）
  console.html          页面源文件
  deploy.sh             Cloudflare Pages 一键发布脚本
exacttimer/            同一套源码的精简库副本（供其他工程引用）
BUILD.md               版本演进与真机验证记录
```

## 构建

```bash
export JAVA_HOME=/path/to/jdk17
./gradlew assembleRelease      # 或 gradle -p . assembleRelease
# 产物：app/build/outputs/apk/release/app-release.apk
```

签名信息从项目根目录的 `keystore.properties` 读取（已在 `.gitignore` 中排除，参考 `keystore.properties.example`）。该文件不存在时，release 包为未签名状态，构建不会失败。

```properties
storeFile=keystore/smarttimer.jks
storePassword=***
keyAlias=smarttimer
keyPassword=***
```

`local.properties` 里的 `sdk.dir` 同样只存在于本机，不入库。

## 远程控制

### 两条通道

- **短信**：白名单号码发指令免口令；其它号码必须带口令。指令格式见 `RemoteCommandParser`，例如
  `定时器 状态`、`定时器 停用 打卡`、`定时器 删除 打卡`、`定时器 时间 打卡 08:30`、
  `定时器 新增 上班打卡 08:30 工作日`、`定时器 全部停用`。
- **远程新增**：`定时器 新增 <名称> <时间> [重复规则]`，名称不带空格，时间支持 `08:30` / `8点半` / `0830`；
  重复规则可省略（默认「仅一次」），也可用 每天 / 工作日 / 周末 / 周一三五。
  新增的定时默认「准时触发 + 拉起钉钉 + 自动打卡关闭」，同名会被拒绝（避免指令匹配到多条）。
  网页控制台里有对应的「远程新增定时」表单，填好点「新增」即可。
- **云端**：手机端开启「云端指令控制」后每 5 分钟轮询一次 Supabase `st_commands`，执行结果写回该行并上报状态快照到 `st_state`。

### 多设备隔离

每台手机有独立设备码（形如 `st-fpfvrb`，首次启动自动生成，可在「远程控制」设置里查看/修改）。指令与状态都按 `device` 字段隔离，因此同一套云端可以被多台手机共用，互不抢占指令。**两台手机设备码不能相同。**

### 使用方式

1. 被控手机：开启云端指令控制 → 首页「远程控制台」卡片查看设备码，设置口令。
2. 控制端：
   - 另一台装同款 App → 「控制另一台手机」→ 首次填设备码 + 口令（可写备注、勾选「记住」）；
     以后再点会列出已记住的设备，点一下直接连，不用再输。列表里可删除单台或清除全部。
   - 或浏览器打开网页控制台 `https://smarttimer-console.pages.dev` → 填被控设备码 + 口令（浏览器本地也会记住）。
3. 控制台顶栏「切换」可随时换被控设备；设备码或口令不对时，App 会重新弹出输入窗口，
   红字提示「输入错误」并预填刚才的值，改完直接重连。

> 口令以明文保存在 App 私有的 SharedPreferences（与本机自己的控制口令相同），
> 不上传云端；不希望留痕就在输入窗口取消勾选「记住」，或在「管理」里清除。

### 云端配置

在 Supabase 执行 `smarttimer-app/supabase-setup.sql` 建表与 RLS 策略，然后把项目 URL 与 publishable(anon) key 填进 `CloudConfig.kt`。anon key 属于公开可分发凭证，安全性由 RLS 保证；**绝不要把 `service_role` key 写进客户端**。

## 网页控制台发布

```bash
cd smarttimer-console
CF_TOKEN=<Cloudflare API Token> ./deploy.sh    # 发布到 Cloudflare Pages
```

`deploy.sh` 会复制 `console.html` 为 `dist/index.html` 后用 Wrangler 上传，令牌只从环境变量读取，不落盘。

> 经验：Cloudflare `workers.dev` 子域在部分网络下不可达，`pages.dev` 可正常访问；Supabase 自带域名无法托管可渲染的 HTML（Storage 与 Edge Function 的 GET 都会被强制改写为 `text/plain`）。

## 免责说明

本项目用于个人的定时提醒与自动化操作。请遵守目标 App 的服务条款与所在地法律法规，自动化点击产生的后果由使用者自行承担。
