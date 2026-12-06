# Calm 下载器与开源方案对照（2026-12-06）

> 对照对象：Aria2Android / Aria2Down / Free Download Manager / ADM / Download Navi / LibreTorrent / yt-dlp。
> 结论先行：**Calm 的下载引擎做得比多数开源 App 扎实**（真分段 + 字节级续传 + Metalink + 限速 + 暂停竞态处理），
> 但**三个解析器全硬编码，是项目里最容易腐烂的部分**；另外缺 BT/磁力与浏览器接管。
> 状态：只分析，暂不做。

---

## 一、Calm 下载器现状（代码事实）

downloader 模块 13 个文件 / 3133 行。

| 文件 | 行数 | 职责 |
|---|---|---|
| `CalmDownloadWorker.kt` | 865 | 下载主引擎（分段/单流/YouTube 合并/m3u8） |
| `DownloadManagerScreen.kt` | 730 | 下载中心 UI |
| `DownloadManager.kt` | 386 | 任务管理（入队/暂停/恢复/优先级，单一落库入口） |
| `M3u8Downloader.kt` | 273 | HLS 下载（AES-128 解密） |
| `YouTubeResolver.kt` | 212 | YouTube 解析（innertube VISIONOS client） |
| `Metalink.kt` | 110 | Metalink 多镜像解析 |
| `BilibiliResolver.kt` | 84 | B站解析（playurl 接口） |
| `Segments.kt` | 62 | 分段模型与持久化编码 |
| `DownloadSpeedLimit.kt` | 62 | 全局令牌桶限速 |

### 已具备的能力

| 能力 | 实现情况 |
|---|---|
| **真分段下载** | 8 连接，每段至少 2MB，`RandomAccessFile` 预分配 + 各写各区间（`Segments.kt:62`） |
| **字节级断点续传** | `segmentState` JSON 落库，暂停/断网后按段续传（`CalmDownloadWorker:307`） |
| **单流续传** | `Range` 头 + 206 检测，服务器不支持则从头下（`:498-505`） |
| **Metalink 多镜像** | 解析 `.metalink`/`.meta4`，多 URL 轮换 |
| **HLS 下载** | 主列表选最高带宽（递归 3 层防环）、AES-128 解密、默认 IV 计算 |
| **限速** | 全局令牌桶，128KB/s ~ 4MB/s |
| **优先级队列** | 置顶/3 路并发 |
| **前台服务 + 通知** | 进度通知、完成通知 |
| **重试退避** | 指数退避，上限 16s，10 次（`:482`） |
| **防御性** | HTML 响应检测（防下到登录页）、暂停竞态处理、路径穿越防护 |

### 亮点（做得很扎实）

1. **真分段而非假多线程**：`planLayout` 均匀切分 + `RandomAccessFile` 按区间写，`segmentState` 完整持久化。这是 aria2 级别的设计。
2. **暂停竞态处理**：注释里记录了 MuMu 实测的竞态（UI 显示暂停但 DB 仍是 DOWNLOADING），flusher 里每 600ms 检查 `isPauseRequested`。
3. **HLS 相对地址正确解析**：注释强调「切片/KEY 的相对 URI 必须相对子列表的真实地址解析，不能相对清单内容本身」——这是很多人踩的坑。
4. **HTML 响应检测**：下载链接过期时常返回登录页 HTML，代码主动识别并抛出可读错误（`:818`）。
5. **单一落库入口** `persist()`：三个 `enqueue*` 的重复逻辑已收敛。

---

## 二、与开源下载器的差距

### 🔴 第一档：缺失的协议能力

| # | 缺失 | 开源怎么做 | Calm 现状 |
|---|---|---|---|
| **D1** | **BT / 磁力链接** | LibreTorrent、ADM、FDM 全支持 | ❌ 完全不支持 |
| **D2** | **ED2K / FTP / SFTP** | FDM、ADM 支持 | ❌ 只有 HTTP(S) |
| **D3** | **浏览器接管下载** | 绝大多数下载器注册 Intent 拦截浏览器下载 | ⚠️ 有嗅探 + 直链捕获，但**不是系统级下载器**（未注册通用 `ACTION_VIEW` http 下载） |
| D4 | 定时/计划任务 | FDM 支持 | ❌ |
| D5 | 每任务限速 | Aria2Down 支持 | ⚠️ 只有全局限速（ARCHITECTURE 已注明） |
| D6 | WebDAV/S3 直传 | 少见 | ❌ |

> **D1（BT/磁力）是最显眼的缺口**，但也是**体积与维护成本最高**的（需要内置 libtorrent，约 +5~10MB native）。
> 按「一年一更 + 不考虑体积」的前提，这个可以做，但优先级建议放低——BT 用户是少数。

### 🟡 第二档：**抗腐烂能力（本模块最严重的问题）**

| # | 解析器 | 依赖什么 | 预计寿命 | 现状 |
|---|---|---|---|---|
| **D7** | **YouTubeResolver** | `youtubei/v1/player` + VISIONOS client | **数月**（yt-dlp 每几周追一次） | 硬编码，坏了只能发版 |
| **D8** | **BilibiliResolver** | `api.bilibili.com/x/player/playurl` | 数月~一年 | 硬编码，坏了只能发版 |
| **D9** | m3u8 解析 | HLS 标准 | ✅ 不会腐烂 | 标准协议，稳 |
| D10 | Metalink | 标准 XML | ✅ 不会腐烂 | 稳 |

> **这是整个下载器模块最该解决的问题，也是全文重点。**
> 之前规划条目 2 的「远程配置通道」只能给它加个开关（坏了能关掉），**不能修**。
> 要真正「修」，必须让解析逻辑**可热更新**。

### 🟢 第三档：体验

| # | 项 | 说明 |
|---|---|---|
| D11 | 下载完成后的后续动作（自动解压/移动/打开） | 无 |
| D12 | 下载历史归档 | 有，但无统计 |
| D13 | 断点续传跨 App 重启的验证 | 有实现，缺自动化测试 |
| D14 | 多任务批量粘贴解析 | 有（批量删除），批量添加弱 |

---

## 三、重点：三个解析器怎么办

### 3.1 先说结论

**YouTube/B站解析是全项目「最会腐烂」的代码，必须做成可远程更新，否则一年一更必然坏一年。**

三个方案对比：

| 方案 | 做法 | 抗腐烂 | 成本 | 评价 |
|---|---|---|---|---|
| **A. 内置 yt-dlp** | 打包 yt-dlp（Python）或移植版进 App | ⭐⭐⭐⭐ 但它也要发版更新 | 高（Python 运行时 / Chaquopy，+20MB+） | 治标不治本，且体积巨大 |
| **B. 解析逻辑下沉为用户脚本** | 用油猴脚本调 `CalmBridge.fetchHtml` 拿播放地址 | ⭐⭐⭐⭐⭐ **脚本市场热更新** | 中 | **推荐** |
| **C. 远程配置下发解析规则** | 把 client 参数 / API 路径做成 JSON 配置 | ⭐⭐ 只能改参数，改不了逻辑 | 低 | 补丁级 |
| D. 删掉解析器 | 只留直链嗅探 + 网页播放 | ⭐⭐⭐⭐⭐ | 低 | 功能倒退 |

**建议：B 为主 + C 为辅。**

理由：
- 项目**已有完整的脚本市场基础设施**（三级镜像 + sha256 校验 + 版本管理 + 更新提示），这是现成的热更新通道
- `CalmBridge` 已有 `fetchHtmlAsync` / `fetchBinaryAsync`，能带 Cookie/Referer 绕过 CORS
- 站点改版后，**只需要更新一个 `.user.js` 文件**，不用发版
- 需要解决的一个问题：**视频大文件的下载通道**（脚本拿到地址后要能交给原生下载器，`CalmBridge.saveFileAsync` 目前是 base64 传文件，不适合大文件，需要新增「按 URL 入队」的桥接方法）

### 3.2 具体怎么改

```
新增 CalmBridge.enqueueDownloadAsync(cbId, url, fileName?, referer?, headers?)
  → 直接调 DownloadManager.enqueueDownload，不经过 JS 内存

新增内置用户脚本（走脚本市场）：
  youtube-resolver.user.js   → 解析 innertube，拿到 avc1 + m4a 直链后调 enqueueDownload
  bilibili-resolver.user.js  → 解析 playurl，同上

App 侧改动：
  - 保留现有 Kotlin 解析器作为「回退」（脚本未安装/失败时用）
  - 设置页加开关「优先使用脚本解析」
  - 解析失败时提示「解析规则可能已过期，去脚本市场检查更新」
```

**收益**：YouTube 改一次接口 → 更新一个脚本文件 → 全网生效，**不用发版**。

---

## 四、其余该怎么改（分三批）

### 第 1 批 · 解析器热更新化（**最有价值**）

1. `CalmBridge` 新增 `enqueueDownloadAsync`（按 URL 入队，不走 base64）
2. 写 `youtube-resolver.user.js` / `bilibili-resolver.user.js`，放脚本市场
3. Kotlin 解析器降级为回退路径 + 设置开关
4. 失败提示改为「去脚本市场检查更新」

**验收**：改一个脚本文件 → 冷启动后解析能力更新，无需重装 App。

### 第 2 批 · 补齐常用能力（1~2 天）

1. **每任务限速**（现在只有全局，`DownloadSpeedLimit` 加 per-task 令牌桶）
2. **系统级下载接管**：注册 `ACTION_VIEW` http/https PDF/zip/apk 等 MIME，成为系统可选下载器
3. **批量添加**：粘贴多行 URL 一次性入队
4. **下载完成动作**：可选自动解压 / 移动到指定目录 / 完成后打开

### 第 3 批 · 协议扩展（可选，成本高）

1. **BT / 磁力**：需要内置 libtorrent（+5~10MB native），只建议在「不考虑体积」前提下做
2. FTP/SFTP
3. 定时任务

---

## 五、关键判断

| 维度 | 评价 |
|---|---|
| 下载引擎质量 | ⭐⭐⭐⭐⭐ 优秀（真分段、字节级续传、Metalink、暂停竞态处理） |
| **抗腐烂（解析器）** | ⭐ **最差，是全项目最会坏的代码** |
| 协议覆盖 | ⭐⭐ 只有 HTTP(S)，无 BT |
| 系统集成 | ⭐⭐ 不是系统级下载器 |
| 限速粒度 | ⭐⭐⭐ 全局有，单任务无 |

**投入建议**：
1. **第 1 批（解析器热更新）优先级最高** —— 它决定「一年不更新后 YouTube/B站还能不能用」
2. 第 2 批按需
3. 第 3 批的 BT 建议**不做**：体积大、用户少、与「一年一更」的维护成本不匹配

---

## 六、参考来源

- [Aria2Android（把 aria2 打包成 Android App，JSON-RPC 控制）](https://f-droid.org/zh_Hans/packages/com.gianlu.aria2android/)
- [Aria2Down（aria2 引擎 + 磁力/BT + 单任务限速）](https://play.google.com/store/apps/details?id=cloud.iothub.aria2down)
- [Free Download Manager（HTTP/FTP/BT 全协议开源下载器）](https://baike.baidu.com/item/%E7%9B%B4%E6%8E%A5%E4%B8%8B%E8%BD%BD%E7%AE%A1%E7%90%86%E5%99%A8/16046857)
- [在 Android 原生应用中使用 yt-dlp 的实践与坑](https://www.volcengine.com/article/1894057)
