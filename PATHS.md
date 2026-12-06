# 路径清单（PATHS.md）

> 用途：避免 AI 会话靠记忆猜路径。**动手前先查这里，别猜。**
> 维护：路径变化时更新本文件。

---

## 一、项目与仓库

| 用途 | 绝对路径 |
|---|---|
| 工作区根 | `C:\Users\LY\Documents\Zcode\4. Calm` |
| 主工程仓库 | `C:\Users\LY\Documents\Zcode\4. Calm\calm` |
| Android 源码 | `C:\Users\LY\Documents\Zcode\4. Calm\calm\app\src\main\java\com\example\calm` |
| 单元测试 | `C:\Users\LY\Documents\Zcode\4. Calm\calm\app\src\test\java\com\example\calm` |
| 资源 | `C:\Users\LY\Documents\Zcode\4. Calm\calm\app\src\main\res` |
| assets | `C:\Users\LY\Documents\Zcode\4. Calm\calm\app\src\main\assets` |
| 脚本 | `C:\Users\LY\Documents\Zcode\4. Calm\calm\scripts` |
| APK 输出(debug) | `C:\Users\LY\Documents\Zcode\4. Calm\calm\app\build\outputs\apk\debug\app-debug.apk` |
| APK 输出(release) | `C:\Users\LY\Documents\Zcode\4. Calm\calm\app\build\outputs\apk\release\` |
| 模型评测结果 | `C:\Users\LY\Documents\Zcode\4. Calm\model-bench-results` |
| 电子书样本 | `C:\资源库\Inbox\电子书` |

## 二、只读禁区（勿改）

| 用途 | 路径 |
|---|---|
| 旧版参考 + 签名 | `C:\Users\LY\Documents\Zcode\4. Calm\calm-旧版备份` |
| 签名密钥 | `C:\Users\LY\Documents\Zcode\4. Calm\calm-旧版备份\release.keystore` |
| 签名配置 | `C:\Users\LY\Documents\Zcode\4. Calm\calm-旧版备份\keystore.properties` |
| 历史补丁 | `C:\Users\LY\Documents\Zcode\4. Calm\archive` |
| 独立小工程 | `C:\Users\LY\Documents\Zcode\4. Calm\ClashHelper` |

## 三、构建与开发环境

| 用途 | 路径 |
|---|---|
| Android SDK | `C:\Users\LY\AppData\Local\Android\Sdk` |
| adb | `C:\Users\LY\AppData\Local\Android\Sdk\platform-tools\adb.exe` |
| Gradle 缓存 | `C:\Users\LY\.gradle` （**工作区外，需 danger-full-access**） |
| JDK | 系统 PATH 中的 Temurin 17 |
| MuMu 模拟器 | `C:\Game\mumu\MuMuPlayer` |

## 四、本地模型（Ollama）

| 用途 | 路径 |
|---|---|
| Ollama 程序 | `C:\AI\zibiancheng\app\ollama.exe` |
| 启动脚本 | `C:\AI\zibiancheng\start-ollama.bat` |
| **30B 模型（可用）** | `C:\AI\zibiancheng\qwen3-coder30b` |
| 14B 目录（已废弃） | `C:\AI\zibiancheng\deepseek-r114b` |
| Ollama 旧版备份 | `C:\AI\zibiancheng\_backup_ollama_0.40.16` |
| API 地址 | `http://127.0.0.1:11434` |

**启动 30B 的标准命令**：
```powershell
$env:OLLAMA_MODELS = 'C:\AI\zibiancheng\qwen3-coder30b'
$env:OLLAMA_CONTEXT_LENGTH = '32768'
$env:OLLAMA_FLASH_ATTENTION = '0'
Start-Process 'C:\AI\zibiancheng\app\ollama.exe' -ArgumentList 'serve' -WindowStyle Hidden
```

## 五、工具

| 用途 | 路径 |
|---|---|
| aria2c | `C:\Users\LY\Tools\aria2\aria2c.exe` |
| llama.cpp 源码 | `C:\AI\CodeGeeX\llama.cpp-b12387`（仅源码，无二进制） |

## 六、关键文档

| 内容 | 文件 |
|---|---|
| 项目工作约定 | `calm\AGENTS.md` |
| **AI 操作防错** | `calm\OPERATING_RULES.md` |
| 模型分工与红线 | `calm\docs/rules/AI-分工守则.md` |
| 架构与已知问题 | `calm\ARCHITECTURE.md` |
| 功能→代码索引 | `calm\CODE_MAP.md` |
| 改动日志 | `calm\DEV_LOG.md` |
| 发版流程 | `calm\RELEASE.md` |
| 测试坑 | `calm\TESTING.md` |
| 编译坑清单 | `calm\docs/rules/Calm-开发方案.md` |
| 踩坑总集 | `calm\docs/rules/Calm-踩坑经验.md` |
| 模型评测 | `calm\scripts\model-bench-results.md` |

---

## 使用方式

**动手前**：
1. 查本文件拿到绝对路径
2. `Test-Path` 确认存在
3. 再操作

**新增路径**：直接在本文件补一行，别存在脑子里。
