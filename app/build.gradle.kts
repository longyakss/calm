plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

import java.util.Properties

/**
 * 签名配置（密钥绝不入库）：
 * - 本地：keystore.properties（含 storePassword/keyAlias/keyPassword）+ release.keystore 放在 calm/ 下，
 *   两者都在 .gitignore 里；参考 keystore.properties.example
 * - CI：GitHub Actions Secrets 注入同名环境变量，并把 keystore 解码成 release.keystore
 * - 两者都没有时：release 不打签名（仅调试用），保证 assembleRelease 不中断
 */
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val ksStorePassword: String? = keystoreProps.getProperty("storePassword")
    ?: System.getenv("CALM_STORE_PASSWORD")
val ksKeyAlias: String? = keystoreProps.getProperty("keyAlias")
    ?: System.getenv("CALM_KEY_ALIAS")
val ksKeyPassword: String? = keystoreProps.getProperty("keyPassword")
    ?: System.getenv("CALM_KEY_PASSWORD")
val ksFile = rootProject.file("release.keystore")
val hasSigning = ksFile.exists() && !ksStorePassword.isNullOrBlank() && !ksKeyAlias.isNullOrBlank()

android {
    namespace = "com.example.calm"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.example.calm"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "0.2.1"
        // androidTest 需要 AndroidJUnitRunner（默认的 InstrumentationTestRunner 在新系统上已不存在）
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasSigning) {
            create("release") {
                storeFile = ksFile
                storePassword = ksStorePassword
                keyAlias = ksKeyAlias
                keyPassword = ksKeyPassword ?: ksStorePassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            isShrinkResources = false // 资源收缩需配合 R8;开 R8 时一并打开
            if (hasSigning) signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true // WebDebugBridge 用 BuildConfig.DEBUG 门控（release 不编译进来）
    }
}
kotlin {
    jvmToolchain(17)
}
dependencies {
    // 1. AndroidX 核心与生命周期
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("androidx.activity:activity-compose:1.9.1")

    // 2. Jetpack Compose UI 与 Material3 (解决 MainActivity 报错的核心)
    val composeBom = platform("androidx.compose:compose-bom:2024.08.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-core") // 常用图标;扩展图标在 ui/icons/ExtraIcons.kt 本地定义
    implementation("androidx.navigation:navigation-compose:2.7.7") // 页面路由跳转

    // 3. 网络请求 OkHttp (支撑 NetworkClient 抗弱网与下载器)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")

    // 4. Media3 视频与音频播放引擎 (支撑阶段二播放器与 m3u8)
    val media3Version = "1.4.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    implementation("androidx.media3:media3-exoplayer-hls:$media3Version") // m3u8 流媒体支持
    implementation("androidx.media3:media3-ui:$media3Version")
    implementation("androidx.media3:media3-session:$media3Version") // 后台/熄屏播放控制
    implementation("androidx.media3:media3-datasource-okhttp:$media3Version") // 复用 OkHttp 抗弱网数据源

    // 5. 后台任务 WorkManager (支撑阶段三断网重连与后台下载)
    implementation("androidx.work:work-runtime-ktx:2.9.1")

    // 6. 本地数据库 Room (保存下载记录、书架、阅读器独立配置)
    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    // 注意：如果 app/build.gradle.kts 顶部 plugins 里配置了 ksp，请取消下面这行的注释；如果没配 ksp，保持注释即可，不影响当前运行
    ksp("androidx.room:room-compiler:$roomVersion")

    // 7. DataStore (轻量级键值对存储，保存夜间护眼遮罩与主题色)
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // 8. 图片异步加载 Coil (网页抓图、书封预览)
    implementation("io.coil-kt:coil-compose:2.7.0")

    // 9. 压缩包解压 Zip4j (文件管理解压与批量抓图打包)
    implementation("net.lingala.zip4j:zip4j:2.11.5")
    // 7.5.5 → 7.6.1（2026-12-06 安全升级：7.5.5 存在已披露漏洞，需 ≥7.5.10；7.6.1 为 7.x 末版，
    // 避免跨大版本 8.x 的 API 变更）。RAR4 免解压(功能清单 #2;RAR5 不支持)
    implementation("com.github.junrar:junrar:7.6.1")
    implementation("org.apache.commons:commons-compress:1.26.2") // 7z 免解压
    implementation("commons-io:commons-io:2.15.1") // compress 1.26 必需运行时依赖
    // 2026-12-06 移除 commons-lang3：全项目零引用（grep commons.lang3 无命中），
    // 且不属于 commons-compress 的传递依赖，删除后不影响 7z 解压。

    // 10. Google ML Kit 离线双语翻译 + 语言检测 (支撑阶段六网页翻译)
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.mlkit:language-id:17.0.1")

    // 11. 指纹/生物识别验证 (支撑密码管理器)
    implementation("androidx.biometric:biometric:1.1.0")

    // 12/13. 二维码生成与扫一扫已移除（用不上，同时去掉 zxing + CameraX 依赖）

    // 14. WebView 增强 (GitHub 直连加速 ProxyController 接管)
    implementation("androidx.webkit:webkit:1.12.1")

    // 15. MP4 合并 (YouTube 音视频双流下载后合成完整 mp4)
    implementation("com.googlecode.mp4parser:isoparser:1.1.22")


    // 调试工具
    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // ===== 单元测试（纯 JVM：./gradlew :app:testDebugUnitTest）=====
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
    // JVM 单元测试里 android.jar 的 org.json 是桩实现（调用即抛 "not mocked"），
    // 用官方 org.json 覆盖，才能测 JsonListStore 这类纯 JSON 编解码逻辑
    testImplementation("org.json:json:20240303")
    // JVM 单测里 android.jar 的 org.xmlpull.v1.XmlPullParserFactory 是桩实现（调用即抛 "Stub!"），
    // BookParser.parsePptx 依赖它解析幻灯片 XML。
    // 需要两个包：
    //   xmlpull —— 提供 org.xmlpull.v1 接口 + XmlPullParserFactory 的 JVM 实现
    //   kxml2   —— 提供具体的 Parser 实现（org.kxml2.io.KXmlParser）
    // 与 Android 内置的实现同源（Android 就是用 kxml2 改的），行为一致。
    // 只在 test 配置引入，不进 APK。
    testImplementation("xmlpull:xmlpull:1.1.3.1")
    testImplementation("net.sf.kxml:kxml2:2.3.0")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")
    // Compose UI 设备测试（createComposeRule）：给 Compose 层的交互约束补回归，如 ui/TouchIsolationTest
    androidTestImplementation(composeBom)
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}

// ============================================================
//  JaCoCo 行覆盖率（2026-12-06 引入）
//
//  目的：bench-coverage.ps1 的「覆盖率」是「我设计的注入点里测试捕获了几个」，
//  不是真正的代码行覆盖。这里补上行的维度。
//
//  用法：
//    ./gradlew :app:testDebugUnitTest :app:jacocoTestReport
//    报告：app/build/reports/jacoco/testDebugUnitTest/html/index.html
//    XML：app/build/reports/jacoco/testDebugUnitTest/testDebugUnitTest.xml
//         （jacoco-report.ps1 解析这个，与注入点覆盖率对照）
//
//  注意 Kotlin 的两个坑：
//    1. 编译器会生成大量合成类/方法（$default、$lambda$、Companion），
//       不排除会把覆盖率虚高。下面用全限定名排除。
//    2. Android 的 R/BuildConfig 也是生成物，一并排除。
// ============================================================
plugins.apply("jacoco")

// 用类型化访问代替 jacoco { } 扩展块：apply 之后扩展已存在，但 Kotlin DSL 的
// 访问器生成依赖 plugins {} 声明，直接 extensions.getByType 更稳。
extensions.configure<JacocoPluginExtension> {
    toolVersion = "0.8.12"
}

tasks.withType<Test>().configureEach {
    extensions.configure<JacocoTaskExtension> {
        isIncludeNoLocationClasses = true
        // JDK 17 + JaCoCo 0.8.12：需要排除 JDK 自身类，否则 instrumentation 会失败
        excludes = listOf("jdk.internal.*")
    }
}

// 只对 debug 变体生成（release 单测结果意义不大，且更慢）
// 注意：不用 androidComponents.onVariants —— 实测在 AGP 8.13 里注册的 task
// 不会出现在 :app:tasks 列表中（variant API 的时机与 Kotlin DSL 访问器不匹配）。
// 直接用 afterEvaluate + 固定任务名，简单且可验证。
afterEvaluate {
    val variantName = "debug"
    val testTask = tasks.findByName("testDebugUnitTest") ?: return@afterEvaluate

    tasks.register<JacocoReport>("jacocoTestReport") {
        group = "verification"
        description = "Generate JaCoCo 行覆盖率报告（debug 单元测试）"
        dependsOn(testTask)

        // 类目录：Kotlin 编译输出 + Java 输出
        val kotlinClasses = fileTree(file("$buildDir/tmp/kotlin-classes/$variantName")) {
            exclude(exclusions())
        }
        val javaClasses = fileTree(file("$buildDir/intermediates/javac/$variantName/classes")) {
            exclude(exclusions())
        }
        classDirectories.setFrom(files(kotlinClasses, javaClasses))

        sourceDirectories.setFrom(files("src/main/java", "src/main/kotlin"))

        // 执行数据：实测 AGP 8.13 把 .exec 放在 build/jacoco/ 下，
        // 不是文档里常提的 outputs/unit_test_code_coverage/。
        // 用 fileTree 递归找，两个位置都覆盖，避免 AGP 版本变动后再挂。
        executionData.setFrom(
            fileTree(file("$buildDir")) {
                include("jacoco/*.exec")
                include("outputs/**/*.exec")
                include("intermediates/**/*.exec")
            }
        )

        reports {
            xml.required.set(true)
            html.required.set(true)
            csv.required.set(false)
        }
    }
}

/**
 * JaCoCo 排除规则。
 * 这里排除的是「不属于被测逻辑」的生成物/框架代码，不是「难测的代码」——
 * 后者故意排除会让覆盖率虚高，那是自欺欺人。
 */
fun exclusions(): List<String> = listOf(
    // ---- Kotlin 编译器合成 ----
    "**/R.class",
    "**/R$*.class",
    "**/BuildConfig.*",
    "**/Manifest*.*",
    "**/*\$Companion.class",
    "**/*\$WhenMappings.class",
    "**/*\$inlined\$*.class",
    // ---- Compose 编译器生成的合成方法 ----
    "**/ComposableSingletons\$*",
    // ---- 纯 UI 层（Compose 需要 instrumentation 才能覆盖，JVM 单测覆盖不到）----
    "**/ui/**",
    "**/*Screen.class",
    "**/*Screen$*",
    "**/*Sheet.class",
    "**/*Sheet$*",
    "**/*Dialog.class",
    "**/*Dialog$*"
)
