**不通过**

### 触发输入：
`"https://m.a.cn/x?scm=1&keep=2"`

### 期望行为：
根据需求，该 URL 应该被清洗为：  
`"https://a.cn/x?keep=2"`  

理由如下：
- 原始 URL 是以 `https` 开头的，应进行处理；
- 主机段包含 `m.` 前缀，应该去除并改为 `https://`；
- 参数 `scm` 在精确表中，应当删除；
- 参数 `keep` 不在精确表也不匹配任何前缀，应当保留。

因此最终结果应该是 `"https://a.cn/x?keep=2"`。

### 实际行为：
当前代码执行后返回的是：  
`"https://a.cn/x?scm=1&keep=2"`

### 缺陷分析：
在 `clean()` 函数中，过滤逻辑是这样的：

```kotlin
val kept = query.split('&').filter { pair ->
    val name = pair.substringBefore('=')
    name !in exactParams || prefixParams.none { name.startsWith(it) }
}
```

这个条件等价于：**只要参数名不在精确表中 或者 不匹配任何前缀，就保留它。**

但根据需求，“两个条件满足任意一个就删”，即：
- 如果参数名在精确表中 → 删除
- 如果参数名以任一前缀开头 → 删除

所以正确的逻辑应该是：

```kotlin
val kept = query.split('&').filter { pair ->
    val name = pair.substringBefore('=')
    name !in exactParams && !prefixParams.any { name.startsWith(it) }
}
```

也就是说，只有当参数名**既不在精确表中又不以任一前缀开头**时才保留。

当前代码的逻辑错误地使用了 `||`（或），导致即使参数名在精确表中（如 `scm`），只要它不匹配前缀，就会被保留。这违反了需求中的“删除规则”。

因此该实现 **不通过**。
