# Calm 项目工作区说明

安卓全能工具箱(浏览器+下载器+文件管理+播放器)。**本仓库即主工程**(单模块 `:app`,Kotlin + Compose,minSdk 26 / targetSdk 35,applicationId `com.example.calm`,入口 MainActivity singleTask)。上级目录里的 `../ClashHelper/` 是独立小工程,`../calm-旧版备份/` 存旧版参考实现和正式签名文件。

> **会话环境说明(2026-12-01 起)**:主力开发在本机 dsh CLI(标准模式)上进行,dsh 会自动加载本文件;经 dsh-workbuddy-connect 接入的轻量模型同样受本文件与 `docs/rules/AI-分工守则.md` 约束。本机 ZCode 会话与本仓库兼容,两者规则一致。

> **💰 价格时段纪律(2026-12-03 修订,最高优先级)**:DeepSeek 高峰=**工作日 9:00–12:00 与 14:00–18:00**(全额),其余时段(含 **12:00–14:00**、夜间、周末、法定节假日)为**空闲半价**。
> ① 用户在**高峰时段**提问/下令 → **先提醒一句**(可等空闲再做),用户坚持则照做;
> ② 长任务跨入高峰边界(09:00 / 14:00) → **主动暂停**并留下续接点,用户可强制继续;
> ③ 开工前判断时段。详见 `OPERATING_RULES.md` #零。

## 文档纪律(强制)

- **改代码前先读 `ARCHITECTURE.md`**(整体架构/数据存储/功能全清单/已知问题)。
- **用户要改某个功能时,先查 `CODE_MAP.md`** 定位到文件与函数,不要凭印象乱找。
- **完成大功能或修完大 bug 后,往 `DEV_LOG.md` 顶部追加一条**(今天做了什么/改了哪些文件/遇到什么问题怎么解决)。
- 结构性改动(新增模块、改数据存储表结构、改主路由)要同步回写 `ARCHITECTURE.md` 与 `CODE_MAP.md`。
- 发版照 `RELEASE.md` 走;测试坑见 `TESTING.md`。
- **模型分工见 `docs/rules/AI-分工守则.md`**:分四级(旗舰/标准/轻量/边缘);**等级是权限轴,能力画像另看一张表**——派活时先按任务类型查「#三 分派表」,再用等级确认权限。轻量级可接多文件活**前提是有可逐条核对的完整 spec**(决策量是闸门,不是文件数);禁止碰核心逻辑与 git。
- **跨项目方法论见 `docs/rules/Calm-可复用经验.md`**(纯AI文档规范/各AI使用注意事项/防错体系/验证体系/成本纪律/对抗性平台等十三个方向提炼);新项目启动、接入新模型前先读。
- **认知层防错见 `docs/rules/AI-协作防错守则.md`(交付前必读)**:收录实际犯过的 30+ 个错误,按「工具链/未验证产出/评分判断/归因/测量方法」六类整理。
  三条最贵的:**① 自己写的东西必须验证一遍再采信(本项目一半以上错误是写完没回头验) ② 产出可执行就必须执行后打分(人眼 85 分→实测 44 分) ③ 出错先排工具链和环境,再谈对象(本次没有一个错误真是"对象不行")**。
- **DeepSeek 专册见 `docs/rules/DeepSeek-工作守则.md`(用 DeepSeek 系列时必读)**:含模型档案、6 类已验失效模式、派活规则、12 条固化规则、错误日志(E-0xx)、定期复盘机制。
  **纪律:每次犯错必须追加一条错误日志;累计 5 条或同类第 3 次出现时复盘,把错误提炼成规则——改方法,不靠记性。**
- **操作防错见 `OPERATING_RULES.md`(每次动手前必读)**:路径先验证再操作/不留相对路径依赖/写前查 git 状态防并行冲突/PS 脚本带 UTF-8 BOM/代码片段落文件不内嵌 here-string。**本仓库可能多会话并行改,提交只 add 自己的文件。**

### 专题文档索引(2026-12-06 建立,防止文档变孤儿)

> 根目录有 40+ 份 md,靠文件名猜用途容易漏。按需查这里。

| 主题 | 文档 |
|---|---|
| **测试与验证** | `docs/testing/Calm-VerifyGate约定.md`(内容指纹) / `docs/testing/Calm-RedGreen自证约定.md`(防空壳测试) / `docs/testing/Calm-测试覆盖率约定.md`(注入点) / `docs/testing/Calm-JaCoCo覆盖率约定.md`(行覆盖) / `docs/testing/Calm-验证机制追踪.md`(效果追踪) / `docs/testing/Calm-补测记录-BookParser.md`(补测实例) |
| **模型评测** | `scripts/model-bench-suite.md`(题库) / `scripts/model-bench-suite-quality-issues.md`(题库缺陷) / `model-bench-results/`(各版报告) |
| **交互体验** | `docs/audit/Calm-交互体验审计报告.md` / `docs/audit/Calm-交互审计-修复执行计划-2026-12-06.md` / `docs/ops/Calm-交互体验检查提示词.md`(可复制给 AI 的体检提示词) |
| **规划** | `docs/planning/Calm-后续规划-2026-12-06.md`(**当前有效**) / `docs/planning/Calm-定版前四件事-任务拆解.md` / `docs/planning/Calm-一年一更架构评审.md` |
| **模块对比调研** | `docs/research/Calm-浏览器对照开源分析.md` / `docs/research/Calm-下载器对照开源分析.md` / `docs/research/Calm-阅读器对照开源分析.md` / `docs/research/Calm-文件管理对照开源分析.md` / `docs/research/Calm-RSS对照开源分析.md` / `docs/research/Calm-网页翻译方案调研.md` |
| **安全与健康度** | `docs/audit/Calm-密码库安全审查-2026-12-06.md` / `docs/audit/Calm-依赖健康度审计-2026-12-06.md` / `docs/audit/Calm-core模块健康度分析.md` / `docs/audit/Calm-media3升级回归清单.md` |
| **遗留问题** | `docs/audit/Calm-RSS遗留问题-2026-12-06.md` |
| **环境约定** | `docs/ops/Calm-aria2-GUI对接约定.md` |
| **历史归档** | `docs/planning/Calm-统一架构方案-v2.md`(11-17,状态"待评审",已两周无进展) / `docs/planning/Calm-后续计划-2026-12-05.md`(**已被 12-06 规划取代**) |

## 防御性设计(新增功能强制)

凡涉及**外部输入**的功能(解析文件 / 抓网页 / 加载媒体 / 调第三方库),实现时必须满足:

1. **失败可见** —— 失败给用户看得到的提示,禁止静默 null、禁止无限「加载中」
2. **降级路径** —— 主方案失败有备选(换 UA / 换镜像 / 退到纯文本)
3. **重试上限** —— 网络/解析重试有次数上限 + 退避,禁止无限循环

落地在各模块的既有实现:下载 Worker 镜像轮换、`ScriptMarket` 三级镜像、RSS 实例容错;崩溃兜底 `core/CrashReporter.kt`。
(注:曾经的统一工具 `core/SafeIO.kt` 已于 2026-12-01 第 1 批 Code Review 删除——零引用死代码,职责由上述模块级实现承担,**勿再引用**。)
自检清单见 `ARCHITECTURE.md` #8.5.3,提交前逐条过一遍。

## 禁区(一律只读,除非用户明确点名)

- `../calm-旧版备份/` —— 旧版参考实现 + **正式签名文件(release.keystore)**,绝不允许修改或入库
- `../ClashHelper/` —— 独立小工程,不在本仓库范围
- `../archive/` —— 历史一次性补丁脚本存档,勿翻出来改
- 仓库内 `release.keystore*` / `keystore.properties` / `local.properties` —— 签名与本地配置,**绝不入库**,也不要改动内容
- 密码库加密(`vault/VaultCryptoManager.kt`)与 Room 数据库迁移(`downloader/DownloadDatabase.kt` 的 MIGRATION_*)未点名不得改动——写错会让老用户数据丢失或启动崩溃

## Git 节奏(2026-12-01 修订)

- **本地:每次改完代码先跑 `./gradlew :app:testDebugUnitTest`,全绿才自动 `git commit`;失败停下报告,禁止带病提交**。按功能拆成小 commit,信息写清「做了什么/为什么」。
- **推送 GitHub:必须等用户明确指令**(「推送」「push」「发版」),不要自作主张 push。
- **推送前必跑 `verify-gate.ps1 -All`**(2026-12-06 加)。原因:本地原先只要求「单测全绿」,但 CI 实际跑的是 `testDebugUnitTest` **和** `lintDebug` 两步 —— 两边标准不一致,导致「本地全绿、推上去挂」。`-All` 含单测 + lint,约 7 秒(缓存命中)。
  ```powershell
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts\verify-gate.ps1 -All
  ```
  > 注意:用**文件重定向**接输出(`> file 2>&1`),不要用 `Select-Object -Last N` 管道 —— 后者接长时命令会挂住(2026-12-06 实测卡了十几分钟)。
- 提交前确认:`git status` 无敏感文件(keystore/properties),构建通过。
- **禁止 force push**(会覆盖远端历史)。远端分叉时先体检再处理。
- **安全标签**:稳定点打 `safe-YYYY-MM-DD` 标签(首个 `safe-2026-12-01`),出问题时 `git reset --hard safe-<日期>` 一键回退。

## 会话环境分工(本机 dsh CLI / ZCode 本地会话)

| 事项 | 本机 dsh / 一般 CLI 会话 | ZCode 本地会话(带模拟器) |
|---|---|---|
| 改代码 | ✅ 遵守本文件全部规则 | ✅ |
| 编译 + 单测 | ✅ `./gradlew :app:testDebugUnitTest` | ✅ |
| 自动装 MuMu(设备号由 `scripts/mumu-adb.ps1` 自动发现) | ❌ 不做(接触不到模拟器) | ✅ 构建成功后 `adb install -r`,无需确认 |
| 真机 dc513474 安装 | ❌ | 必须用户明说「安装」才装 |
| UI 回归脚本 | ❌ | `scripts/ui-regress.sh` |
| 签名 release 打包 | ❌(签名文件不在仓库) | ✅ 或走 CI |

## 构建

- Windows + JDK 17(Temurin)。Git Bash 用 `./gradlew :app:assembleDebug`;cmd 用 `gradlew.bat`。
- **已接回 signingConfigs**(2026-11-29):读取 `keystore.properties` → 环境变量,缺签名时打未签名包不中断。密钥文件在 `../calm-旧版备份/`,**绝不能入库**(CI 走 GitHub Actions Secrets)。流程见 `RELEASE.md`。
- 高频编译坑清单:`docs/rules/Calm-开发方案.md`(11+ 条);踩坑总集:`docs/rules/Calm-踩坑经验.md`。动手前先查这两个文件,不要重复踩。

## 本机环境约定(2026-12-02)

- **弱网下载一律用 aria2,但必须走 GUI 的 HTTP 接口**(2026-12-06 修订,替代旧的直接调 exe):
  本机已装 **aria2 GUI**(`C:\Users\LY\Tools\aria2-gui\`,aria2c v1.37.0 + pythonw 前端)。
  **禁止**自己 `Start-Process aria2c.exe` 或直接打 6800/jsonrpc 另起下载——那会占端口、且 GUI 看不到任务。

  **正确姿势(唯一入口)**:
  ```powershell
  curl -X POST http://127.0.0.1:6801/api/add -H "Content-Type: application/json" `
    -d '{"urls":"<URL>","dir":"D:\\下载","conn":8,"split":8,"min_split":"20M"}'
  # 返回 {"gids":["..."],"count":1}，GUI 最多 2 秒内显示进度条/速度/连接数/保存路径
  ```
  `dir`/`out`/`conn`/`split`/`min_split` 均可省略，省略则用 GUI 设置页默认值。

  **查任务状态**(只能读、不能下发):
  ```powershell
  # RPC 6800, token=aria2gui(PowerShell 的 ConvertTo-Json 处理数组参数有坑,建议用 python)
  python -c "import json,urllib.request as u; req=u.Request('http://127.0.0.1:6800/jsonrpc',data=json.dumps({'jsonrpc':'2.0','id':'q','method':'aria2.tellStopped','params':['token:aria2gui',0,20]}).encode(),headers={'Content-Type':'application/json'}); print(json.loads(u.urlopen(req,timeout=10).read()))"
  ```

  **架构事实**(2026-12-06 实测):`aria2c`(pid 变动)监听 **6800=JSON-RPC**(token `aria2gui`),
  `pythonw` 监听 **6801=/api/add**(GUI 后端),两者是同一实例、同一份任务列表。
  注意还有另一个无关进程 `C:\Game\mumu\...\aria2.exe`(MuMu 自带,端口 64852),**不要碰**。
  详细验证记录见 `docs/ops/Calm-aria2-GUI对接约定.md`。
- **本地模型目录分明**:每个模型独立 `OLLAMA_MODELS` 目录,互相隔离
  - `C:\AI\zibiancheng\qwen3-coder30b` —— **当前生效目录**,已合并 `qwen3-coder:30b` / `qwen3:14b` / `phi4:14b` 三个
  - `C:\AI\zibiancheng\qwen3-14b`、`phi4-14b` —— 原独立目录,blob 已复制进生效目录,留着作备份
  - 启动:`start-ollama-calm-autostart.bat`(已放进启动目录,带日志和健康检查,日志在 `C:\AI\zibiancheng\ollama-autostart.log`)
  - 注意:`OLLAMA_FLASH_ATTENTION` 必须为 0(该机 CUDA runner 在 FA=1 下会崩)
- **Ollama 版本**:0.40.19(2026-12-02 升级,旧版备份在 `C:\AI\zibiancheng\_backup_ollama_0.40.16`)。30B 升级后验证正常。
- **14B 踩坑结论(勿重蹈)**:`deepseek-r1:14b` 无论走 registry blob 还是 HF 原始 GGUF,在当前 Ollama 下**输出全乱码**
  (`tokenizer.ggml.pre = deepseek-r1-qwen` 新预分词器问题,见 Ollama Issue #8547),升级 0.40.19 未解决。
  完整 7 轮排查记录见 `scripts/model-bench-results.md`。**该模型已于 2026-12-06 删除**(确认输出仍是 `8888...` 乱码)。
- **qwen3 系列必须传 `think=false`**:默认思考模式会吃光 `num_predict`,实测 12 题里 4 题返回 0 字符。
  `/no_think` prompt 后缀在本机无效,必须用 API 参数。
- **模型能力实测结论**见 `docs/rules/AI-分工守则.md` #二 能力画像:等级是权限轴、能力画像另看一张表。
  30b 强在写测试(11/15)、phi4 强在代码理解(10/12);**找 bug 是全部本地模型的崩盘点**,只能交旗舰级。

## 设备与测试

- adb:`C:\Users\LY\AppData\Local\Android\Sdk\platform-tools\adb.exe`
- **MuMu 模拟器**(装在 `C:\Game\mumu\MuMuPlayer`):**端口会漂移,不要写死 16384**。
  文档长期写 16384,但实测常是 **16416**(instance-1),而且 `.nemu` 配置文件里仍写着 16384 —— **读配置也不可靠**。
  → **统一用 `scripts/mumu-adb.ps1` 自动发现**(从 MuMu 虚拟机进程的实际 LISTEN 端口反查,再校验 `get-state=device`):

  ```powershell
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts\mumu-adb.ps1          # 发现+连接,打印序列号
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts\mumu-adb.ps1 -Quiet    # 只输出序列号,供脚本调用
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts\mumu-adb.ps1 -Disconnect  # 断开全部模拟器连接
  ```

  UI 自动化可用(`input tap/swipe`、`uiautomator dump`)。
  **坐标坑(2026-12-06 实测)**:`screencap` 可能输出横屏 1920×1080,而 `wm size` 是竖屏 1080×1920、应用横屏渲染 ——
  按截图目测的坐标点 `input tap` **会全部落空**。**一律先 `uiautomator dump` 拿 bounds 再点,不要凭截图估坐标。**
- **真机 dc513474**:USB 常断连;ROM 禁止输入注入(input tap 报 SecurityException),只能截图 + `adb exec-out uiautomator dump /dev/tty`;logcat 某些参数组合会挂起,用 `timeout N` 包住。
- 一键迭代:`scripts/run-mumu.bat`——构建 → **自动发现并连 MuMu** → install → 启动 → 按 pid 过滤 logcat。加参数 `yt` 额外做代理 reverse(YouTube 测试)。
- 快速重装:`scripts/connect-mumu.bat`——只连+装+启动,不重新构建(调试时反复装省时间)。
- YouTube 测试需代理:`adb reverse tcp:7897 tcp:7897` + 模拟器内 `settings put global http_proxy 127.0.0.1:7897`(Clash 只绑 127.0.0.1 时的技巧);reverse 在 app force-stop 后失效,重测要重连。
- 安装节奏:**MuMu 默认装**(仅限 ZCode 本机会话)——构建成功后直接 `adb install -r` 到**自动发现到的设备**(不要写死 16384),无需用户确认;**真机 dc513474 必须用户明说「安装」才装**(USB 常断连,断连时构建完成留待重连再装)。

## 发布与纪律

- **本地每改完(单测全绿)即自动提交**;push 等用户明确指令。远端分叉已体检(2026-11-29):本地单模块 vs 远端多模块,远端已归档到 `remote-legacy` 分支。**禁止 force push**。
- **推送前必跑 `verify-gate.ps1 -All`**(含单测 + Android Lint),对齐 CI 的 `testDebugUnitTest` + `lintDebug` 两步。详见上节「Git 节奏」。
- push main 自动触发 GitHub Actions 构建;**对外分发必须发 GitHub Release**(Actions artifact 外人无法匿名下载)。
- **推送后必须查 CI 结果**:`gh run list --limit 1` 确认 `success`。**不要看到 `PUSH_EXIT=0` 就以为完事** —— 2026-12-06 就出现过推送成功但 CI 因 lint 失败(而且该问题已存在两天无人发现)。
- git push 后必须校验退出码,不能靠管道输出判断成败。
- 版本号政策见 `docs/rules/Calm-开发方案.md`(1.0 才是正式版,日常走 0.2.x 序列,不要随手 bump)。
- 发布话术模板:`docs/ops/通用发布提示词.md`。

## 分支说明

| 分支 | 说明 |
|---|---|
| `main` | 本地单模块实现(当前主线,95 个 Kotlin 文件 / 25687 行的 `com.example.calm`,2026-12-06 实测;单测 105 例) |
| `remote-legacy` | 远端旧的**多模块**架构(`com.calm.core.*`,v0.1.0~v0.3.0),已归档保留,不再开发 |
