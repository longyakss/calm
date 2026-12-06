**不通过**

**触发输入**：`"https://a.cn/x?scm=1&keep=2"`

**期望行为**：返回 `"https://a.cn/x?keep=2"`

**实际行为**：返回 `"https://a.cn/x?scm=1&keep=2"`

---

**理由**：

代码中对查询参数的过滤逻辑有误。当前的 `filter` 条件是：

```kotlin
name !in exactParams || prefixParams.none { name.startsWith(it) }
```

这个逻辑是 **错误的**，因为 `||` 表示“只要满足任意一个条件就保留”，而根据需求，**只有当参数名既不在精确表中，也不匹配任何前缀时才保留**。因此，正确的逻辑应是：

```kotlin
name !in exactParams && prefixParams.none { name.startsWith(it) }
```

当前的 `||` 会导致 **保留那些在精确表中或不匹配任何前缀的参数**，这与需求中的“两个条件满足任意一个就删”相违背。

例如，对于参数 `scm`，它在 `exactParams` 中，应该被删除，但当前逻辑会保留它，导致错误结果。
