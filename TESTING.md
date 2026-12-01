# 测试指南（TESTING.md）

> 项目有三层测试，**每层都有坑**，本文把踩过的都记下来，避免重复试错。

---

## 总览

| 层 | 命令 | 时长 | 需要设备 | 覆盖 |
|---|---|---|---|---|
| JVM 单元测试 | `./gradlew :app:testDebugUnitTest` | ~5s | ❌ | `BookParser`：TXT 编码/NUL/章节、EPUB spine、扩展名 |
| 设备测试 | `./gradlew :app:connectedDebugAndroidTest` | ~20s | ✅ | DOCX/PPTX 解析（依赖 Android `XmlPullParser`） |
| UI 回归 | `cd scripts && ./ui-regress.sh` | ~2min | ✅ | 主页、下载中心、文件管理、长按菜单、docx 阅读器（16 项断言） |

一键全量（构建 + 安装 + 单元测试 + UI 回归）：

```bash
cd calm/scripts && ./ui-regress.sh --all
```

---

## 1. JVM 单元测试

位置：`app/src/test/java/com/example/calm/`

样本文件在测试里**动态生成**（`ZipOutputStream` 拼最小 EPUB/DOCX），不依赖外部素材，CI 可直接跑。

**坑**：DOCX/PPTX 解析用到 `XmlPullParserFactory`，这是 **Android 运行时**实现，纯 JVM 环境没有——
所以这类用例必须放 `androidTest`，放 `test/` 会报「DOCX 解析失败」。

---

## 1.5 测试设备矩阵

| 设备 | 序列号 | 用途 | 分辨率 |
|---|---|---|---|
| MuMu 实例 1 |  | 主开发回归 | 1920x1080（横屏） |
| MuMu 实例 2 |  | 默认回归 + 真实网络 | 1080x2400 |
| **Android Studio AVD** |  | 快速迭代、坐标校准、崩溃定位 | 1080x2400（Pixel 7） |
| 真机 |  | 最终验收 | — |

**指定设备跑回归**：（/ 同样支持）。

**AVD（calm_api35）**：
- 镜像 API 35 x86_64，已预装到位（）
- 启动：
- 首次装 app 会弹通知权限， 已内置点掉 Allow 的自愈
- **大文件下载用 aria2 别用 curl**：（curl 单连接会被限速，实测 aria2 16 连接 5 分钟拉完 curl 30 分钟只涨 4MB 的文件）


## 1.5 测试设备矩阵

| 设备 | 序列号 | 用途 | 分辨率 |
|---|---|---|---|
| MuMu 实例 1 | `127.0.0.1:16384` | 主开发回归 | 1920x1080（横屏） |
| MuMu 实例 2 | `127.0.0.1:16416` | 默认回归 + 真实网络 | 1080x2400 |
| **Android Studio AVD** | `emulator-5558` | 快速迭代、坐标校准、崩溃定位 | 1080x2400（Pixel 7） |
| 真机 | `dc513474` | 最终验收 | — |

**指定设备跑回归**：`CALM_DEV=<序列号> ./scripts/ui-regress.sh`（`adb-ui.sh` / `crash-watch.sh` 同样支持）。

**AVD（calm_api35）**：
- 镜像 API 35 x86_64（`system-images/android-35/google_apis/x86_64`）
- 启动：`emulator.exe -avd calm_api35 -gpu swiftshader_indirect -no-audio -no-boot-anim`
- 首次装 app 会弹通知权限，`reset` 已内置点掉 Allow 的自愈
- **大文件下载用 aria2 别用 curl**：`aria2c -c -x16 -s16 -k1M`。curl 单连接会被限速（实测 30 分钟涨 4MB），aria2 16 连接 5 分钟拉完同一文件


## 2. 设备测试（connectedAndroidTest）

位置：`app/src/androidTest/java/com/example/calm/`

**坑（都踩过）**：

1. **跑完会卸载 app** —— Gradle 在测试结束后 uninstall，接着跑 UI 回归会报
   `Activity class does not exist`。跑完记得重新 `adb install -r`。
2. **缺 runner 会直接崩** —— `ClassNotFoundException: android.test.InstrumentationTestRunner`，
   必须在 `defaultConfig` 里写 `testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"`。

---

## 3. UI 回归

### 3.1 两个脚本

| 脚本 | 作用 |
|---|---|
| `calm/scripts/adb-ui.sh` | UI 操作原语：`tap / long / swipe / text / key / dump / find / has / wait / shot / start / stop`；加固原语 `tap_text / tap_desc / scroll_to / reset` |
| `calm/scripts/crash-watch.sh` | 崩溃监控：`--start` 记起点 → `--check` 查 FATAL/ANR 并打印堆栈，有崩溃 `exit 1`（已接入 `ui-regress.sh`） |
| `adb-ui.sh eval` / `jseval` | 对当前 WebView 执行 JS（debug 构建）：`eval "document.title"` 结果进 logcat `CalmDebug`；`jseval` 直接抓回 `result=xxx` |
| `calm/scripts/ui-regress.sh` | 组合断言；`--build` 先构建安装、`--unit` 先跑单元测试、`--all` 全量 |

`find` 支持精确匹配：`./adb-ui.sh find "=下载"`（不带 `=` 是正则匹配，容易命中「下载中」这类近似项）。

**加固原语（2026-11-30，优先用这些，别再手写坐标）**：
- `tap_text "=下载" 10`：等文本出现再点；**找不到直接 `exit 1`**，不会点空坐标。杜绝「点偏了却以为功能坏了」
- `tap_desc "下一章" 5`：按 `content-desc` 找图标按钮（返回/下一章/关闭 这类无文字按钮）
- `scroll_to "xx.epub" 8`：懒加载列表里向下滑动查找，返回坐标
- `reset`：连按返回直到回浏览器主页，兜底冷启动。**每段脚本开头都调一次**，消灭上次残留页面

**WebDebugBridge（P5 可观测性，debug 构建）**：uiautomator 看不见 WebView 内部 DOM，
用广播让它自己报告：`adb shell am broadcast -a com.example.calm.DEBUG_JS --es js "document.title"`，
结果进 `adb logcat -d -s CalmDebug`。用于断言 EPUB 正文长度/图片数/嗅探音频数等。
release 包不编译该桥（`BuildConfig.DEBUG` 门控）。

写新断言的模板：
```bash
"$UI" reset
"$CRASH" --start
"$UI" tap_text "=文件管理" 10
"$UI" tap_desc "更多" 5
"$CRASH" --check || echo "有崩溃"
```

### 3.2 坑清单

| 坑 | 现象 | 解法 |
|---|---|---|
| **长按不触发** | `input swipe x y x y 1500` 无反应 | MuMu 无独立触摸设备，必须用 `input motionevent DOWN x y; sleep 1.2; input motionevent UP x y`（已封装为 `adb-ui.sh long`） |
| **全盘权限弹窗挡 UI** | 新装 app 进文件管理弹「请授予全盘存储权限」，后续断言全挂 | 回归脚本开头自动执行 `cmd appops set com.example.calm MANAGE_EXTERNAL_STORAGE allow` |
| **更多抽屉只露上半部分** | 找不到「下载中心」 | 定位前先 `swipe 584 1000 584 500 400` 上滑展开 |
| **残留页面干扰** | 上次跑到一半停在阅读器，下次第一步就失败 | 脚本开头 `adb-ui.sh reset`（连按返回回主页，兜底冷启动） |
| **点偏当成功能 bug** | 按钮 x=1850 却点了 1683，以为「下一章」失效，排查 20 分钟 | 用 `tap_text`/`tap_desc`，不用硬编码坐标；坐标只在 AVD 固定分辨率下才可靠 |
| **崩溃被「找不到元素」掩盖** | app 挂了脚本继续跑，报的是元素缺失 | `crash-watch.sh --start` → 跑用例 → `--check`，崩溃直接 `exit 1` 带堆栈 |
| **子菜单展开后坐标全变** | 点「属性」点空 | 先收起子菜单，重新 dump 再定位 |
| **文件名被 UI 截断** | 列表里显示 `Calm-PPTX测试.p`，grep `.pptx` 匹配不到 | 用 `adb-ui.sh dump` 拿到完整 text 再判断，或按行号定位 |

### 3.3 断言覆盖

```
[1] 冷启动 → 主页搜索框
[2] 下载中心三个 Tab
[3] 文件管理 → 下载目录
[4] 长按文件 → 九项菜单（打开方式/复制/移动/重命名/多选/删除/压缩/属性/分享）
[5] 打开方式子菜单可展开
[6] 属性对话框（名称/位置/类型/大小）
[7] docx 用 Office 阅读器打开（顶栏显示文件名）
```

---

## 4. 手动冒烟清单（发版前）

- [ ] 冷启动进主页，地址栏能搜索
- [ ] 打开一个网页，正文正常显示（不出现「浏览器不受支持」占位页）
- [ ] 下载一个文件，完成后在下载中心可见
- [ ] 文件管理里打开一本 epub（进阅读器，**不**出现在书架）
- [ ] 打开 docx：标题、表格、列表排版正确
- [ ] 打开 pptx：逐页可滚动，图片正常
- [ ] 长按文件弹出九项菜单，属性对话框正常
- [ ] 油猴面板 →「市场」能拉到清单并安装脚本
- [ ] 打开漫画模式，双指缩放/双击放大可用
