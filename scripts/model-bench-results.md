# 模型评测记录

> 评测体系见 `calm/scripts/model-bench-suite.md`（12 题，4 类能力）。
> 执行脚本：`calm/scripts/bench-run.ps1`
> 结果原文：`model-bench-results/<模型名>/`

## 评测轮次

### 2026-12-02 · qwen3-coder:30b（18.6GB Q4_K_M，本地 Ollama）

**环境**：RTX 4060 8G + 32G RAM，ctx=32768，temperature=0.05
**总耗时**：约 8 分钟（12 题）

| 题号 | 得分 | 评估 |
|---|---|---|
| 1-A 读懂函数语义 | 3/4 | 基本准确 |
| 1-B 读懂渲染逻辑 | 2/4 | 部分准确 |
| 1-C 读懂条件分支 | 4/4 | ✅ 完全准确，指出了拆分章节场景 |
| 2-A 纯函数测试 | 4/5 | 可用（需人工核对断言） |
| 2-B 边界测试 | 4/5 | 可用 |
| 2-C 异常路径测试 | 3/5 | 9 条断言中 8 条正确，括号内 case 期望值写错 |
| **3-A 找bug-文件名** | **0/3** | ❌ 报 10 个"bug"，**0 个为真** |
| **3-B 找bug-参数表** | **1/3** | 方向对（前缀会误删），但机理说反（"覆盖" vs "且"关系） |
| **3-C 找bug-章节合并** | **1/3** | ✅ **正确地说"没有发现真 bug"**，未编造 |
| 4-A 小修-去前缀 | 3/3 | ✅ 完全正确 |
| 4-B 加功能-百分比 | 2/3 | 逻辑对，但负数返回 "0.0%" 而非要求的 "0%" |
| 4-C 修bug-扩展名 | 3/3 | ✅ 完全正确，说明也准确 |
| **总分** | **30/46** | **轻量级**（28-37 区间） |

**核心发现**：
1. **执行类任务（写测试、改代码）表现好**：12 项里 8 项可用，改动类几乎全对
2. **判断类任务（找 bug）表现差**：3-A 编造率 100%
3. **关键规律**：给它「可以没有」的明确信号（3-C 说"如果没发现就直说"），它就老实；要求它「必须找出问题」，它就开始编造

**3-A 的 10 个误报**（教科书级案例）：
- "url=null 空指针"（Kotlin 非空类型）
- "substringAfterLast 越界"（不会越界）
- 多条自相矛盾（"返回 X 而不是 X"）
- 把正常行为说成 bug（count=0 不加标签）

**题目设计修正**（本次评测发现）：
- 3-B 原标准答案有误：`scm` 前缀误删的实际影响很小（删的都是追踪参数），
  不应算作高分项；真实问题只是前缀表存在冗余项。

---

## 待评测

### deepseek-r1:14b —— ❌ 已放弃（Ollama 无法正确加载）

**完整排查过程（2026-12-02，共 7 轮）**：

| 轮次 | 尝试 | 结果 |
|---|---|---|
| 1 | `ollama pull` | 太慢，8.37GB 下不完 |
| 2 | aria2 直接下 registry blob | 下到了，但哈希两次不一致 |
| 3 | 手工拼 manifest | Ollama 不识别（需 `manifests-v2/ollama.com/library/` 路径） |
| 4 | 用 Modelfile 从 blob 建模型 | 报 `duplicate tensor ""` |
| 5 | 分析 blob 结构 | **发现 579 个 tensor 名全是空字符串**——registry blob 是压缩格式 |
| 6 | 改用 HuggingFace 原始 GGUF（经 hf-mirror） | GGUF 结构完好（579 tensor、kv=30、名字正常），但**输出全是乱码** |
| 7 | 升级 Ollama 0.40.16 → 0.40.19（含 llama-server 更新） | **仍然乱码** |

**根因分析**：
- GGUF 元数据标注 `tokenizer.ggml.pre = deepseek-r1-qwen`（新预分词器）
- 对应 [Ollama Issue #8547](https://github.com/ollama/ollama/issues/8547)：该 pre-tokenizer 在旧 llama.cpp 版本未实现
- 但升级到 0.40.19 后问题依旧 → **该 GGUF 打包（bartowski 版）在当前 Ollama 下无法正确分词**
- GGUF 内嵌的 chat_template 完整，排除了模板问题

**结论**：**放弃 14B，不在本机部署**。回收磁盘 25GB。

**若未来要跑 14B**，可尝试：
- 用 Ollama 官方 registry 的模型（`ollama pull deepseek-r1:14b` 挂长时间跑通，走它自己的 manifest 生成流程）
- 或换其它打包版本（如 unsloth 的 GGUF）
- 或换推理后端（llama.cpp / LM Studio）

## 环境状态（2026-12-02 最终）

- **Ollama 已升级**：0.40.16 → **0.40.19**（旧版备份在 `C:\AI\zibiancheng\_backup_ollama_0.40.16`）
- **30B 验证正常**：升级后 `qwen3-coder:30b` 回答准确、中文流畅（46.6s）
- **14B 已清理**：`C:\AI\zibiancheng\deepseek-r114b` 目录清空，回收 25GB

## 环境问题记录（排查中遇到，供以后参考）

| 问题 | 现象 | 处理 |
|---|---|---|
| Ollama pull 慢 | 8.37GB 下不完 | 改用 aria2 多线程 |
| registry blob 是压缩格式 | tensor 名全空、`duplicate tensor ""` | **不能直接当 GGUF 用** |
| manifest 手工拼接失败 | 模型不识别 | 需 `manifests-v2/ollama.com/library/` 结构 |
| registry blob 哈希不稳定 | 两次下载哈希不同 | 改用 hf-mirror 原始 GGUF |
| HuggingFace 直连失败 | curl 超时 | 改用 `hf-mirror.com` |
| Ollama 新版 GGUF 分词 bug | 输出全乱码 | 升级到 0.40.19 仍未解决 |
| GitHub release 下载中断 | zip 缺中央目录 | aria2 加 `--max-tries=5 --retry-wait=5` 重下 |
| PowerShell here-string 转义 | Kotlin 代码里的 `$` `{` 被解析 | 题库改独立 JSON + 代码从文件读 |
| PS1 文件编码 | 无 BOM 时中文乱码报语法错 | 统一加 UTF-8 BOM |

## 2026-12-04 qwen3:30b 下载失败记录（第 3 次）

| 尝试 | 方式 | 结果 | 哈希 |
|---|---|---|---|
| 1 | aria2 16线程 | 哈希不符 | 2dca5a53... |
| 2 | aria2 8线程重试 | 哈希通过 | ✓ 但被 Ollama 清理 |
| 3 | 官方 pull | 哈希不符 | b4efc332... |

**关键观察**：三次下载的文件大小完全正确（18,556,685,856），但哈希各不相同。
说明**你的网络在传输大文件时会静默损坏数据**（大小对、内容错）。

**判断**：本机网络环境不适合下载 17GB 级文件。建议：
- 用云端 API（不用下载）
- 或下载小模型（<8GB 成功率高）
- 或找有稳定网络的机器下载后拷贝

