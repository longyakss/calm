fun suggestFileName(url: String, title: String, type: String, resolutionFromUrl: String?, count: Int): String {
    val base = title.ifBlank {
        url.substringBefore('?').substringAfterLast('/')
    }
        .replace(Regex("\\s*[-–|]\\s*(YouTube|Bilibili|哔哩哔哩|bilibili)\\s*$"), "")
        .replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
        .take(30)
        .ifBlank { "资源" }
    val ext = url.substringBefore('?')
        .substringAfterLast('.', "")
        .lowercase()
        .takeIf { it.length in 1..5 && it !in setOf("php", "html", "aspx", "jsp") }
        ?: when (type) {
            "video" -> "mp4"
            "audio" -> "mp3"
            else -> "pdf"
        }
    val typeLabel = when (type) {
        "video" -> "视频"
        "audio" -> "音频"
        "doc" -> "文档"
        else -> ""
    }
    return when {
        resolutionFromUrl != null -> "《" + base + "》_" + resolutionFromUrl + "." + ext
        count > 1 -> "《" + base + "》_" + typeLabel + count + "." + ext
        else -> "《" + base + "》." + ext
    }
}
