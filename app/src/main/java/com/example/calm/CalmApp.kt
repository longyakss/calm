package com.example.calm

import android.app.Application
import coil.ImageLoader
import coil.Coil
import kotlinx.coroutines.launch
import com.example.calm.core.initRemoteConfig

/**
 * 全局 Application：注册带防盗链 Referer 的 Coil ImageLoader。
 * 漫画模式/批量抓图等场景用 AsyncImage 加载外站图片，
 * 部分图床（如轻小说文库 img3.readpai.com）无 Referer 直接 403。
 */
class CalmApp : Application() {

    /** 应用级后台协程域（只放进程生命周期内的初始化，不承载任何 UI 逻辑） */
    private val appScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )

    override fun onCreate() {
        super.onCreate()
        // 崩溃捕获必须最先安装：之后任何初始化崩了都能记录
        com.example.calm.core.CrashReporter.install(this)
        com.example.calm.core.LogStore.init(this)
        // 身份态（当前身份 + 身份列表）后台加载（2026-12-04 Code Review 问题 2①）。
        // 原先在 MainActivity.onCreate 里 runBlocking 等 DataStore 读盘，主线程被卡到首帧之后；
        // 挪到 Application 并放到后台：activeIdCached 有默认值（default 身份），
        // 首帧先按默认身份渲染，load() 写回 Compose 状态后浏览器容器自动切到真实身份。
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.example.calm.identity.IdentityManager.load(this@CalmApp) }
                .onFailure { com.example.calm.core.LogStore.log(this@CalmApp, "App", "身份态加载失败：${it.message}") }
        }
        // 远程配置：注入 appContext + 启动先载缓存（首帧可用），后台刷新拉最新（定版 #2）
        com.example.calm.core.RemoteConfig.appContext = this
        appScope.initRemoteConfig(this)
        // 回收站超期清理（定版 #13）：启动后台清掉超过保留天数的条目，静默失败不打扰用户
        appScope.launch {
            runCatching { com.example.calm.files.TrashStore.purgeExpired(this@CalmApp) }
        }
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
