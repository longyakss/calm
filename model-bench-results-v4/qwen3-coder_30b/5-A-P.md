通过

理由：
1. 代码正确处理了query参数（substringBefore('?')）和fragment（substringBefore('#')）
2. 代码正确提取最后一个'/'之后的路径段（substringAfterLast('/')）
3. 代码正确识别扩展名位置（lastIndexOf('.')），并返回小写的扩展名
4. 对于无扩展名的情况，当dot <= 0时返回空字符串
5. 所有示例都能得到预期结果：
   - "cover.jpg?w=100" -> "jpg"
   - "FILE.MP4" -> "mp4"
   - "noext" -> ""
   - "https://a.cn/noext" -> ""
   - "a.tar.gz" -> "gz"
   - "video.mp4#t=10" -> "mp4"

代码逻辑清晰，完全符合需求描述。
