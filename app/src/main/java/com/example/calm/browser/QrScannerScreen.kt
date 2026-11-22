package com.example.calm.browser

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.RGBLuminanceSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

/**
 * 全屏二维码扫描（CameraX 预览 + ZXing 解码）
 * - 支持相机实时扫码
 * - 支持从相册选择二维码图片解析（自动尝试四个旋转方向）
 */
@Composable
fun QrScannerScreen(
    onResult: (String) -> Unit,
    onExit: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasPermission = it
    }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                val text = withContext(Dispatchers.IO) { decodeQrFromUri(context, uri) }
                if (text != null) onResult(text) else Unit
            }
        }
    }

    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        if (hasPermission) {
            CameraPreviewWithAnalyzer(
                onDecoded = { text -> onResult(text) }
            )
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("需要相机权限才能扫码", color = Color.White)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { permissionLauncher.launch(Manifest.permission.CAMERA) }) {
                        Text("授予相机权限")
                    }
                }
            }
        }

        // 顶部操作栏
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 4.dp)
        ) {
            IconButton(onClick = onExit) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "退出", tint = Color.White)
            }
            Text("扫一扫", color = Color.White, fontSize = 16.sp, modifier = Modifier.weight(1f))
            IconButton(onClick = { pickImage.launch("image/*") }) {
                Icon(Icons.Default.PhotoLibrary, contentDescription = "相册识别", tint = Color.White)
            }
        }

        // 扫描提示
        Text(
            text = "对准二维码即可自动识别",
            color = Color.White.copy(alpha = 0.8f),
            fontSize = 13.sp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 32.dp)
        )
    }
}

/** 相机预览 + 逐帧 ZXing 解码（RGBA 帧转 RGB 亮度源） */
@Composable
private fun CameraPreviewWithAnalyzer(onDecoded: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val reader = remember { MultiFormatReader() }
    var handled by remember { mutableStateOf(false) }

    DisposableEffect(Unit) {
        onDispose {
            executor.shutdown()
            runCatching { ProcessCameraProvider.getInstance(context).get().unbindAll() }
        }
    }

    AndroidView(
        factory = { ctx -> PreviewView(ctx) },
        modifier = Modifier.fillMaxSize(),
        update = { previewView ->
            val providerFuture = ProcessCameraProvider.getInstance(context)
            providerFuture.addListener({
                runCatching {
                    val provider = providerFuture.get()
                    val preview = Preview.Builder().build().also {
                        it.setSurfaceProvider(previewView.surfaceProvider)
                    }
                    val analysis = ImageAnalysis.Builder()
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    analysis.setAnalyzer(executor) { proxy ->
                        if (!handled) {
                            val text = decodeFrame(reader, proxy)
                            if (text != null) {
                                handled = true
                                onDecoded(text)
                            }
                        }
                        proxy.close()
                    }
                    provider.unbindAll()
                    provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        analysis
                    )
                }
            }, ContextCompat.getMainExecutor(context))
        }
    )
}

/** 单帧解码：RGBA → 像素数组 → ZXing 亮度源 */
private fun decodeFrame(reader: MultiFormatReader, proxy: ImageProxy): String? = runCatching {
    val plane = proxy.planes[0].buffer
    plane.rewind()
    val width = proxy.width
    val height = proxy.height
    val pixels = IntArray(width * height)
    for (i in 0 until width * height) {
        val base = i * 4
        pixels[i] = (0xFF shl 24) or
            ((plane[base].toInt() and 0xFF) shl 16) or
            ((plane[base + 1].toInt() and 0xFF) shl 8) or
            (plane[base + 2].toInt() and 0xFF)
    }
    val source = RGBLuminanceSource(width, height, pixels)
    val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true
    )
    reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
}.getOrNull()

/** 相册图片解码（自动尝试四个旋转方向 + 双二值化算法） */
private fun decodeQrFromUri(context: android.content.Context, uri: Uri): String? = runCatching {
    val bitmap = context.contentResolver.openInputStream(uri)?.use { input ->
        BitmapFactory.decodeStream(input)
    } ?: return null
    val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true
    )
    var rotated = bitmap
    val reader = MultiFormatReader()
    for (attempt in 0 until 4) {
        val pixels = IntArray(rotated.width * rotated.height)
        rotated.getPixels(pixels, 0, rotated.width, 0, 0, rotated.width, rotated.height)
        val source = RGBLuminanceSource(rotated.width, rotated.height, pixels)
        val binary = BinaryBitmap(HybridBinarizer(source))
        val result = runCatching { reader.decode(binary, hints) }.getOrNull()
            ?: runCatching { reader.decode(BinaryBitmap(GlobalHistogramBinarizer(source)), hints) }.getOrNull()
        if (result != null) return result.text
        // 旋转 90° 重试
        val matrix = android.graphics.Matrix()
        matrix.postRotate(90f)
        rotated = Bitmap.createBitmap(rotated, 0, 0, rotated.width, rotated.height, matrix, true)
    }
    null
}.getOrNull()
