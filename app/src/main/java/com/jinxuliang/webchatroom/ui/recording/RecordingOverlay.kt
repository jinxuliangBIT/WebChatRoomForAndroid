package com.jinxuliang.webchatroom.ui.recording

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jinxuliang.webchatroom.audio.AudioRecorderManager
import kotlinx.coroutines.delay

/**
 * 录音中遮罩对话框：全屏半透明背景 + 居中卡片，显示麦克风图标、
 * 随声音强弱变化的呼吸小点动画和“正在录音”提示。
 */
@Composable
fun RecordingOverlay(audioRecorderManager: AudioRecorderManager) {
    // 轮询录音振幅（0f ~ 1f）
    val amplitude by produceState(initialValue = 0f) {
        while (true) {
            value = audioRecorderManager.getMaxAmplitude()
            delay(80)
        }
    }

    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xCC000000))
                .padding(horizontal = 48.dp, vertical = 40.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Filled.Mic,
                contentDescription = "录音中",
                modifier = Modifier.size(80.dp),
                tint = Color.White
            )
            Spacer(modifier = Modifier.height(24.dp))
            BreathingDots(amplitude = amplitude)
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = "正在录音",
                color = Color.White,
                fontSize = 16.sp
            )
        }
    }
}

/**
 * 呼吸小点动画：根据声音振幅动态增减小点数量，直观表达声音强弱。
 * 小点数量在 1 ~ 10 之间随振幅变化，固定宽度防止布局抖动。
 */
@Composable
private fun BreathingDots(amplitude: Float) {
    val maxDots = 10
    val minDots = 1
    val currentDots = (minDots + (maxDots - minDots) * amplitude.coerceAtMost(1f)).toInt()

    val dotSize = 10.dp
    val spacing = 8.dp
    val fixedWidth = (maxDots * dotSize.value + (maxDots - 1) * spacing.value).dp

    Row(
        horizontalArrangement = Arrangement.spacedBy(spacing),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .width(fixedWidth)
            .height(40.dp)
    ) {
        repeat(currentDots) {
            androidx.compose.foundation.Canvas(
                modifier = Modifier.size(dotSize)
            ) {
                drawCircle(color = Color.White)
            }
        }
    }
}