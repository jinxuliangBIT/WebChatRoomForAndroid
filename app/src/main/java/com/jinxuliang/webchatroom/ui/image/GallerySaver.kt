package com.jinxuliang.webchatroom.ui.image

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.OutputStream

/**
 * 将 Bitmap 保存到系统相册。
 * 使用 MediaStore API 将图片插入到 Pictures/WebChatRoom 目录。
 * @return 保存成功返回 true，失败返回 false
 */
fun saveBitmapToGallery(context: Context, bitmap: Bitmap): Boolean {
    return insertIntoGallery(context, "ImageViewer") { outputStream ->
        bitmap.compress(Bitmap.CompressFormat.JPEG, 100, outputStream)
    } != null
}

/**
 * 将照片从临时文件保存到系统相册。
 * 使用 MediaStore API 将图片插入到系统图片库中。
 * @return 保存成功返回新的 Uri，失败返回 null
 */
fun saveToGallery(context: Context, sourceUri: Uri): Uri? {
    return try {
        // 先读出源数据再插入：读失败时不留 MediaStore 孤儿条目
        val inputStream = context.contentResolver.openInputStream(sourceUri) ?: return null
        val bytes = inputStream.use { it.readBytes() }
        insertIntoGallery(context, "CameraDebug") { outputStream ->
            outputStream.write(bytes)
        }
    } catch (e: Exception) {
        Log.e("CameraDebug", "保存到相册失败: ${e.message}", e)
        null
    }
}

/**
 * 共用的 MediaStore 插入流程：建 pending 条目 → 写入内容 → 解除 pending 发布。
 * 写入动作由调用方提供；插入失败、输出流打不开或写入抛异常都返回 null。
 */
private fun insertIntoGallery(context: Context, logTag: String, write: (OutputStream) -> Unit): Uri? {
    return try {
        val contentValues = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "CHAT_${System.currentTimeMillis()}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/WebChatRoom")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val resolver = context.contentResolver
        val imageUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, contentValues)
            ?: return null

        resolver.openOutputStream(imageUri)?.use { outputStream ->
            write(outputStream)
        } ?: return null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            contentValues.clear()
            contentValues.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(imageUri, contentValues, null, null)
        }

        imageUri
    } catch (e: Exception) {
        Log.e(logTag, "保存到相册失败: ${e.message}", e)
        null
    }
}