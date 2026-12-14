package com.jinxuliang.webchatroom.ui.common

import android.widget.TextView
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import io.noties.markwon.Markwon
import io.noties.markwon.ext.tables.TablePlugin

/**
 * 使用 Markwon 渲染 Markdown 文本。
 * 通过 AndroidView 包裹 TextView，每次文本变化时重新解析。
 */
@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier
) {
    AndroidView(
        factory = { context ->
            TextView(context).apply {
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
            }
        },
        update = { textView ->
            val markwon = Markwon.builder(textView.context)
                .usePlugin(TablePlugin.create(textView.context))
                .build()
            textView.text = markwon.toMarkdown(markdown)
        },
        modifier = modifier
    )
}