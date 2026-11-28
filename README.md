# Calm

> 安卓全能工具箱 —— 浏览器 · 下载器 · 文件管理 · 阅读器 · 播放器 · RSS · AI，一个 App 串起日常。

![Android](https://img.shields.io/badge/Android-8.0%2B-green) ![Kotlin](https://img.shields.io/badge/Kotlin-Compose-orange) ![License](https://img.shields.io/badge/用途-学习研究-important)

> ⚠️ **仍在快速迭代**：核心功能可用，但版本号还在 0.2.x 阶段，1.0 才是首个正式版。
> 发现问题请到 **设置 → 操作日志**，点「复制崩溃报告」或「复制全部」把日志贴出来。

## 下载

见 [Releases](https://github.com/longyakss/calm/releases)（无需登录可直接下载）。
Android 8.0+；文件管理/下载需要授予「所有文件访问」权限。

## 功能

### 浏览器
- 多标签（每标签独立 WebView，切换不丢状态）
- 多身份 Profile：Cookie 独立隔离、无痕模式、自定义 UA（默认 UA 已剥离 `wv` 标记，避免站点误判为 WebView 而降级）
- 资源嗅探（视频/音频/图片/文档/链接五分类）+ 下载候选自动扫描
- 广告拦截：内置规则 + 自定义 + 远程订阅源
- 阅读模式 / 漫画模式（双指缩放、双击放大、放大后拖动）
- 双语离线翻译（ML Kit）
- 划词浮条：翻译 / AI 解释
- 视频小窗、网页调试、链接追踪参数清洗
- **油猴脚本**：导入/粘贴 `.user.js`，或直接在「脚本市场」里一键安装

### 下载器
- 多连接分段（仿 aria2）、断点续传、Metalink 多镜像
- m3u8（AES-128 解密 + 切片合并）
- YouTube（VISIONOS 解析 + 双流合并）、B 站解析
- 3 路并发、置顶优先级、前台通知进度

### 文件管理
- 全盘浏览、分类首页、排序、搜索
- **长按菜单**：打开方式（含「以漫画模式打开」）/ 复制 / 移动 / 重命名 / 多选 / 删除 / 压缩 / 属性 / 分享
- 压缩包免解压预览（zip / cbz / jar / epub）

### 阅读器
- 小说：TXT（自动探测 UTF-8/GBK/UTF-16）、EPUB、UMD、JAR、MOBI/AZW3（含 KF8）
- **Office**：docx / pptx 用 WebView 离线渲染，保留标题层级、表格、列表、图片
- PDF：整页适配、双击放大
- 漫画：条漫/分页两种模式，ZIP 内条目按需解压
- TTS 听书（系统引擎 / 网络 API）、阅读排版（皮肤/字号/行距/自定义字体）
- 书架与进度记忆

### 其他
- RSS：RSSHub 实例容错 + URL 智能订阅向导
- AI 助手：OpenAI 兼容接口（Ollama 直接可用），支持流式对话、网页总结
- 密码管理器：KeyStore 加密 + 生物识别解锁 + 自动填充
- 崩溃上报：全局捕获，日志页一键复制完整报告

## 用户脚本

脚本市场从 [calm-scripts](https://github.com/longyakss/calm-scripts) 拉取，安装时校验 sha256。

现有脚本：[小说/漫画下载](calm-scripts 仓库) —— 轻小说文库整本打包 EPUB/TXT。

## 开发

- 构建：`cd calm && ./gradlew :app:assembleDebug`
- 单元测试：`./gradlew :app:testDebugUnitTest`
- UI 回归：`cd calm/scripts && ./ui-regress.sh`
- 架构说明见 `ARCHITECTURE.md`，代码索引见 `CODE_MAP.md`，发版流程见 `RELEASE.md`，测试坑见 `TESTING.md`

## ⚠️ 免责声明

1. **本应用是通用浏览器与文件工具，不提供、不存储、不分发任何内容。**
2. 用户脚本抓取的内容，版权归原作者及原站点所有，仅供个人学习研究，请在 24 小时内删除，禁止用于商业用途。
3. 使用本应用下载、转载、二次分发他人作品可能违反当地法律与站点协议，由此产生的一切后果由使用者自行承担。
4. 请遵守目标网站的服务条款与 robots 协议；因高频请求影响他人使用而导致的封禁与本应用无关。
5. 本应用按「现状」提供，不保证功能无缺陷；重要数据请自行备份。

本项目仅供学习与研究使用，请勿用于任何商业或侵权用途。
