# 批次 3 Spec：12 个 JS 常量迁移到 assets/js

> **给执行者**：你是 `hy4flash-free`。**严格按本文档执行，不要自行设计、不要动本文没提的文件、不要 git 操作。**
> 仓库：`C:\Users\LY\Documents\Zcode\4. Calm\calm`

---

## 0. 背景（读完就懂）

项目里有一批 JS 脚本以 Kotlin 字符串常量的形式硬编码，形如：

```kotlin
private const val VIDEO_POLL_JS =
    "javascript:(function(){" +
        "var vs=document.querySelectorAll('video');" +
        ...
        "})();"
```

问题：JS 里的 `\s` `\d` `"` `'` 全要额外转义，改一个字符很容易破坏正则；Kotlin 文件被撑大；没法用编辑器/`node` 单独校验。

已有工具 `core/Assets.kt`：

```kotlin
object Assets {
    fun loadJs(context: Context, name: String): String =
        context.assets.open("js/$name").bufferedReader(Charsets.UTF_8).use { it.readText() }
}
```

它返回**纯 JS 源码，不含 `javascript:` 前缀**。`assets/js/` 目录已存在（里面已有 `epub_image_fallback.js`）。

**本次任务**：把 12 个常量搬进 `assets/js/*.js`，代码改为运行时读取。

---

## ⚠️ 三个必须理解的技术要点（不看你一定改错）

### 要点 1：`javascript:` 前缀必须由调用方补

`Assets.loadJs` 返回的**不含** `javascript:` 前缀。而 `WebView.evaluateJavascript()` **不需要**前缀（它直接执行 JS），
只有 `WebView.loadUrl()` **需要**前缀。

原代码里 12 个常量**全部带 `javascript:` 前缀**，但用法分两种：

| 用法 | 是否需要前缀 | 涉及的常量 |
|---|---|---|
| `evaluateJavascript(X_JS)` | ❌ 不要前缀 | 除 `INPUT_HOOK_JS` 外全部 |
| `loadUrl(INPUT_HOOK_JS)` | ✅ 要前缀 | 仅 `INPUT_HOOK_JS` |

**已实测确认**：`evaluateJavascript("javascript:...")` 也能跑（WebView 会忽略前缀），
但为了语义清晰，本 spec 统一规定：

- **assets 里存纯 JS（无前缀）**
- `evaluateJavascript` 直接传
- `loadUrl` 的调用方自己拼 `"javascript:" + Assets.loadJs(...)`

### 要点 2：必须缓存，否则性能倒退

`VIDEO_POLL_JS` 是**每 2 秒读一次**的轮询脚本。如果每次都 `loadJs` 读一次 assets 文件，等于每 2 秒一次磁盘 IO。

**解法**：在 `core/Assets.kt` 里加一个带缓存的函数（这是**唯一允许改动 `Assets.kt` 的地方**，且是纯新增）：

```kotlin
fun loadJs(context: Context, name: String): String = ...（原有，不改）

/** 带缓存版本：同一进程内同名脚本只读一次（供轮询等高频调用） */
private val cache = java.util.concurrent.ConcurrentHashMap<String, String>()

fun loadJsCached(context: Context, name: String): String =
    cache.getOrPut(name) { loadJs(context, name) }
```

### 要点 3：`\$` 必须保持是 `\$`

原 Kotlin 字符串里写的是 `"\\$"`，它表示**两个字符**：`\` 和 `$`，即 JS 正则里的字面 `$`。

**已经为你生成好的 assets 文件里已经是对的**，你不要手动改这些文件。
涉及这一点的只有一个：`link_capture_hook.js` 里的正则 `(\?|#|\$)`。

---

## 1. 已为你准备好的 12 个文件（**直接复制，不要改内容**）

源目录：`specs/_jsgen/`（我生成的，已验证语法形态）

| 常量名 | 目标文件 | 大小 |
|---|---|---|
| `GM_MENU_SHIM_JS` | `assets/js/gm_menu_shim.js` | 311 B |
| `INPUT_HOOK_JS` | `assets/js/input_hook.js` | 256 B |
| `LINK_CAPTURE_HOOK_JS` | `assets/js/link_capture_hook.js` | 847 B |
| `VIDEO_HOOK_JS` | `assets/js/video_hook.js` | 405 B |
| `TEXT_SELECTION_HOOK_JS` | `assets/js/text_selection_hook.js` | 366 B |
| `PAUSE_VIDEOS_JS` | `assets/js/pause_videos.js` | 166 B |
| `VIDEO_POLL_JS` | `assets/js/video_poll.js` | 177 B |
| `LINK_SCAN_JS` | `assets/js/link_scan.js` | 651 B |
| `IMAGE_SCAN_JS` | `assets/js/image_scan.js` | 521 B |
| `TRANSLATE_COLLECT_JS` | `assets/js/translate_collect.js` | 292 B |
| `TRANSLATE_RESTORE_JS` | `assets/js/translate_restore.js` | 92 B |
| `READER_EXTRACT_JS` | `assets/js/reader_extract.js` | 1233 B |

**执行第一步**（一条命令把 12 个文件复制到位）：

```powershell
Copy-Item "C:\Users\LY\Documents\Zcode\4. Calm\calm\specs\_jsgen\*.js" "C:\Users\LY\Documents\Zcode\4. Calm\calm\app\src\main\assets\js\" -Force
Get-ChildItem "C:\Users\LY\Documents\Zcode\4. Calm\calm\app\src\main\assets\js\" | Select-Object Name,Length
```

期望输出包含 13 个文件（12 个新的 + 原有的 `epub_image_fallback.js`）。

---

## 2. 逐文件改动

### 2.1 `core/Assets.kt` —— 新增缓存函数

在 `object Assets { ... }` 内部**追加**（不要动原有的 `loadJs`）：

```kotlin
    /** 带缓存版本：同一进程内同名脚本只读一次（供轮询等高频调用） */
    private val cache = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun loadJsCached(context: Context, name: String): String =
        cache.getOrPut(name) { loadJs(context, name) }
```

---

### 2.2 `browser/CalmWebViewContainer.kt` —— 7 个常量

**这个文件有 7 个，全部删除常量声明，改为调用时读取。**

#### 删除清单（按行号从大到小删，避免行号漂移）

| 常量 | 原行号 | 目标 assets |
|---|---|---|
| `VIDEO_POLL_JS` | 906-915 | `video_poll.js` |
| `PAUSE_VIDEOS_JS` | 898-904 | `pause_videos.js` |
| `TEXT_SELECTION_HOOK_JS` | 882-896 | `text_selection_hook.js` |
| `VIDEO_HOOK_JS` | 866-881 | `video_hook.js` |
| `LINK_CAPTURE_HOOK_JS` | 842-864 | `link_capture_hook.js` |
| `INPUT_HOOK_JS` | 787-796 | `input_hook.js` |
| `GM_MENU_SHIM_JS` | 756-766 | `gm_menu_shim.js` |

> 行号是**改动前**的。请用「查找常量名」定位，别死记行号。
> 注意 `TEXT_SELECTION_HOOK_JS` 的 KDoc 和声明在**同一行**：
> `/** 划词监听：... */private const val TEXT_SELECTION_HOOK_JS =`
> 删的时候**整行一起删**。

#### 调用点改动（5 处，逐个改）

**① `GM_MENU_SHIM_JS`（约 L650，在 `createWebView` 内）**

```kotlin
// 改前
runCatching { view.evaluateJavascript(GM_MENU_SHIM_JS + script.code, null) }

// 改后（context 是 createWebView 的参数，直接用）
runCatching {
    view.evaluateJavascript(Assets.loadJsCached(context, "gm_menu_shim.js") + script.code, null)
}
```

**② `TEXT_SELECTION_HOOK_JS`（约 L629）**

```kotlin
// 改前
view.evaluateJavascript(TEXT_SELECTION_HOOK_JS, null)
// 改后
view.evaluateJavascript(Assets.loadJsCached(context, "text_selection_hook.js"), null)
```

**③ `LINK_CAPTURE_HOOK_JS`（约 L635）**

```kotlin
// 改前
view.evaluateJavascript(LINK_CAPTURE_HOOK_JS, null)
// 改后
view.evaluateJavascript(Assets.loadJsCached(context, "link_capture_hook.js"), null)
```

**④ `VIDEO_HOOK_JS`（约 L638）**

```kotlin
// 改前
view.evaluateJavascript(VIDEO_HOOK_JS, null)
// 改后
view.evaluateJavascript(Assets.loadJsCached(context, "video_hook.js"), null)
```

**⑤ `INPUT_HOOK_JS`（约 L799，在 `injectInputHook(view: WebView)` 内）**

这个函数**没有 context 参数**，用 `view.context`：

```kotlin
// 改前
private fun injectInputHook(view: WebView) {
    view.loadUrl(INPUT_HOOK_JS)
}

// 改后（注意 loadUrl 要 javascript: 前缀）
private fun injectInputHook(view: WebView) {
    view.loadUrl("javascript:" + Assets.loadJsCached(view.context, "input_hook.js"))
}
```

**⑥ `VIDEO_POLL_JS`（约 L231，在 `CalmWebViewContainer` Composable 内）**

```kotlin
// 改前
pollWeb.evaluateJavascript(VIDEO_POLL_JS) { json -> ... }
// 改后（context 是 Composable 里的 LocalContext，已在作用域内）
pollWeb.evaluateJavascript(Assets.loadJsCached(context, "video_poll.js")) { json -> ... }
```

**⑦ `PAUSE_VIDEOS_JS`（约 L1343，在 `pauseWebVideos(tab: BrowserTab)` 内）**

这个函数**没有 context 参数**，也没有 webView 保证。改成用 `tab.webView` 的 context：

```kotlin
// 改前
fun pauseWebVideos(tab: BrowserTab) {
    tab.webView?.evaluateJavascript(PAUSE_VIDEOS_JS) { n ->
    }
}

// 改后
fun pauseWebVideos(tab: BrowserTab) {
    val web = tab.webView ?: return
    web.evaluateJavascript(Assets.loadJsCached(web.context, "pause_videos.js")) { n ->
    }
}
```

> ⚠️ 注意：改后 `tab.webView` 为 null 时**直接 return**，与原逻辑（`?.` 空安全）等价。

#### import

文件顶部加：

```kotlin
import com.example.calm.core.Assets
```

---

### 2.3 `browser/ResourceSnifferSheet.kt` —— 1 个：`LINK_SCAN_JS`

- 删除常量（约 L799-816，含 KDoc）
- 改调用点（约 L129，在 `fun scanPageLinks()` 内，这是 Composable 里的局部函数，`context` 在作用域内）：

```kotlin
// 改前
webView.evaluateJavascript(LINK_SCAN_JS) { json ->
// 改后
webView.evaluateJavascript(Assets.loadJsCached(context, "link_scan.js")) { json ->
```

- import：`import com.example.calm.core.Assets`

---

### 2.4 `plugins/BatchImageGrabberSheet.kt` —— 1 个：`IMAGE_SCAN_JS`

⚠️ **注意**：这个常量是 `internal`（不是 `private`），且被 `WebComicModeSheet.kt` 引用。

- 删除常量声明（约 L52-65）
- 改调用点（约 L93，在 `fun BatchImageGrabberSheet(...)` Composable 内）：

```kotlin
// 改前
webView.evaluateJavascript(IMAGE_SCAN_JS) { json ->
// 改后
webView.evaluateJavascript(Assets.loadJsCached(context, "image_scan.js")) { json ->
```

- import：`import com.example.calm.core.Assets`

---

### 2.5 `plugins/WebComicModeSheet.kt` —— 别名字量

现状（约 L38）：

```kotlin
private const val COMIC_SCAN_JS = IMAGE_SCAN_JS
```

`IMAGE_SCAN_JS` 已被删除，所以这里也要改。

**改动**：删掉 `COMIC_SCAN_JS` 声明，改调用点（约 L68）：

```kotlin
// 改前
webView.evaluateJavascript(COMIC_SCAN_JS) { json ->
// 改后（漫画扫图与抓图用的是同一个脚本）
webView.evaluateJavascript(Assets.loadJsCached(context, "image_scan.js")) { json ->
```

- 如果文件里 `import com.example.calm.plugins.BatchImageGrabberSheet.IMAGE_SCAN_JS` 之类存在，删掉该 import
- 加 `import com.example.calm.core.Assets`

---

### 2.6 `plugins/WebPageTranslator.kt` —— 2 个

- 删除 `TRANSLATE_COLLECT_JS`（约 L91-101）
- 删除 `TRANSLATE_RESTORE_JS`（约 L130-132）
- 改调用点：

```kotlin
// 约 L162
webView.evaluateJavascript(TRANSLATE_COLLECT_JS) { json ->
// ↓
webView.evaluateJavascript(Assets.loadJsCached(context, "translate_collect.js")) { json ->

// 约 L191
tab?.webView?.evaluateJavascript(TRANSLATE_RESTORE_JS, null)
// ↓
tab?.webView?.let {
    it.evaluateJavascript(Assets.loadJsCached(it.context, "translate_restore.js"), null)
}
```

> 第二处原来用 `?.` 链式调用，改后要保证 `context` 可取 → 用 `it.context`（来自 webView）。

- import：`import com.example.calm.core.Assets`

---

### 2.7 `plugins/WebReaderModeSheet.kt` —— 1 个：`READER_EXTRACT_JS`

- 删除常量（约 L29-45）
- 改调用点（约 L77）：

```kotlin
webView.evaluateJavascript(READER_EXTRACT_JS) { json ->
// ↓
webView.evaluateJavascript(Assets.loadJsCached(context, "reader_extract.js")) { json ->
```

- import：`import com.example.calm.core.Assets`

---

## 3. 验证（**必须做，按顺序**）

### 3.1 编译

```powershell
cd "C:\Users\LY\Documents\Zcode\4. Calm\calm"
.\gradlew.bat :app:compileDebugKotlin --console=plain
```

期望 `BUILD SUCCESSFUL`。

### 3.2 单测

```powershell
.\gradlew.bat :app:testDebugUnitTest --console=plain
```

期望 `BUILD SUCCESSFUL`，`tests=77 failures=0`。

### 3.3 确认常量已全部删除

```powershell
cd "C:\Users\LY\Documents\Zcode\4. Calm\calm"
Select-String -Path "app\src\main\java\com\example\calm\**\*.kt" -Pattern "const val (GM_MENU_SHIM_JS|INPUT_HOOK_JS|LINK_CAPTURE_HOOK_JS|VIDEO_HOOK_JS|TEXT_SELECTION_HOOK_JS|PAUSE_VIDEOS_JS|VIDEO_POLL_JS|LINK_SCAN_JS|IMAGE_SCAN_JS|COMIC_SCAN_JS|TRANSLATE_COLLECT_JS|TRANSLATE_RESTORE_JS|READER_EXTRACT_JS)"
```

**期望：无输出。** 有输出就是没删干净。

### 3.4 确认 13 个 assets 都在

```powershell
Get-ChildItem "app\src\main\assets\js" | Select-Object Name,Length
```

期望 13 个文件（12 + `epub_image_fallback.js`），每个都 > 0 字节。

### 3.5 确认新调用点数量

```powershell
Select-String -Path "app\src\main\java\com\example\calm\**\*.kt" -Pattern "loadJsCached" | Measure-Object
```

期望 **13 处**（12 个常量 + `Assets.kt` 里的定义本身算 1 处定义，调用应是 12 处）。
精确来说：`Assets.kt` 里 1 处定义 + 12 处调用 = 13。

---

## 4. 自查清单（逐条在报告里回答）

- [ ] `assets/js/` 下有 13 个文件，12 个新的都是我从 `specs/_jsgen/` 复制的，**内容一字未改**
- [ ] `Assets.kt` 只**新增**了 `loadJsCached` 和 `cache`，原有 `loadJs` 未动
- [ ] 13 个 Kotlin 常量声明全部删除（3.3 命令无输出）
- [ ] `INPUT_HOOK_JS` 的调用点用了 `"javascript:" +` 前缀（因为走 `loadUrl`）
- [ ] 其余 11 处**没有**加 `javascript:` 前缀（走 `evaluateJavascript`）
- [ ] `injectInputHook` 用 `view.context`
- [ ] `pauseWebVideos` 用 `web.context`，且 null 时先 return
- [ ] `WebComicModeSheet` 的 `COMIC_SCAN_JS` 别名已删，改为直接读 `image_scan.js`
- [ ] 没有新增任何依赖库
- [ ] 没有改 `VideoPlayPolicy` / `AdBlockManager` / `BrowserTab` 等无关代码

---

## 5. 报告格式（严格按此输出）

```
【assets 复制】
app/src/main/assets/js/ 文件数：__
【Assets.kt】
新增内容：loadJsCached + cache
【常量删除】
13 个常量残留检查：无输出 / 有残留（列出）
【调用点】
loadJsCached 调用数：__
INPUT_HOOK_JS 是否加了 javascript: 前缀：是/否
【编译】
compileDebugKotlin：BUILD SUCCESSFUL / 失败（贴错误）
testDebugUnitTest：tests=__ failures=__
【自查清单】
逐条 通过/不通过
```

---

## 6. 禁止事项（违反即返工）

1. **不许修改 `specs/_jsgen/` 里任何文件的内容**，只许复制
2. **不许手工「修」js 文件里的转义**（`\$` 就是这样，是对的）
3. **不许给 `evaluateJavascript` 的调用加 `javascript:` 前缀**（只有 `loadUrl` 需要）
4. **不许改 `Assets.kt` 里的 `loadJs` 原实现**
5. **不许改 `core/JsonListStore.kt` / `core/FileTypes.kt` / `core/StorageDirs.kt`**
6. **不许 git commit / git push**
7. **不许新增依赖**
8. 除本文列的 7 个文件外，**不许动其他 Kotlin 文件**

---

## 7. 如果卡住了

出现以下情况**立刻停下报告，不要猜**：

- 编译报「找不到 `context`」→ 说明那个位置拿不到 Context，把**文件:行号 + 报错原文**发回来
- 编译报「`Assets` 未解析」→ 检查 import 是否加了
- 单测数量不是 77 → 说明你动了别的文件

我会根据你的报告补 spec。**不要自己编造一个「能编译的方案」。**
