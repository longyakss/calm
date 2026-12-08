# 补测记录：downloader 第一批（SegmentCodec / MetalinkParser）

> 2026-12-08。起因：架构复审实测发现 `downloader`（3322 行）与 `media`（2970 行）单测为 **0**，
> 而这两块正是下载/播放这类数据安全相关逻辑，改动只能靠上设备手测。
> 本批只挑**不依赖 Android、可直接 JVM 单测**的纯逻辑，不动业务代码结构。

---

## 一、选目标的方法

沿用 `Calm-补测记录-BookParser.md` 的筛法：不挑行数最多的，按三个条件筛——

| 条件 | 说明 |
|---|---|
| 收益 | 逻辑分支多、失败后果重（下错段、写坏文件、选错镜像） |
| 可测 | 不依赖 `Context` / OkHttp / Android 框架，测试能在 JVM 上跑、几秒出结果 |
| 稳定 | 行为是确定的契约，不是 UI 细节，不会因改样式就红 |

按这三条，本批选中两个：

| 目标 | 为什么值得测 |
|---|---|
| `downloader/Segments.kt` `SegmentCodec` | 分段布局错了就是写坏文件（段首尾相接、余数分配、段数策略） |
| `downloader/Metalink.kt` `MetalinkParser` | 镜像排序错 → 用到最慢/失效的源；解析宽松过度 → 写出无名文件 |

`media` 那批（`VideoQualityPolicy` / `PlaybackDiagnostics` / `PiPControls` / `VideoQualityPolicy`）
目前大量依赖 `Context`、`SharedPreferences`、`MediaCodec`，需要先做可测性重构，留到下一批。

---

## 二、做了什么

**新增测试**

| 文件 | 用例数 | 锁住的行为 |
|---|---|---|
| `app/src/test/.../downloader/SegmentsTest.kt` | 12 | 布局无缝无重叠且拼回等于文件长度；余数给前几段；整除时每段相等；`encode`/`decode` 往返；`decode` 按 index 排序；坏 JSON / 缺字段返回 null；段数策略（每段 ≥2MB、上限 8、至少 1、非正数给 1）；`remaining` 计算 |
| `app/src/test/.../downloader/MetalinkParserTest.kt` | 12 | 按 priority 升序、缺省 priority 视为最低；size / sha-256 保留，缺失给默认；只收 http(s)；无 URL 的文件丢弃；重复 URL 去重；多文件保序；坏 XML / 空 XML / 无可用文件返回 null；缺 name 整份不可用；URL 两端空白被去除 |

**顺带修了一个真实缺陷**

`SegmentCodec.planLayout(total, count)` 在 `count > total` 时会切出**长度 ≤ 0 的分段**
（`len = 0` 时 `end = start - 1`）。`segmentCountFor()` 正常不会给出这种组合，
但这是数据相关的隐含前提——一旦调用方换了段数策略就是越界读写。

- 修法：段数收敛到 `1..total`。
- 测试先红后绿：`planLayout_countLargerThanTotal_neverProducesNonPositiveLength` 在修前失败
  （`total=1 1: 长度必须为正`），修后通过。

---

## 三、red-green 自证

按 `Calm-RedGreen自证约定.md`，改坏两处实现，确认对应用例变红（临时改动，已还原）：

| 注入 | 改动 | 变红的用例 |
|---|---|---|
| B1 | `segmentCountFor` 的段数上限 8 → 9 | `SegmentsTest.segmentCountFor_respectsMinSizeAndCap` |
| B2 | `MetalinkParser` 的镜像排序 `sortedBy` → `sortedByDescending` | `MetalinkParserTest.parse_sortsUrlsByPriorityAscending`、`parse_missingPriority_treatedAsLowest` |

---

## 四、结果

| 指标 | 前 | 后 |
|---|---|---|
| 单测总数 | 161 | **185**（+24） |
| 测试类 | 18 | 20 |
| `downloader` 单测 | 0 | 24 例 |
| 整套单测本地耗时 | — | 约 6 秒 |

---

## 五、第二批：文件名截断（2026-12-08 续）

设备回归时发现 YouTube 下载的文件名是 `…(O_144p.mp4`。顺着查到根因在 `core/FileTypes.sanitizeName`：

- 原实现 `raw.replace(非法字符).take(maxLen)`，两个问题：
  1. `take()` 按 **UTF-16 单元**切：遇到 emoji 会切出半个代理对（乱码文件名），中文也只算一半长度；
  2. 切点**无视括号**：`…(4K Remaster)` 被切成 `…(4K Remas` 再 `trim('_',' ')`，尾部没被去掉，
     后面再接 `_144p` 就成了 `…(O_144p` 这种半截括号名。
- 修法：新增 `truncateSafely`——按码点截断 → 回退到最近词边界（后半个窗口内）→ 丢弃未配对括号之后的部分。
- 这个函数的 5 个调用方（YouTube / B 站 / 网页另存 / 抓图打包 / WebView 下载）全部受益。

**测试**：`FileTypesTest` 新增 7 例：半截括号、词边界、中文按码点、emoji 不切坏、短串原样返回、
方括号与全角括号同样补齐、`sanitizeName` 走同一路径。

**设备实测**（MuMu，YouTube 经代理，同一视频同一档 144p）：

| | 文件名 |
|---|---|
| 修前 | `Rick_Astley_-_Never_Gonna_Give_You_Up_(O_144p.mp4` |
| 修后 | `Rick_Astley_-_Never_Gonna_Give_You_Up_144p.mp4` |

两份文件字节数一致（5,493,822），轨道齐全（`avc1` + `mp4a`），只是命名不同。
代价是括号里的内容被整体丢弃——这是「宁可不写，也不写半截」的取舍。

---

## 六、结果（含第二批）

| 指标 | 前 | 后 |
|---|---|---|
| 单测总数 | 161 | **192**（+31） |
| 测试类 | 18 | 20 |
| `downloader` 单测 | 0 | 24 例 |
| 整套单测本地耗时 | — | 约 6 秒 |

---

## 七、下一批

1. `media`：先做可测性重构（把 `SharedPreferences` / `Context` 抽成参数），再测
   `VideoQualityPolicy.apply/modeOf`、`PlaybackDiagnostics.diagnose` 的错误分类、`PiPControls` 的动作映射。
2. `downloader`：`YouTubeResolver` 的清晰度筛选、`BilibiliResolver.bvidFrom`、`DownloadSpeedLimit` 的令牌计算。
3. 落盘目录统一（B 站 `视频/` vs YouTube `Videos/`），见 ARCHITECTURE 已知问题 #10。
