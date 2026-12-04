package com.example.calm.core

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import java.io.File

/**
 * 全项目唯一的「存储根目录」决策点。
 *
 * 合并前存在 5 份各自实现的同一段逻辑（2026-12-04 深度 Code Review 问题 3a）：
 *  - `DownloadManager.downloadDir()`      → `Download/<类型文件夹>`
 *  - `CalmWebViewContainer.saveFile()`    → `Download/Documents`
 *  - `MainActivity.offlineSaveDir()`      → `Download/离线保存`
 *  - `BatchImageGrabberSheet`             → `Download/Calm`
 *  - `DataBackup.exportDir()`             → `Download/Documents`
 *
 * 它们都是同一个**权限模型**，不是业务逻辑：
 * ```
 * 有全盘管理权限 → 写公共 Download（用户可见、可被其他应用读取）
 * 无权限        → 写应用专属外部目录（无需权限、卸载即删）
 * ```
 * 一旦有一处写错，表现是「文件保存成功但用户找不到」，属于最难排查的一类 bug，所以必须单点定义。
 */
object StorageDirs {

    /** 子目录名：网页保存 / 脚本产物（沿用旧实现 CalmWebViewContainer.saveFile 与 DataBackup 的目录） */
    const val SUB_DOCUMENTS = "Documents"

    /** 子目录名：整页离线保存（沿用旧实现 MainActivity.offlineSaveDir） */
    const val SUB_OFFLINE_PAGE = "离线保存"

    /** 子目录名：批量抓图打包产物 */
    const val SUB_IMAGE_GRAB = "Calm"

    /**
     * 是否已获得「全盘文件管理」能力。
     *
     * - API 30+：MANAGE_EXTERNAL_STORAGE（Settings 页授权，非运行时权限）
     * - API 29 及以下：WRITE_EXTERNAL_STORAGE 运行时权限（manifest 已按 maxSdkVersion=32 声明）
     *
     * 旧实现中 DownloadManager / CalmWebViewContainer / BatchImageGrabberSheet / DataBackup 四份都只判断了
     * API 30+ 分支，在 Android 10 及以下恒为 false——行为上等价于「永远写应用专属目录」，
     * 这里补齐低版本分支，使低版本获得全盘权限时也能写公共 Download。
     */
    fun hasFullAccess(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.WRITE_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }

    /**
     * 公共 Download 根目录（仅在 [hasFullAccess] 为 true 时有意义）。
     *
     * `getExternalStoragePublicDirectory` 自 API 29 起废弃，但全盘权限场景下仍是唯一可用路径；
     * 全项目只在此一处抑制，不再散落 12 处 `@Suppress("DEPRECATION")`。
     */
    @Suppress("DEPRECATION")
    fun publicDownloads(): File =
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    /**
     * 应用专属下载根目录（无全盘权限时的兜底；极少数无外部存储的设备再兜底到内部存储）。
     * 不创建目录，交给 [downloadsSubDir] 统一 `mkdirs()`。
     */
    fun appPrivateDownloads(context: Context): File =
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir

    /**
     * 下载区的根目录（不创建）。
     * 展示「文件存在哪个目录」的提示时用它，避免为了显示路径去读盘。
     */
    fun downloadsRoot(context: Context): File =
        if (hasFullAccess(context)) publicDownloads() else appPrivateDownloads(context)

    /**
     * 取下载区下的一个子目录，**保证已创建**。
     *
     * @param sub 子目录名，如 `"Videos"` / [SUB_DOCUMENTS] / [SUB_OFFLINE_PAGE]；传空串表示 Download 根。
     */
    fun downloadsSubDir(context: Context, sub: String): File {
        val base = downloadsRoot(context)
        return (if (sub.isBlank()) base else File(base, sub)).also { it.mkdirs() }
    }

    /**
     * 应用专属的图片/截图目录，**保证已创建**（[FileManagerScreen] 保存图片用，不涉及全盘权限分支）。
     */
    fun appPicturesDir(context: Context, sub: String = SUB_IMAGE_GRAB): File =
        File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir, sub)
            .also { it.mkdirs() }
}
