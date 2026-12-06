# P0–P2 省钱执行方案（2026-12-05）

> 前提：WorkBuddy 账户只有 **2200 赠送积分**，未充值。目标不是极限压缩，而是「别糟蹋」。

---

## 一、先搞清楚钱花在哪（这条最重要）

### 1. 现有模型的实际倍率（来自 profile 的 `lastCatalog`）

| 模型 | 倍率 | 相对当前模型 | 备注 |
|---|---|---|---|
| **hy4flash-free** | **0.00** | **免费** | ⚠️ 促销至 **2026-12-31 23:59**（还剩 26 天） |
| hy4flash | 0.03 | 便宜 3.7× | |
| glm-5.3-flash / minimax-m3.1-flash / space-bunny | 0.08 | 便宜 1.4× | |
| **deepseek-v4.1-flash** | **0.11** | **当前会话在用** | 1M 上下文、原生多模态 |
| mimo-v2.6-pro | 0.13 | | |
| hy4std | 0.29 | | |
| step-5 | 0.33 | | |
| minimax-m4 | 0.35 | | 旗舰，办公/长程编码强 |
| deepseek-v4-pro | 0.51 | | |
| glm-5.4 / glm-5.3 | 0.69 | | 旗舰 |
| kimi-k2.8-preview | 0.77 | | |
| kimi-k3.1-pro | 0.97 | | |
| kimi-k3-1 | 1.62 | 最贵 | |

当前 `enabledModelIds` 只开了 4 个：`hy4flash-free`、`hy4flash`、`minimax-m4`、`deepseek-v4.1-flash`。

### 2. 真正的成本大头不是「输出字数」，是**每轮重读历史**

这个会话已经很长（几十轮工具输出 + 大段代码 + 日志）。**每一轮对话都要把全部历史重新过一遍**，
这部分开销和「我要写多少字」无关，和「历史有多长」正相关。

所以省钱的杠杆按大小排序是：

1. **换短会话**（每批新开一个 session）—— 收益最大
2. **把机械活派给免费模型**（hy4flash-free 0.00×）—— 直接归零
3. **减少工具调用的输出量**（少打印、多用精确路径）
4. 换更便宜的模型 —— 影响最小

### 3. 一个已经确认的硬约束（重要）

我查了 `@deepseek-ai/dsh-tool-subagent` 的策略实现：

> 子代理想用「和父会话不同的模型」，必须**会话在创建时**就记录过 `subagent/model-selection-policy`。
> 这个策略在 `agent/created` 时从父会话继承；**父会话没有策略 → 子代理只能用父会话同一个模型。**

当前 profile 里 `subagent-model-selection-settings` 是 `enabled: false`（默认值），
所以**本会话无法把活派给 hy4flash-free**。要启用，必须：

1. 把 `subagent-model-selection-settings` 的 `enabled` 设为 `true` 并写 `allowedModels`
2. **新开一个会话**（策略只对新建会话生效，不追溯）

也就是说：**省钱方案从下一批开始生效，不是现在这一轮。**

---

## 二、任务分级：哪些必须我（会花钱）做，哪些可以派给免费模型

判断标准照 `../rules/AI-分工守则.md`：需要「判断力」（找 bug、设计、跨文件决策）的不能派。

| 任务 | 判断力需求 | 能不能派给 0.00× 的模型 |
|---|---|---|
| **P0 多选修复** | 中（Composable 作用域、状态提升、`selectedFiles` 兜底） | 设计我来，**改代码可以派**（spec 够精确时） |
| P1.5 `RssSourceStore` / `ScriptMarket` 迁 `JsonListStore` | 低（纯机械，有现成范本） | ✅ **完全可派** |
| P1.5 `BookshelfStore` 迁 `JsonListStore` | 中（`replaceAll` 有进度合并逻辑） | 迁移骨架可派，合并逻辑我审 |
| P1 JS 迁 assets（13 个常量） | 搬运低 / **Context 传参中** | 搬运可派，4 处传参我定 |
| P2-a DASH 容器 | 中（依赖 + 工厂注册 + playable 集合） | 我做 |
| P2-b 软解一行 | 低（`enableDecoderFallback(true)`） | 我做（顺手） |
| P2-c 真机验证 | 高（需要设备 + 判断） | 我做 |

---

## 三、具体执行方案

### 步骤 0（一次性，5 分钟）：启用子代理模型策略

在 `cordis.patch.yml` 加：

```yaml
- id: subagent-model-selection-settings
  name: "@deepseek-ai/dsh-tool-subagent/model-selection-settings"
  config:
    enabled: true
    allowedModels:
      - provider: workbuddy
        model: hy4flash-free
      - provider: workbuddy
        model: deepseek-v4.1-flash
```

然后**重启 DSH + 新开会话**。之后子代理就能用 `hy4flash-free`（0.00×）。

> 也可以在 DSH 的 **Settings → Subagent** 里勾选（`ui-settings-subagent` 插件已加载），效果相同。

### 批次 1：P0 多选修复（本会话直接做，不新开）

理由：根因我已定位、上下文都在手上，重开反而更贵。

- 我在当前会话里完成 `FileManagerScreen.kt` 的改动（约 80 行）
- 不需要额外调研，直接改 → 编译 → MuMu 验证
- **预估成本：低**（1-2 轮工具调用 + 1 次编译）

### 批次 2：P1.5 Store 迁移（**新开短会话 + 免费模型**）

这是最省钱的一批：

- 新开一个会话，模型选 `hy4flash-free`（0.00×）
- 会话开头只给三份材料：`JsonListStore.kt`、一个现成范本（如 `ReaderMarks.kt`）、要改的文件
- 让它**只做 RssSourceStore 和 ScriptMarket**（这两个纯机械）
- `BookshelfStore` 的 `replaceAll` 进度合并逻辑**留给我**单独处理（或我写好那段贴给它）

**预估成本：接近 0 积分。**

### 批次 3：P1 JS 迁 assets（**分工**）

分两半：

- **我做设计**（在当前或新会话）：确认 13 个常量各自所在的函数能否拿到 `Context`
  - 已查清：`CalmWebViewContainer` 的 7 个里，5 个在 `createWebView(context, ...)` 内（有 context）；
    `injectInputHook(view)` 和 `pauseWebVideos(tab)` 没有 → 需要加 `context` 参数或用 `view.context`
  - `ResourceSnifferSheet` / `BatchImageGrabberSheet` / `WebReaderModeSheet` / `WebPageTranslator` 都是 Composable 内使用，有 `LocalContext`
- **搬运派给免费模型**：逐字节复制字符串 → 写 `assets/js/*.js`，这是纯机械、可 diff 校验

**关键校验**（必须做）：搬运后用脚本对比「原 Kotlin 字符串常量（去掉 `+` 与引号）」
与「新 js 文件内容」是否**逐字节相同**。这能防住转义被破坏。

已知风险点：`LINK_CAPTURE_HOOK_JS` 和 `LINK_SCAN_JS` 里含 `\$`（Kotlin 转义成 `$`），
搬运时**必须还原成单个 `$`**，否则正则语义变了。

### 批次 4：P2 DASH + 软解（我直接做，改动很小）

- `app/build.gradle.kts` 加一行 `media3-exoplayer-dash`
- 播放器里注册 `DashMediaSource.Factory`
- `FileTypes.playable` 并回 `mpd`，补 `FileTypesTest` 断言
- `DefaultRenderersFactory.setEnableDecoderFallback(true)` 一行（软解回退）

**估计总改动 < 30 行**，一轮就能搞定。真机验证另算。

---

## 四、成本预算（按 2200 积分估算）

| 批次 | 模型 | 预估积分 | 说明 |
|---|---|---|---|
| 步骤 0 配置 | 当前会话 | 极少 | 一次编辑 + 重启 |
| 批次 1 P0 多选 | deepseek-v4.1-flash（0.11×） | 中 | 本会话历史长，是主要开销 |
| 批次 2 Store 迁移 | **hy4flash-free（0.00×）** | **≈0** | 新会话，材料精简 |
| 批次 3 JS 搬运 | **hy4flash-free（0.00×）** | **≈0** | 搬运部分 |
| 批次 3 JS 设计 | deepseek-v4.1-flash | 低 | 只处理 Context 传参 |
| 批次 4 DASH+软解 | deepseek-v4.1-flash | 低 | 改动 < 30 行 |
| 各批验证（编译/测试） | 不花模型积分 | 0 | 本地 gradle |

**核心结论：把「机械搬运」全部塞给 hy4flash-free，2200 积分足够走完 P0–P2 还有余量。**
真正花钱的只有「判断力」部分，而那部分总量不大。

---

## 五、三条省钱纪律（本轮学到的）

1. **不要在这个长会话里继续堆工作**。历史越长，每轮越贵。一批做完就收尾，新批新会话。
2. **能派就派**：`hy4flash-free` 在 2026-12-31 前是 0.00×，纯机械活没有任何理由自己写。
   但它只能执行明确指令——**spec 必须写死在 prompt 里**（文件路径、精确改哪一段、验收命令）。
3. **少打印**：工具输出（尤其 `uiautomator dump`、`git diff`、长日志）都会进上下文。
   用 `Select-Object -Last N`、`head -n`、精确 grep 代替全量输出。

---

## 六、需要你决定

1. 是否按「步骤 0 启用子代理策略 → 重启 → 新会话」走？这是省钱的开关。
2. 批次 1（P0 多选）**现在这个会话做**，还是也等新会话？
   - 现在做：我脑子里的定位还热，但会吃本会话的长历史
   - 等新会话：要重新接上下文（也存在新会话重新读代码的成本）
   - **建议：现在做**，因为根因已定位、改动集中在 1 个文件，重开反而要重新读一遍 `FileManagerScreen.kt`（1500 行）

*依据：profile 的 `lastCatalog` 倍率表、`dsh-tool-subagent` 的策略实现、`FileManagerScreen.kt` 的实际结构。*
