# 验证机制事件日志

> 记录机制**实际拦到/漏掉**了什么，用于评估效果。
> 由 `scripts/verify-tracking.ps1 -Event ...` 追加。

| 时间 | 事件 | 机制 | 说明 | commit |
|---|---|---|---|---|
| 2026-12-06 14:06 | intercept | verify-gate | 端到端测试：故意注入禁用符号后 git commit 被钩子拒绝 | 7e32c54 |
| 2026-12-06 14:06 | intercept | jacoco-report | 发现 UrlCleaner 行覆盖 100% 但注入点只捕 6/7，定位到 testNonHttpInput 输入太弱 | 7e32c54 |
| 2026-12-06 14:06 | intercept | bench-redgreen | 证明三个模型的测试都不是空壳，纠正了「测试质量差」的误判 | 7e32c54 |
| 2026-12-06 14:06 | intercept | bench-coverage | 发现 C3(Version/4.0) 是三个模型共同盲区 | 7e32c54 |
| 2026-12-06 14:06 | falsepositive | verify-gate | 文档章节引用检查初版误报率超过 50%，已降级为仅提示 | 7e32c54 |
| 2026-12-06 14:06 | skip | bench-coverage | 2-A 三道 SKIP：原本就失败，无 green 起点 | 7e32c54 |
| 2026-12-06 14:06 | intercept | bench-verify-tests | 人眼给 30b 写测试 18/18，实跑只有 2/3 题通过 | 7e32c54 |
| 2026-12-06 14:06 | intercept | 补测实跑 | 28 个新测试首跑 11 个断言失败，抓出我 3 次错误假设 | 7e32c54 |
