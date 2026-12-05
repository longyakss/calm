# Calm RSS 与开源 RSS 阅读器对照分析（2026-12-06）

> 对照对象：ReadYou、FeedFlow、FeedMe、Dox Reader 等主流开源/成熟 RSS 阅读器。
> 结论先行：**Calm 的 RSS 是一个「能拉能看」的最小实现，缺的是「状态管理」这一整层。**
> 解析器也偏弱，但对普通订阅源够用；真正的体验差距在状态与存储。
> 状态：只分析，暂不做。

---

## 一、Calm RSS 现在有什么

| 能力 | 实现 | 位置 |
|---|---|---|
| 订阅源管理 | 裸 URL 列表，DataStore 存，只能增删 | `RssSourceStore` `:70-100` |
| 拉取 | OkHttp + XmlPullParser | `fetchFeed` `:525` |
| 解析 | RSS 2.0 item + Atom entry | `parseFeedXml` `:566` |
| 多实例容错 | 拉失败时换 RSSHub 公共实例重试 | `fetchFeedWithFallback` `:540` |
| RSSHub 路由向导 | 有 | `RssHubRoutes.kt` |
| 阅读 | 复用 `UnifiedTextReaderView` | `:174` |
| 编码探测 | UTF-8 BOM / 严格 UTF-8 / GB18030 | `detectCharset` `:555` |

---

## 二、与开源 RSS 的差距（按严重度）

### 🔴 第一档：缺失的核心功能（不是优化，是「没有」）

| # | 缺失 | 开源怎么做 | Calm 现状 | 影响 |
|---|---|---|---|---|
| **G1** | **已读/未读状态** | 本地存已读集合，列表区分显示，角标计数 | **完全没有**。每次刷新全是「未读」 | 用户无法判断哪些看过，订阅多了根本没法用 |
| **G2** | **文章持久化** | 拉到的文章存数据库，离线可读 | **只存在内存 `items`**，切走页面就没了 | 没网就是空列表；每次进 RSS 都要重拉 |
| **G3** | **订阅源名称** | 存 feed 的标题+图标，不是 URL | **只能显示 URL 前 24 字符**（`:233`） | 多个源全是 `feeds.example.com/...`，分不清 |
| **G4** | **OPML 导入导出** | 标配 | 没有 | 换机器/换阅读器搬不走，几十个源要手输 |
| **G5** | **未读计数角标** | 每个源显示「12」 | 没有 | 不知道哪个源有新内容，只能一个个点 |
| **G6** | **收藏/稍后读** | 星标标记 | 没有 | 看到好文章存不下来 |

> **这六条是「RSS 阅读器」的基本盘。** Calm 现在更像「网页片段查看器」。
> 其中 **G1 + G2 是必须补的**，其余可以后补。

### 🟡 第二档：解析器质量问题

| # | 问题 | 位置 | 具体表现 |
|---|---|---|---|
| **P1** | **`safeText` 用 `parser.next()` 暴力取文本** | `:632-637` | 跳过子元素但可能吞掉结构；嵌套标签下会取错文本 |
| **P2** | **不处理 `<link>` 的 rel/type 属性** | `:596-602` | Atom 里 `<link rel="alternate">` 与 `<link rel="enclosure">`（播客音频）混在一起，可能取到音频地址当文章链接 |
| **P3** | **不处理 `guid` / `id`** | 无 | 无法去重；同一篇文章换 URL 会重复出现 |
| **P4** | **`stripHtml` 粗暴**：所有标签替换成 `\n` | `:640-651` | `<b>粗</b>体` 变成三行；行内链接把句子断开；`&mdash;` `&#8212;` 等数字实体不解析 |
| **P5** | **不解析 CDATA 中的 HTML 结构** | 同上 | 富文本正文变成一行行的碎句 |
| **P6** | **无 `dc:creator` / `author`** | 无 | 不显示作者 |
| **P7** | **无附件/enclosure** | 无 | 播客类源无法播放音频 |
| **P8** | **无分页/条数上限** | 无 | 大 feed 一次全解析，可能卡顿 |
| **P9** | **`fetchFeed` 吞掉所有异常返回空列表** | `:525-534` | 分不清「网络失败」和「没有文章」，违反项目防御性设计第 1 条（失败可见） |

### 🟢 第三档：体验优化

| # | 项 | 说明 |
|---|---|---|
| U1 | 全文抓取（full-text fetch） | feed 只给摘要时，点开抓原文。Calm 可复用 `reader_extract.js` |
| U2 | 后台自动刷新 | 复用 `WorkManager`（已有 `BackupSync` 先例） |
| U3 | 搜索/过滤 | 关键字过滤、已读隐藏 |
| U4 | 分组/文件夹 | 源多时分类 |
| U5 | 阅读进度 | 长文断点续读 |
| U6 | 分享/导出单篇 | — |

---

## 三、解析器该不该换库

| 选项 | 评价 |
|---|---|
| **继续用 XmlPullParser 手写** | ✅ 无依赖、体积零；需补齐 P1~P7 |
| **`com.prof18.rssparser:rssparser`**（FeedFlow 用的） | 成熟 Kotlin 库，RSS/Atom/JSON Feed 全覆盖，自动处理 CDATA、日期、附件；**+约 200KB** |
| **`kikiriki` / ROME** | 老牌但偏 JVM，Android 上体积大 |
| **AndroidX `feed` 库** | 已废弃，不要用 |

**建议**：**继续手写，但按 P1~P7 重写解析逻辑**。
理由：① 体积零 ② 当前解析器问题是「没写完」而非「写错了」，重写比换库更可控
③ RSS 格式二十年没变，手写解析器维护成本低。若时间紧可考虑 `rssparser`。

---

## 四、该怎么改（分三批）

### 第 1 批 · 补齐基本盘（**这是「能不能用」的问题**）

**1.1 新增 Room 表（RSS 文章持久化）**

```kotlin
@Entity(tableName = "rss_articles")
data class RssArticleEntity(
    @PrimaryKey val guid: String,      // guid/id，缺则用 link 的哈希
    val feedUrl: String,
    val title: String,
    val link: String,
    val author: String,
    val pubDate: Long,                 // 统一解析成时间戳
    val summary: String,
    val content: String,
    val isRead: Boolean,
    val isStarred: Boolean,
    val fetchedAt: Long
)
```

> ⚠️ **注意**：项目现有 Room 只有 `DownloadDatabase`（v6）。
> RSS 建议**新建独立 Database**（`RssDatabase` v1），不动现有库，避免迁移风险。

**1.2 订阅源改为结构化存储**

```
现在：["https://example.com/feed"]
改为：{"url": "...", "title": "少数派", "iconUrl": "...", "lastFetchedAt": 0, "errorCount": 0}
```
标题从 feed 的 `<channel><title>`（RSS）或 `<feed><title>`（Atom）读取。

**1.3 已读状态 + 未读计数**
- 列表项显示未读圆点；点击进阅读即标已读
- 订阅源 chip 上显示未读数角标

**1.4 OPML 导入导出**
- 导入：解析 `<outline type="rss" xmlUrl="..." title="...">`，批量加源
- 导出：生成标准 OPML 2.0，存 `Download/Documents/`

**验收**：断网打开 RSS 能看到上次拉的文章；看完的标灰；导出 OPML 能导进 ReadYou。

### 第 2 批 · 解析器加固

- P1 重写 `safeText`：改用「读到 END_TAG 为止收集文本」的正确方式
- P2 `link` 区分 rel="alternate"（文章）与 rel="enclosure"（附件）
- P3 优先用 `guid`/`id` 做主键，去重
- P4 `stripHtml` 改为「块级标签换行、行内标签保留」+ 数字实体解析
- P6 读 `dc:creator` / `author`
- P7 存 `enclosure`（播客音频地址）
- P9 `fetchFeed` 区分错误类型（网络/解析/空），失败可见

**验收**：拿 20 个不同类型的真实 feed（RSS 2.0 / Atom / RSSHub / 播客 / 中文 GBK 源）跑一遍，标题、作者、时间、正文都正确。

### 第 3 批 · 体验增强（可选）

- 全文抓取（复用 `reader_extract.js`）
- 后台定时刷新（`WorkManager`，间隔可设）
- 搜索、已读隐藏、分组
- 阅读进度

---

## 五、和「一年一更」的关系（重要）

RSS 有一个特殊风险：**订阅源本身会死，RSSHub 公共实例也会死**。

| 风险 | 现状 | 建议 |
|---|---|---|
| RSSHub 公共实例关停 | 三个硬编码，会烂 | **已规划**：条目 2 远程配置通道会覆盖这个（详见规划章节四） |
| 用户的 feed 源失效 | 无检测 | 加 `errorCount`，连续失败 3 次在 UI 标红提示「该源可能已失效」 |
| 解析规则 | 无站点规则，纯标准解析 | ✅ 好：RSS 是**标准格式**，不像网页抓取要看站点结构，**不会腐烂** —— 这是 RSS 相比「网页书源」的最大优势 |

> **结论**：RSS 是少数**天然抗腐烂**的功能（标准格式 + 用户自己填源）。
> 值得投入补齐基本盘，做完之后一年不更新也不会坏。

---

## 六、一句话总结

| 维度 | 评价 |
|---|---|
| 解析器 | 60 分：能跑，但没处理 guid/link rel/作者/附件 |
| 状态管理 | **20 分**：完全没有已读、持久化、未读计数 |
| 迁移能力 | 0 分：没有 OPML |
| 抗腐烂 | ⭐ 优秀：标准格式，不依赖站点结构 |
| 该不该投 | **该**。补齐第 1 批就能从「片段查看器」变成「真能用的 RSS 阅读器」，工作量约 3~4 天 |

**优先级建议**：第 1 批（基本盘）> 第 2 批（解析加固）> 第 3 批（增强）。
其中 **G1 已读 + G2 持久化** 是最该先做的两件。
