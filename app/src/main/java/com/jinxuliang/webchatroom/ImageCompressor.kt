package com.jinxuliang.webchatroom

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.ByteArrayOutputStream

/**
 * 发送前整理图片：白名单之外的格式一律转码，白名单内的超大图缩到最长边 [MAX_DIMENSION]
 * 重编，小图原样保留。
 *
 * 为什么要转码而不是直接发：WebChatRoom 有三个端，Vue 用 `<img>` 渲染、WPF 走 MediaFoundation
 * 解码，HEIC 两边都不吃，WEBP/TIFF 至少 WPF/浏览器有一边不吃；而发送方自己用 BitmapFactory
 * 看却完全正常——坏图只在别人那边显形，本机永远发现不了。
 *
 * 判断能否直接发用的是白名单而不是黑名单：类型认不出来（通配的 image 类型、空字符串、
 * 奇怪厂商 MIME）统统走转码，宁可多转一次，也不放一张对面渲染不出来的图出去。
 */
object ImageCompressor {
    private const val THRESHOLD_BYTES = 256 * 1024
    private const val MAX_DIMENSION = 1600
    private const val QUALITY = 80

    /** 浏览器 `<img>` 和 WPF 的解码器都认、且 Android 自己也能解的格式，可以直接透传。 */
    private val PASS_THROUGH_TYPES = setOf("image/jpeg", "image/png", "image/gif", "image/bmp")

    /** 只有这些源格式本身可能带透明通道，JPEG/HEIC 之类无从谈起，不用白问 bitmap。 */
    private val ALPHA_CAPABLE_TYPES = setOf("image/png", "image/webp", "image/gif", "image/tiff")

    /**
     * 整理成要发出去的字节与 MIME。
     *
     * @param contentType `resolver.getType(uri)` 的结果，取不到时传通配的 image 类型即可，按未知处理
     * @return null 表示本机 BitmapFactory 也解不开这份数据，转不成对面认得的格式，调用方应当拒发
     */
    fun prepareForSend(data: ByteArray, contentType: String): Pair<ByteArray, String>? {
        // 先归一化再判断：image/jpg 和 image/pjpeg 是同一份 JPEG 数据的老写法，
        // 原样写进 MIME 发给按类型分派的端，对面未必认得这两个别名
        val type = when (contentType.lowercase()) {
            "image/jpg", "image/pjpeg" -> "image/jpeg"
            else -> contentType.lowercase()
        }

        if (type in PASS_THROUGH_TYPES) {
            if (data.size <= THRESHOLD_BYTES) return data to type
            // 格式本身对面认得，只是太大要压；万一解不开就退回原样，原样发出去对面照样显示得出来
            return encodeAsImage(data, type) ?: (data to type)
        }

        // HEIC / WEBP / AVIF / TIFF / 未知类型：只能转码，转不了就不发
        return encodeAsImage(data, type)
    }

    /**
     * 解码 → 需要时缩到最长边 [MAX_DIMENSION] → 编码。带透明通道的输 PNG，其余输 JPEG。
     * 解不开或编码失败返回 null。
     */
    private fun encodeAsImage(data: ByteArray, type: String): Pair<ByteArray, String>? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            val width = bounds.outWidth
            val height = bounds.outHeight
            if (width <= 0 || height <= 0) return null

            // 取最大的 2 的幂采样率，使解码后最长边仍 >= MAX_DIMENSION，兼顾内存与精度
            var sampleSize = 1
            val maxDim = maxOf(width, height)
            while (maxDim / (sampleSize * 2) >= MAX_DIMENSION) sampleSize *= 2

            val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size, options) ?: return null
            // 两个条件一起看才准：hasAlpha() 只说明解出来的位图带 alpha 通道，有些机型解 JPEG 也给出
            // 带通道的位图；再要求源格式本来就可能带透明，才不至于把普通照片存成体积大几倍的 PNG
            val keepAlpha = type in ALPHA_CAPABLE_TYPES && bitmap.hasAlpha()

            val scale = MAX_DIMENSION.toFloat() / maxOf(bitmap.width, bitmap.height)
            val scaled = if (scale < 1f) {
                val newWidth = (bitmap.width * scale).toInt().coerceAtLeast(1)
                val newHeight = (bitmap.height * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(bitmap, newWidth, newHeight, true)
            } else {
                bitmap
            }

            // JPEG 编码器不处理 alpha，直接压会把透明区域写成底色，贴纸和图标就糊了；
            // 这种图改走 PNG，它同样在三个端都能显示，只是体积大一些
            val format = if (keepAlpha) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            val mime = if (keepAlpha) "image/png" else "image/jpeg"

            val output = ByteArrayOutputStream()
            val written = scaled.compress(format, QUALITY, output)
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()

            if (written && output.size() > 0) output.toByteArray() to mime else null
        } catch (e: Throwable) {
            // 解不开一律报 null，不在这里偷偷退回原图：要不要拿原图顶上去由调用方按来源格式决定。
            // 兜 Throwable 是因为解码内存不足抛的是 OutOfMemoryError，不属于 Exception，
            // 只兜 Exception 等于把 IO 协程连整个进程一起崩掉
            null
        }
    }
}
