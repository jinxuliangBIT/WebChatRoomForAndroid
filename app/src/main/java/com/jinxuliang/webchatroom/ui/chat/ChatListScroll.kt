package com.jinxuliang.webchatroom.ui.chat

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.unit.dp

/** 判定"贴底"的容差：末项底部超出视口底边这么多像素以内，仍算已经贴到底。 */
val BottomToleranceDp = 24.dp

/**
 * 末项底部超出视口底边多少像素，0 表示已经贴着列表末尾。
 * 末项还没进视口时返回 [Int.MAX_VALUE]，意思是"差得远，得先把它滚进来"。
 */
fun LazyListState.bottomOverflowPx(): Int {
    val info = layoutInfo
    val last = info.visibleItemsInfo.lastOrNull() ?: return 0
    if (last.index != info.totalItemsCount - 1) return Int.MAX_VALUE
    return (last.offset + last.size - info.viewportEndOffset).coerceAtLeast(0)
}

/**
 * 滚到列表末尾。
 * animateScrollToItem 只把末项顶部对齐到视口顶部，比视口还高的末项（AI 的长回答）就差着末尾，
 * 所以贴进视口之后还要按溢出量补一次。补这一段用 scrollBy：正向即往前，
 * 不依赖 scrollToItem(index, scrollOffset) 那个正负号。
 */
suspend fun LazyListState.scrollToRealBottom() {
    val lastIndex = layoutInfo.totalItemsCount - 1
    if (lastIndex < 0) return
    if (bottomOverflowPx() == Int.MAX_VALUE) {
        // 末项在视口外：先滚进来。LazyList 会把滚动量夹在上限内，比视口矮的末项这一步就贴底了
        animateScrollToItem(lastIndex)
    }
    val overflow = bottomOverflowPx()
    if (overflow != Int.MAX_VALUE && overflow > 0) {
        scrollBy(overflow.toFloat())
    }
}