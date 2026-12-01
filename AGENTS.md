# Calm 项目工作区说明

安卓全能工具箱(浏览器+下载器+文件管理+播放器)。主工程 `calm/`(单模块 `:app`,Kotlin + Compose,minSdk 26 / targetSdk 35,applicationId `com.example.calm`,入口 MainActivity singleTask)。`ClashHelper/` 是独立小工程,`calm-旧版备份/` 存旧版参考实现和正式签名文件。

## 文档纪律(强制)

- **改代码前先读 `ARCHITECTURE.md`**(整体架构/数据存储/功能全清单/已知问题)。
- **用户要改某个功能时,先查 `CODE_MAP.md`** 定位到文件与函数,不要凭印象乱找。
- **完成大功能或修完大 bug 后,往 `DEV_LOG.md` 顶部追加一条**(今天做了什么/改了哪些文件/遇到什么问题怎么解决)。
- 结构性改动(新增模块、改数据存储表结构、改主路由)要同步回写 `ARCHITECTURE.md` 与 `CODE_MAP.md`。
- 发版照 `RELEASE.md` 走;测试坑见 `TESTING.md`。

## 防御性设计(新增功能强制)

凡涉及**外部输入**的功能(解析文件 / 抓网页 / 加载媒体 / 调第三方库),实现时必须满足:

1. **失败可见** —— 失败给用户看得到的提示,禁止静默 null、禁止无限「加载中」
2. **降级路径** —— 主方案失败有备选(换 UA / 换镜像 / 退到纯文本)
3. **重试上限** —— 网络/解析重试有次数上限 + 退避,禁止无限循环

工具:`core/SafeIO.kt`(attempt / userMessage / looksLikeBlockedPage)、`core/CrashReporter.kt`。
自检清单见 `ARCHITECTURE.md` §8.5.3,提交前逐条过一遍。

## Git 节奏(2026-11-29 起)

- **本地：每次改完代码就自动 `git commit`**,不用问。按功能拆成小 commit,信息写清「做了什么/为什么」。
- **推送 GitHub：必须等用户明确指令**(「推送」「push」「发版」),不要自作主张 push。
- 提交前确认:`git status` 无敏感文件(keystore/properties),构建通过。
- **禁止 force push**(会覆盖远端历史)。远端分叉时先体检再处理。

## 分支说明

| 分支 | 说明 |
|---|---|
| `main` | 本地单模块实现(当前主线,83 个 Kotlin 文件的 `com.example.calm`) |
| `remote-legacy` | 远端旧的**多模块**架构(`com.calm.core.*`,v0.1.0~v0.3.0),已归档保留,不再开发 |

## 构建

- Windows + JDK 17(Temurin)。Git Bash 用 `cd calm && ./gradlew :app:assembleDebug`;cmd 用 `gradlew.bat`。
- **已接回 signingConfigs**(2026-11-29):读取 `calm/keystore.properties` → 环境变量,缺签名时打未签名包不中断。密钥文件在 `calm-旧版备份/`,**绝不能入库**(CI 走 GitHub Actions Secrets)。流程见 `RELEASE.md`。
- 高频编译坑清单:`Calm-开发方案.md`(11+ 条);踩坑总集:`Calm-踩坑经验.md`。动手前先查这两个文件,不要重复踩。

## 设备与测试

- adb:`C:\Users\LY\AppData\Local\Android\Sdk\platform-tools\adb.exe`
- **MuMu 模拟器**(装在 `C:\Game\mumu\MuMuPlayer`):`adb connect 127.0.0.1:16384`(MuMu 12;多开实例 16416+)。UI 自动化可用(`input tap/swipe`、`uiautomator dump`)。
- **真机 dc513474**:USB 常断连;ROM 禁止输入注入(input tap 报 SecurityException),只能截图 + `adb exec-out uiautomator dump /dev/tty`;logcat 某些参数组合会挂起,用 `timeout N` 包住。
- 一键迭代:`calm/scripts/run-mumu.bat`——构建 → connect → install → 启动 → 按 pid 过滤 logcat。加参数 `yt` 额外做代理 reverse(YouTube 测试)。
- YouTube 测试需代理:`adb reverse tcp:7897 tcp:7897` + 模拟器内 `settings put global http_proxy 127.0.0.1:7897`(Clash 只绑 127.0.0.1 时的技巧);reverse 在 app force-stop 后失效,重测要重连。
- 安装节奏:**MuMu 默认装**——构建成功后直接 `adb install -r` 到 16384,无需用户确认;**真机 dc513474 必须用户明说「安装」才装**(USB 常断连,断连时构建完成留待重连再装)。

## 发布与纪律

- **本地每改完即自动提交**;push 等用户明确指令。远端分叉已体检(2026-11-29):本地单模块 vs 远端多模块,远端已归档到 `remote-legacy` 分支。**禁止 force push**。
- push main 自动触发 GitHub Actions 构建;**对外分发必须发 GitHub Release**(Actions artifact 外人无法匿名下载)。
- git push 后必须校验退出码,不能靠管道输出判断成败。
- 版本号政策见 `Calm-开发方案.md`(1.0 才是正式版,日常走 0.2.x 序列,不要随手 bump)。
- 发布话术模板:`通用发布提示词.md`。
