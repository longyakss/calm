# JaCoCo 行覆盖率接入

> 配置：`app/build.gradle.kts` 末尾　脚本：`scripts/jacoco-report.ps1`
> 前序：`Calm-测试覆盖率约定.md`（注入点覆盖率）

---

## 一、为什么需要它

`bench-coverage.ps1` 的"覆盖率"是**「我设计的注入点里，测试捕获了几个」**——
它不是代码行覆盖，绝对值没有意义。

JaCoCo 补上真正的行维度：

| 工具 | 回答 |
|---|---|
| `bench-coverage.ps1` | 我设计的 20 个行为点，测试守住了几个 |
| **JaCoCo** | **代码的每一行，被执行了没有** |

两者互补，不能互相替代（见 #四 的实例）。

---

## 二、接入方式

### 2.1 Gradle 配置

```kotlin
plugins.apply("jacoco")
extensions.configure<JacocoPluginExtension> { toolVersion = "0.8.12" }

tasks.withType<Test>().configureEach {
    extensions.configure<JacocoTaskExtension> {
        isIncludeNoLocationClasses = true
        excludes = listOf("jdk.internal.*")   // JDK 17 必须
    }
}

afterEvaluate {
    tasks.register<JacocoReport>("jacocoTestReport") { ... }
}
```

### 2.2 用法

```powershell
./gradlew :app:testDebugUnitTest :app:jacocoTestReport

# 看汇总 + 指定类
powershell -NoProfile -File scripts\jacoco-report.ps1 -Class Formatters,UrlCleaner,IdentityManager

# CI 门禁（低于 5% 就失败）
powershell -NoProfile -File scripts\jacoco-report.ps1 -FailUnder 5 -Quiet
```

报告位置：
- HTML：`app/build/reports/jacoco/jacocoTestReport/html/index.html`
- XML：`app/build/reports/jacoco/jacocoTestReport/jacocoTestReport.xml`

---

## 三、踩过的坑（都是实测出来的）

| # | 坑 | 现象 | 解法 |
|---|---|---|---|
| K1 | `jacoco { toolVersion = ... }` | `Unresolved reference: jacoco` | `plugins.apply()` 不生成 Kotlin DSL 访问器，改用 `extensions.configure<JacocoPluginExtension>` |
| K2 | `androidComponents.onVariants { }` | 配置不报错，但 `:app:tasks` 里**没有** `jacocoTestReport` | 改用 `afterEvaluate` + `tasks.register`，实测可用 |
| K3 | `.exec` 文件路径 | 猜 `outputs/unit_test_code_coverage/` 找不到，任务 `SKIPPED` | 实测在 `app/build/jacoco/testDebugUnitTest.exec`；改用 `fileTree` 递归匹配多个候选路径 |
| K4 | **XML counter 是嵌套的** | 正则抓第一个 LINE counter，得到 `「0/1」`，实际该类是 100% | 必须**先移除 `<method>` 块**再抓类级 counter；否则抓到的是某个方法的数字 |
| K5 | `-Class A,B` 传参 | 被当成单个字符串 `"A,B"`，匹配失败 | 按逗号 `-split`（与 `bench-run.ps1` 的 `-Only` 同一个坑，E-005） |
| K6 | Kotlin `internal` 函数名 | `sanitizeUa` 在报告里叫 **`sanitizeUa$app_debug`** | 按类看，别按函数名找 |

> K4 最值得记：**我用错误的方法读报告，得出了「IdentityManager 覆盖 0%」的错误结论**，
> 而实际是 23%（`sanitizeUa` 本身 100%）。
> 这和 E-013 是同一类问题——**验证工具本身没被验证**。

---

## 四、关键发现：行覆盖 ≠ 注入点覆盖

### 实例：UrlCleaner

| 指标 | 数值 |
|---|---|
| **JaCoCo 行覆盖** | **100%（37/37）** |
| **注入点覆盖** | **86%（6/7）** |

一个 100% 行覆盖的类，仍有一个注入点检测不到。

### 为什么

检测不到的是 **B5**：`if (!url.startsWith("http")) return url` → `if (false) return url`
（守卫失效，非 http 输入也会走完整清洗流程）。

30b 的测试**确实有** `testNonHttpInput`：

```kotlin
fun testNonHttpInput() {
    val input = "not-a-url"
    assertEquals(input, UrlCleaner.clean(input))
}
```

**问题在输入选得太弱。** 我实测对比：

| 输入 | canonical | B5 注入后 | 能否区分 |
|---|---|---|---|
| `"not-a-url"` | `"not-a-url"` | `"not-a-url"` | ❌ **看不出来** |
| `"ftp://a.cn/x?scm=1"` | `"ftp://a.cn/x?scm=1"` | `"ftp://a.cn/x"` | ✅ 能看出来 |

`"not-a-url"` 里没有 `?`，走完整流程也原样返回，所以守卫失效无迹可寻。

### 这说明了什么

> **行覆盖率证明「代码被执行过」，不证明「结果被检查过」。**

测试可以「跑过」某一行而不检查它的输出。JaCoCo 只看到达，看不到断言。

**这就是为什么两个工具都要有**：

| | 能发现 | 发现不了 |
|---|---|---|
| JaCoCo | 从没被执行的分支 | 执行了但没断言的输出 |
| 注入点覆盖 | 断言太弱（改坏都不报） | 完全没执行到的代码 |

---

## 五、首次运行结果（2026-12-06）

### 全局

| 指标 | 数值 |
|---|---|
| 行覆盖 | **513 / 12378 = 4.1%** |
| 分支覆盖 | 290 / 9645 = 3.0% |
| 指令覆盖 | 4825 / 146373 = 3.3% |
| 类数 | 482（已排除 UI/生成物） |

### 重点类

| 类 | 行覆盖 | 说明 |
|---|---|---|
| `Formatters` | **100%**（16/16） | 被 2-A 测试完整覆盖 |
| `UrlCleaner` | **100%**（37/37） | 被 2-B 测试完整覆盖 |
| `FileTypes` | **96.7%**（58/60） | 已有 FileTypesTest |
| `JsonListStore` | 66.7%（14/21） | 已有 JsonListStoreTest |
| `IdentityManager` | 23%（20/87） | 只有 `sanitizeUa` 等少数函数被测，大量协程方法未测 |
| `BookParser` | 28.1%（273/972） | 最大未覆盖类 |

### 未覆盖最多的类

| 类 | 漏掉行数 |
|---|---|
| `BookParser` | 699 / 972 |
| `FileManagerScreenKt` | 553 / 553（Compose，需 instrumentation） |
| `MainActivityKt` | 361 / 361 |
| `CalmDownloadWorker` | 280 / 280 |

> **4.1% 这个数字是真实的**：当时（2026-12-06 接入时）项目有 91 个 Kotlin 文件、24504 行，
> 但单测只覆盖了 `core`/`browser` 里几个纯函数。
> Compose UI 和 Worker 类需要 instrumentation 测试才能覆盖，JVM 单测天然达不到。

---

## 六、排除规则说明

```kotlin
"**/R.class", "**/R$*.class", "**/BuildConfig.*", "**/Manifest*.*",
"**/*$Companion.class", "**/*$WhenMappings.class", "**/*$inlined$*.class",
"**/ComposableSingletons$*",
"**/ui/**", "**/*Screen.class", "**/*Sheet.class", "**/*Dialog.class"
```

**排除标准：只排除「不是被测逻辑」的生成物，不排除「难测的代码」。**

| 排除项 | 理由 |
|---|---|
| `R` / `BuildConfig` / `Manifest` | 构建生成物 |
| `Companion` / `WhenMappings` / `inlined` | Kotlin 编译器合成 |
| `ComposableSingletons` | Compose 编译器生成 |
| `ui/` / `*Screen` / `*Sheet` / `*Dialog` | Compose UI，JVM 单测无法覆盖，需要 instrumentation |

> ⚠️ **不排除协程 lambda**（如 `$1$2` 这类）。
> 它们确实是业务逻辑的一部分，排除会让覆盖率虚高。
> 代价是 `CalmDownloadWorker$doWork$3` 这类名字会出现在报告里，可读性差但真实。

---

## 七、局限

| # | 局限 | 说明 |
|---|---|---|
| L1 | **行覆盖 ≠ 行为覆盖** | 见 #四，100% 行覆盖仍可能漏掉守卫失效 |
| L2 | **只覆盖 debug 变体** | release 单测意义不大且更慢，未配置 |
| L3 | **Compose UI 天然为 0** | 需要 `connectedAndroidTest`，本机无稳定模拟器 |
| L4 | **协程代码的覆盖率语义模糊** | suspend 函数编译成状态机，行覆盖可能重复计数 |
| L5 | **不生成趋势数据** | 每次只反映当次，没有历史对比 |

---

## 八、与四层验证的关系（更新）

```
第 1 层  bench-verify-tests.ps1   能不能编译、能不能跑过   语法层
第 2 层  bench-redgreen.ps1       有没有在测东西           有效性层
第 3 层  bench-coverage.ps1       测全了没有（行为维度）    充分性层
第 4 层  jacoco-report.ps1        代码行覆盖（执行维度）    全覆盖层  ← 本次接入
```

**第 3 层和第 4 层是互补的，不是包含关系**：

- 第 3 层问「改坏了能发现吗」→ 发现**断言太弱**
- 第 4 层问「执行到了吗」→ 发现**分支没走**

> 只有两个都看，才能说「测试覆盖得好」。
