package com.jinxuliang.webchatroom.update

import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * APK 自更新：下载新版本安装包并调起系统安装器。
 * 由 Activity 委托调用，协程作用域仍用调用方的生命周期作用域。
 */
class ApkUpdateManager(private val context: Context) {
    private val httpClient = OkHttpClient()

    /** 清理上次更新后残留的 APK。 */
    fun cleanupResidualApk() {
        File(context.filesDir, "update.apk").delete()
    }

    fun downloadAndInstall(scope: CoroutineScope, downloadUrl: String, onProgress: (Int) -> Unit) {
        val fullUrl = if (downloadUrl.startsWith("http")) downloadUrl else UPDATE_DOMAIN + downloadUrl
        Log.d("UpdateDebug", "下载 URL: $fullUrl")
        onProgress(0)

        scope.launch {
            val file = withContext(Dispatchers.IO) {
                try {
                    val request = Request.Builder().url(fullUrl).build()
                    val response = httpClient.newCall(request).execute()
                    Log.d("UpdateDebug", "HTTP 响应码: ${response.code}")
                    if (!response.isSuccessful) {
                        Log.e("UpdateDebug", "下载失败, HTTP ${response.code}")
                        return@withContext null
                    }
                    val body = response.body

                    val totalBytes = body.contentLength()
                    Log.d("UpdateDebug", "文件总大小: $totalBytes bytes")
                    val file = File(context.filesDir, "update.apk")
                    Log.d("UpdateDebug", "保存路径: ${file.absolutePath}")
                    var downloadedBytes = 0L
                    val buffer = ByteArray(8192)
                    body.byteStream().use { input ->
                        file.outputStream().use { output ->
                            var read: Int
                            while (input.read(buffer).also { read = it } != -1) {
                                output.write(buffer, 0, read)
                                downloadedBytes += read
                                if (totalBytes > 0) {
                                    val percent = (downloadedBytes * 100 / totalBytes).toInt()
                                    onProgress(percent)
                                }
                            }
                        }
                    }
                    onProgress(100)
                    Log.d("UpdateDebug", "下载完成, 文件大小: ${file.length()} bytes, 存在: ${file.exists()}")
                    file
                } catch (e: Exception) {
                    Log.e("UpdateDebug", "下载异常: ${e.message}", e)
                    null
                }
            }

            onProgress(-1)
            if (file != null) {
                Log.d("UpdateDebug", "准备安装 APK")
                installApk()
            } else {
                Log.e("UpdateDebug", "下载结果为 null")
                Toast.makeText(context, "下载失败", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun installApk() {
        val file = File(context.filesDir, "update.apk")
        if (!file.exists()) {
            Toast.makeText(context, "APK 文件不存在", Toast.LENGTH_SHORT).show()
            return
        }

        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            Log.d("UpdateDebug", "APK URI: $uri")
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            Log.d("UpdateDebug", "安装 Intent 已发送")
        } catch (e: Exception) {
            Log.e("UpdateDebug", "启动安装失败: ${e.message}", e)
            Toast.makeText(context, "启动安装失败: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}