package com.example.calm

import android.app.Application
import coil.ImageLoader
import coil.Coil

/**
 * 全局 Application：注册带防盗链 Referer 的 Coil ImageLoader。
 * 漫画模式/批量抓图等场景用 AsyncImage 加载外站图片，
 * 部分图床（如轻小说文库 img3.readpai.com）无 Referer 直接 403。
 */
class CalmApp : Application() {

    override fun onCreate() {
        super.onCreate()
        // 崩溃捕获必须最先安装：之后任何初始化崩了都能记录
        com.example.calm.core.CrashReporter.install(this)
        com.example.calm.core.LogStore.init(this)
        Coil.setImageLoader(
            ImageLoader.Builder(this)
                .okHttpClient {
                    okhttp3.OkHttpClient.Builder()
                        .addInterceptor(ImageRefererInterceptor)
                        .build()
                }
                .crossfade(false)
                .build()
        )
    }
}

/**
 * 图片防盗链 Referer 注入：按图床域名映射 Referer（站点根页即可）。
 * 命中规则才注入，未命中的图床行为不变。
 */
object ImageRefererInterceptor : okhttp3.Interceptor {

    /** 图床域名后缀 → Referer */
    private val refererByHost = mapOf(
        // 轻小说文库/哔哩轻小说 图床
        "readpai.com" to "https://www.bilinovel.net/",
    )

    override fun intercept(chain: okhttp3.Interceptor.Chain): okhttp3.Response {
        val url = chain.request().url
        val referer = refererByHost.entries.firstOrNull { url.host.endsWith(it.key) }?.value
        return if (referer != null) {
            chain.proceed(
                chain.request().newBuilder()
                    .header("Referer", referer)
                    .header("User-Agent",
                        "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36")
                    .build()
            )
        } else {
            chain.proceed(chain.request())
        }
    }
}
