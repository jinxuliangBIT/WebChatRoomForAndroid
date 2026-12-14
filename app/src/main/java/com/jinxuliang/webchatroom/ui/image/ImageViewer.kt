package com.jinxuliang.webchatroom.ui.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Save
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 全屏图片查看器：黑色背景占满全屏，图片按屏宽降采样后显示。
 * 支持双指缩放和拖动，点击右上角关闭按钮或按返回键退出。
 */
@Composable
fun ImageViewer(imageData: ByteArray, onDismiss: () -> Unit) {
    val context = LocalContext.current

    // 全屏显示最多用到屏宽，按它采样：原先不带 options 直接解原图，12MP 一次就是几十 MB 常驻
    val targetWidthPx = remember { context.resources.displayMetrics.widthPixels }
    var bitmap by remember(imageData, targetWidthPx) { mutableStateOf<Bitmap?>(null) }
    var isDecoding by remember(imageData, targetWidthPx) { mutableStateOf(true) }

    LaunchedEffect(imageData, targetWidthPx) {
        // 解码移到 IO 线程：压在 remember 里就是在主线程解，点开大图那一下卡的是整界面
        bitmap = withContext(Dispatchers.IO) { decodeViewerBitmap(imageData, targetWidthPx) }
        isDecoding = false
    }
    val viewerBitmap = bitmap

    // 缩放、拖动和旋转状态
    var scale by remember { mutableStateOf(1f) }
    var offsetX by remember { mutableStateOf(0f) }
    var offsetY by remember { mutableStateOf(0f) }
    var rotation by remember { mutableStateOf(0f) }

    // 返回键关闭查看器
    BackHandler(onBack = onDismiss)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    scale = (scale * zoom).coerceIn(1f, 5f)
                    if (scale > 1f) {
                        offsetX += pan.x
                        offsetY += pan.y
                    } else {
                        offsetX = 0f
                        offsetY = 0f
                    }
                }
            }
            .clickable(onClick = onDismiss)
    ) {
        when {
            viewerBitmap != null -> Image(
                bitmap = viewerBitmap.asImageBitmap(),
                contentDescription = "查看大图",
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offsetX,
                        translationY = offsetY,
                        rotationZ = rotation
                    ),
                contentScale = ContentScale.Fit
            )
            isDecoding -> Text(
                text = "图片加载中…",
                color = Color.White,
                fontSize = 16.sp,
                modifier = Modifier.align(Alignment.Center)
            )
            else -> Text(
                text = "[图片加载失败]",
                color = Color.White,
                fontSize = 16.sp,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // 顶部工具栏：旋转、保存、关闭按钮
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 48.dp, end = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // 旋转按钮（每次顺时针旋转90度）
            IconButton(
                onClick = {
                    rotation = (rotation + 90f) % 360f
                    // 旋转90度或270度时宽高互换，重置缩放和偏移
                    if (rotation == 90f || rotation == 270f) {
                        scale = 1f
                        offsetX = 0f
                        offsetY = 0f
                    }
                },
                modifier = Modifier
                    .size(40.dp)
                    .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.RotateRight,
                    contentDescription = "旋转",
                    tint = Color.White,
                    modifier = Modifier.size(24.dp)
                )
            }

            // 保存按钮（保存旋转后的图片到相册）
            IconButton(
                onClick = {
                    if (viewerBitmap != null) {
                        val rotatedBitmap = if (rotation != 0f) {
                            rotateBitmap(viewerBitmap, rotation)
                        } else {
                            viewerBitmap
                        }
                        val saved = saveBitmapToGallery(context, rotatedBitmap)
                        if (saved) {
                            Toast.makeText(context, "图片已保存到相册", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(context, "保存失败", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                modifier = Modifier
                    .size(40.dp)
                    .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
            ) {
                Icon(
                    imageVector = Icons.Filled.Save,
                    contentDescription = "保存",
                    tint = Color.White,
                    modifier = Modifier.size(24.dp)
                )
            }

            // 关闭按钮
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .size(40.dp)
                    .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(20.dp))
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "关闭",
                    tint = Color.White,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}

/**
 * 全屏查看用的降采样解码：采样到"解出来的宽度落在 targetWidthPx ~ 2 倍之间"，失败返回 null。
 * 只在 IO 线程调用。
 */
private fun decodeViewerBitmap(imageData: ByteArray, targetWidthPx: Int): Bitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(imageData, 0, imageData.size, bounds)
        // outWidth 解不出来（数据根本不是图片）时是 -1，循环不进入，后面照样返回 null 走失败提示
        var sampleSize = 1
        while (bounds.outWidth / (sampleSize * 2) >= targetWidthPx) {
            sampleSize *= 2
        }
        val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        BitmapFactory.decodeByteArray(imageData, 0, imageData.size, decodeOptions)
    } catch (e: Throwable) {
        // 这里必须兜 Throwable：解码内存不足抛的是 OutOfMemoryError，不属于 Exception，
        // 漏掉它等于把 IO 协程连整个进程一起崩掉——正是"点开大图闪退"的那一条
        Log.e("ImageViewer", "大图解码失败：${e.javaClass.simpleName} ${e.message}", e)
        null
    }
}

/**
 * 旋转 Bitmap：使用 Matrix 将图片顺时针旋转指定角度。
 * @param bitmap 原始图片
 * @param degrees 旋转角度（顺时针，如 90、180、270）
 * @return 旋转后的新 Bitmap
 */
private fun rotateBitmap(bitmap: Bitmap, degrees: Float): Bitmap {
    val matrix = Matrix().apply { postRotate(degrees) }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
}