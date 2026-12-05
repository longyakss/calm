# 批次 2 Spec：Store 迁移到 JsonListStore

> **给执行者**：你是 `hy4flash-free`。**严格按本文档执行，不要自行设计、不要动本文没提的文件、不要 git 操作。**
> 仓库：`C:\Users\LY\Documents\Zcode\4. Calm\calm`
> 路径前缀统一：`app/src/main/java/com/example/calm/`

---

## 0. 背景（读完就懂，不要额外调研）

项目里有个通用工具 `core/JsonListStore.kt`，专门处理「DataStore 里存 JSON 数组 ↔ List<T>」的样板。
已经有三个模块迁移过去了：`BookmarkHistoryStore` / `UserscriptManager` / `ReaderMarks`。
现在要把剩下三处手写的迁过去。

`JsonListStore` 的公开 API（**只用这些，不要自己发明**）：

```kotlin
class JsonListStore<T>(
    storeRef: (Context) -> DataStore<Preferences>,   // 通常是 { it.xxxStore }
    key: (Context) -> Preferences.Key<String>,
    encode: (T) -> JSONObject,
    decode: (JSONObject) -> T
) {
    fun flow(context: Context): Flow<List<T>>
    suspend fun current(context: Context): List<T>
    suspend fun edit(context: Context, transform: (List<T>) -> List<T>)
    suspend fun replaceAll(context: Context, list: List<T>)
    fun decodeArray(json: String?): List<T>
    fun encodeArray(list: List<T>): String
    fun encodeOne(item: T): JSONObject
    fun decodeOne(o: JSONObject): T

    companion object {
        fun <T> fixed(
            storeRef: (Context) -> DataStore<Preferences>,
            keyName: String,
            encode: (T) -> JSONObject,
            decode: (JSONObject) -> T
        ): JsonListStore<T>
    }
}
```

**重要**：`fixed` 只接受 `String` 值（内部用 `stringPreferencesKey`）。三个目标全都用 `stringPreferencesKey`，所以都能用 `fixed`。

---

## 任务 1：`RssSourceStore` 迁移

**文件**：`plugins/RssReaderScreen.kt`（第 68-99 行）

### 现状代码（原样照抄，供你定位）

```kotlin
/** 订阅源持久化（DataStore：feeds_json） */
object RssSourceStore {
    private val Context.rssStore by preferencesDataStore(name = "calm_rss_feeds")
    private val KEY_FEEDS = stringPreferencesKey("feeds_json")

    fun feedsFlow(context: Context): Flow<List<String>> =
        context.applicationContext.rssStore.data.map { prefs ->
            runCatching {
                val arr = JSONArray(prefs[KEY_FEEDS] ?: "[]")
                (0 until arr.length()).map { arr.optString(it) }
            }.getOrDefault(emptyList())
        }

    suspend fun addFeed(context: Context, url: String) {
        context.applicationContext.rssStore.edit { prefs ->
            val list = feedsList(prefs).filterNot { it == url } + url
            prefs[KEY_FEEDS] = JSONArray(list).toString()
        }
    }

    suspend fun removeFeed(context: Context, url: String) {
        context.applicationContext.rssStore.edit { prefs ->
            prefs[KEY_FEEDS] = JSONArray(feedsList(prefs).filterNot { it == url }).toString()
        }
    }

    private fun feedsList(prefs: androidx.datastore.preferences.core.Preferences): List<String> =
        runCatching {
            val arr = JSONArray(prefs[KEY_FEEDS] ?: "[]")
            (0 until arr.length()).map { arr.optString(it) }
        }.getOrDefault(emptyList())
}
```

### ⚠️ 特殊难点：元素是**裸字符串**，不是 JSONObject

`JsonListStore<T>` 的 `encode` 必须返回 `JSONObject`，但这里每个元素只是一个 URL 字符串。

**解法**（用 `Map<String, String>` 包一层，这是唯一允许的做法）：

```kotlin
@Suppress("UNCHECKED_CAST")
private val store: JsonListStore<Map<String, String>> = JsonListStore(
    storeRef = { it.rssStore },
    key = { stringPreferencesKey("feeds_json") },
    encode = { m -> JSONObject().put("url", m["url"]) },
    decode = { o -> mapOf("url" to o.optString("url")) }
)
```

### 目标代码（**整段替换**第 68-99 行的 `object RssSourceStore { ... }`）

```kotlin
/** 订阅源持久化（DataStore：feeds_json）。2026-12-05 迁移到 JsonListStore。 */
object RssSourceStore {
    private val Context.rssStore by preferencesDataStore(name = "calm_rss_feeds")

    /**
     * 元素是裸 URL 字符串，JsonListStore 只支持 JSONObject，
     * 所以用单字段 Map 包一层：`{"url":"https://..."}`。
     */
    private val store: JsonListStore<Map<String, String>> =
        JsonListStore.fixed(
            storeRef = { it.rssStore },
            keyName = "feeds_json",
            encode = { m -> JSONObject().put("url", m["url"] ?: "") },
            decode = { o -> mapOf("url" to o.optString("url")) }
        )

    fun feedsFlow(context: Context): Flow<List<String>> =
        store.flow(context).map { list -> list.mapNotNull { it["url"]?.takeIf(String::isNotBlank) } }

    suspend fun addFeed(context: Context, url: String) {
        store.edit(context) { list ->
            val urls = list.mapNotNull { it["url"] }
            (urls.filterNot { it == url } + url).map { mapOf("url" to it) }
        }
    }

    suspend fun removeFeed(context: Context, url: String) {
        store.edit(context) { list ->
            list.filterNot { it["url"] == url }
        }
    }
}
```

### 必须补的 import

在 `plugins/RssReaderScreen.kt` 顶部确认存在这几行（没有就加）：

```kotlin
import com.example.calm.core.JsonListStore
import kotlinx.coroutines.flow.map
```

**注意**：`org.json.JSONObject` 如果原本没导入，也要加。

### 删掉的东西

- `KEY_FEEDS` 常量（不再需要，key 名写进 `fixed(keyName = "feeds_json")`）
- 私有函数 `feedsList(prefs)`

### 调用点（**不要改**）

`RssReaderScreen.kt` 里这 4 处调用签名完全不变，迁移后照旧可用：
- `:161` `val feeds by RssSourceStore.feedsFlow(context)`
- `:237` `RssSourceStore.removeFeed(context, feed)`
- `:369` / `:371` / `:388` `RssSourceStore.addFeed(...)`

---

## 任务 2：`ScriptMarket` 已安装记录迁移

**文件**：`plugins/ScriptMarket.kt`（第 54-133 行相关部分）

### 现状

```kotlin
private val Context.marketStore by preferencesDataStore(name = "calm_script_market")
private val KEY_INSTALLED = stringPreferencesKey("installed_json")

/** 已安装脚本的「id → 版本」记录 */
fun installedFlow(context: Context): Flow<Map<String, String>> =
    context.applicationContext.marketStore.data.map { prefs ->
        runCatching {
            val arr = JSONArray(prefs[KEY_INSTALLED] ?: "[]")
            (0 until arr.length()).associate { i ->
                val o = arr.getJSONObject(i)
                o.getString("id") to o.getString("version")
            }
        }.getOrDefault(emptyMap())
    }

private suspend fun markInstalled(context: Context, id: String, version: String) {
    context.applicationContext.marketStore.edit { prefs ->
        val current = runCatching { JSONArray(prefs[KEY_INSTALLED] ?: "[]") }
            .getOrDefault(JSONArray())
        val list = (0 until current.length())
            .map { current.getJSONObject(it) }
            .filterNot { it.optString("id") == id }
            .map { it.optString("id") to it.optString("version") } + (id to version)
        val arr = JSONArray()
        list.forEach { (i, v) -> arr.put(JSONObject().put("id", i).put("version", v)) }
        prefs[KEY_INSTALLED] = arr.toString()
    }
}

/** 已安装版本（同步读取，用于 UI 首次渲染） */
suspend fun installed(context: Context): Map<String, String> = installedFlow(context).first()
```

### 这里有个**真实的语义差异，必须保留**

原实现的 `installedFlow` 用 `arr.getJSONObject(i).getString("id")` —— **遇到缺字段会抛异常，被外层 `runCatching` 吞掉，整个列表变成空 Map**。

而 `JsonListStore.decodeArray` 是**单条容错**：坏一条跳过，其余保留。

这是**行为改进**（符合项目「序列化容错」的方向），但你要在代码注释里写明，别让它看起来像 bug。

### 目标代码（替换上面这些成员）

```kotlin
private val Context.marketStore by preferencesDataStore(name = "calm_script_market")

/** 已安装记录：id + version 的扁平结构。2026-12-05 迁移到 JsonListStore。 */
private val installedStore: JsonListStore<Map<String, String>> =
    JsonListStore.fixed(
        storeRef = { it.marketStore },
        keyName = "installed_json",
        encode = { m ->
            JSONObject()
                .put("id", m["id"] ?: "")
                .put("version", m["version"] ?: "")
        },
        decode = { o ->
            mapOf(
                "id" to o.optString("id"),
                "version" to o.optString("version")
            )
        }
    )

/**
 * 已安装脚本的「id → 版本」记录。
 *
 * 与迁移前的差异（有意为之）：原来用 `getString("id")`，缺字段会抛异常 →
 * 外层 runCatching 吞掉 → **整份记录变空**；JsonListStore 是**单条容错**（坏一条跳过）。
 */
fun installedFlow(context: Context): Flow<Map<String, String>> =
    installedStore.flow(context).map { list ->
        list.mapNotNull { m ->
            val id = m["id"]?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            id to (m["version"] ?: "")
        }.toMap()
    }

private suspend fun markInstalled(context: Context, id: String, version: String) {
    installedStore.edit(context) { list ->
        list.filterNot { it["id"] == id } + mapOf("id" to id, "version" to version)
    }
}

/** 已安装版本（同步读取，用于 UI 首次渲染） */
suspend fun installed(context: Context): Map<String, String> = installedFlow(context).first()
```

### 必须补的 import

```kotlin
import com.example.calm.core.JsonListStore
import kotlinx.coroutines.flow.map
```

如果 `kotlinx.coroutines.flow.first` 原本有导入，保留（`installed()` 还在用）。

### 删掉的东西

- `KEY_INSTALLED` 常量
- 如果 `org.json.JSONArray` 在文件里**不再被其他地方用到**，可删该 import；**还在用就不要删**（`parseManifest` 用了 `JSONArray`，所以**保留**）

---

## 任务 3：`BookshelfStore` 迁移（难度最高，涉及合并逻辑）

**文件**：`reader/BookshelfScreen.kt`（第 58-142 行）

### 现状

```kotlin
object BookshelfStore {
    const val TYPE_NOVEL = "novel"
    const val TYPE_COMIC = "comic"
    const val TYPE_DOC = "doc"

    private val Context.bookshelfStore by preferencesDataStore(name = "calm_bookshelf")
    private val KEY_BOOKS = stringPreferencesKey("books_json")

    fun booksFlow(context: Context): Flow<List<ShelfBook>> =
        context.applicationContext.bookshelfStore.data.map { prefs -> decode(prefs[KEY_BOOKS]) }

    suspend fun currentBooks(context: Context): List<ShelfBook> =
        booksFlow(context).first()

    suspend fun addBook(context: Context, book: ShelfBook) { /* 见原文 */ }
    suspend fun removeBook(context: Context, path: String) { /* 见原文 */ }
    suspend fun replaceAll(context: Context, books: List<ShelfBook>) { /* 见原文，有进度合并 */ }
    suspend fun updateProgress(context: Context, path: String, lastChapter: Int, lastPosition: Int) { /* 见原文 */ }

    fun encode(books: List<ShelfBook>): String { /* 见原文 */ }
    fun decode(json: String?): List<ShelfBook> { /* 见原文 */ }
}
```

### ⚠️ 三个必须保住的点

1. **`encode` / `decode` 是 public 的**，`core/DataBackup.kt:188-189` 在用。
   迁移后**签名必须保持不变**（`fun encode(books: List<ShelfBook>): String` / `fun decode(json: String?): List<ShelfBook>`）。
2. **`replaceAll` 的进度合并逻辑不能变**：按 `path` 合并，`lastChapter * 100000 + lastPosition` 大者优先。
3. **`ShelfBook` 的 6 个字段名和默认值不能变**（`path/name/type/lastChapter/lastPosition/addedAt`）。

### 目标代码（替换 `object BookshelfStore { ... }` 整块）

```kotlin
/** 书架持久化（DataStore + org.json，key: books_json）。2026-12-05 迁移到 JsonListStore。 */
object BookshelfStore {
    const val TYPE_NOVEL = "novel"
    const val TYPE_COMIC = "comic"
    const val TYPE_DOC = "doc"   // PDF 等文档（跨格式统一书架，功能清单 #14）

    private val Context.bookshelfStore by preferencesDataStore(name = "calm_bookshelf")

    private val store: JsonListStore<ShelfBook> =
        JsonListStore.fixed(
            storeRef = { it.bookshelfStore },
            keyName = "books_json",
            encode = { b ->
                JSONObject()
                    .put("path", b.path)
                    .put("name", b.name)
                    .put("type", b.type)
                    .put("lastChapter", b.lastChapter)
                    .put("lastPosition", b.lastPosition)
                    .put("addedAt", b.addedAt)
            },
            decode = { o ->
                ShelfBook(
                    path = o.optString("path"),
                    name = o.optString("name"),
                    type = o.optString("type", TYPE_NOVEL),
                    lastChapter = o.optInt("lastChapter", 0),
                    lastPosition = o.optInt("lastPosition", 0),
                    addedAt = o.optLong("addedAt", 0L)
                )
            }
        )

    fun booksFlow(context: Context): Flow<List<ShelfBook>> = store.flow(context)

    suspend fun currentBooks(context: Context): List<ShelfBook> = store.current(context)

    /** 添加（按路径去重，已存在则移除旧的再加，保持「最近添加的排后」） */
    suspend fun addBook(context: Context, book: ShelfBook) {
        store.edit(context) { list ->
            list.filterNot { it.path == book.path } + book
        }
    }

    suspend fun removeBook(context: Context, path: String) {
        store.edit(context) { list -> list.filterNot { it.path == path } }
    }

    /**
     * 整体替换（云端恢复用）：按 path 合并，云端进度更新者优先。
     * 比较方式保持原样：lastChapter * 100000 + lastPosition 大者胜。
     */
    suspend fun replaceAll(context: Context, books: List<ShelfBook>) {
        store.edit(context) { local ->
            val byPath = local.associateBy { it.path }.toMutableMap()
            books.forEach { remote ->
                val cur = byPath[remote.path]
                val newer = cur == null ||
                    remote.lastChapter * 100000 + remote.lastPosition >
                    cur.lastChapter * 100000 + cur.lastPosition
                byPath[remote.path] = if (newer) remote else cur
            }
            byPath.values.toList()
        }
    }

    /** 更新阅读进度 */
    suspend fun updateProgress(context: Context, path: String, lastChapter: Int, lastPosition: Int) {
        store.edit(context) { list ->
            list.map {
                if (it.path == path) it.copy(lastChapter = lastChapter, lastPosition = lastPosition) else it
            }
        }
    }

    /** 保留：DataBackup 依赖这两个方法做 JSON 导出/导入（签名不能改） */
    fun encode(books: List<ShelfBook>): String = store.encodeArray(books)

    fun decode(json: String?): List<ShelfBook> = store.decodeArray(json)
}
```

> **注意** `byPath[remote.path] = if (newer) remote else cur` ——
> 去掉 `!!`（Kotlin 能智能推断 `newer == false` 时 `cur != null`，但为稳妥可写 `cur!!`，
> **两种都可编译，选编译通过的那个**）。

### 必须补的 import

```kotlin
import com.example.calm.core.JsonListStore
import kotlinx.coroutines.flow.first   // 若原本有就保留
```

### 删掉的东西

- `KEY_BOOKS` 常量

---

## 完成任务后的验证（**必须做，按顺序**）

### 1. 编译

```powershell
cd "C:\Users\LY\Documents\Zcode\4. Calm\calm"
.\gradlew.bat :app:compileDebugKotlin --console=plain
```

期望：`BUILD SUCCESSFUL`。**报错就停下报告，不要瞎改。**

### 2. 单测

```powershell
.\gradlew.bat :app:testDebugUnitTest --console=plain
```

期望：`BUILD SUCCESSFUL`，且 `tests=77 failures=0`（现有 77 个用例，不许减少）。

### 3. 自查清单（逐条在报告里回答）

- [ ] `RssSourceStore` 的 4 个调用点签名未变
- [ ] `ScriptMarket.installedFlow` 仍返回 `Flow<Map<String, String>>`
- [ ] `BookshelfStore.encode` / `decode` 仍是 public、签名未变（DataBackup 依赖）
- [ ] `BookshelfStore.replaceAll` 的 `lastChapter * 100000 + lastPosition` 比较逻辑一字未改
- [ ] `ShelfBook` 的 6 个字段名未改
- [ ] 三个 `KEY_*` 常量都删了
- [ ] 没有新增任何依赖库

---

## 报告格式（严格按此输出，不要加别的内容）

```
【任务 1 RssSourceStore】
改动行数：
编译：通过 / 失败
遇到的问题：

【任务 2 ScriptMarket】
改动行数：
编译：通过 / 失败
遇到的问题：

【任务 3 BookshelfStore】
改动行数：
编译：通过 / 失败
遇到的问题：

【验证】
compileDebugKotlin：BUILD SUCCESSFUL / 失败
testDebugUnitTest：tests=__ failures=__
自查清单：逐条 通过/不通过
```

---

## 禁止事项（违反即返工）

1. **不许改本文没提的文件**（尤其 `JsonListStore.kt`、`DataBackup.kt`、`ShelfBook` 定义）
2. **不许改方法签名**（`encode`/`decode`/`installedFlow`/`feedsFlow` 的返回类型一个都不能动）
3. **不许 git commit / git push**
4. **不许新增依赖**（不要引入 kotlinx.serialization / Gson）
5. **不许「顺手优化」**别处的代码
6. **不许改 `JsonListStore.kt`** —— 它是公共工具，改它影响另外三个已迁移模块
