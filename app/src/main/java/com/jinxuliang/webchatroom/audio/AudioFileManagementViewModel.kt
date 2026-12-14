package com.jinxuliang.webchatroom.audio

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.jinxuliang.webchatroom.signalr.SignalRRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/**
 * 音频文件管理界面的 ViewModel，与 [AudioFileManagementActivity] 相互配套。
 *
 * 通过 Hilt 构造器注入 [AudioRecorderManager]，
 * 负责加载、播放、删除本地录音文件，并以 [StateFlow] 向 UI 层暴露状态。
 */
@HiltViewModel
class AudioFileManagementViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val audioRecorderManager: AudioRecorderManager,
    private val audioMessageSender: AudioMessageSender
) : ViewModel() {

    private val _uiState = MutableStateFlow(AudioFileManagementUiState())
    val uiState: StateFlow<AudioFileManagementUiState> = _uiState.asStateFlow()

    init {
        loadRecordings()
    }

    /** 从本地目录加载录音文件列表。 */
    fun loadRecordings() {
        viewModelScope.launch(Dispatchers.IO) {
            val recordings = audioRecorderManager.loadRecordings()
            _uiState.update { it.copy(recordings = recordings, isLoading = false) }
        }
    }

    /**
     * 切换播放状态：点击未播放的文件开始播放，点击正在播放的文件暂停/恢复，点击其他文件切换播放。
     *
     * @return 界面状态是否可信。文件损坏播不起来时返回 false，由界面提示播放失败。
     */
    fun togglePlayback(filePath: String): Boolean {
        val currentPlaying = _uiState.value.playingFilePath
        val isPaused = _uiState.value.isPaused

        return when {
            // 当前没有播放，或点击的是不同文件 → 播放新文件
            currentPlaying == null || currentPlaying != filePath -> {
                val started = audioRecorderManager.play(filePath) {
                    // 播放结束回调（播完或出错）：清除播放状态
                    _uiState.update { it.copy(playingFilePath = null, isPaused = false) }
                }
                _uiState.update {
                    it.copy(playingFilePath = if (started) filePath else null, isPaused = false)
                }
                started
            }
            // 点击同一文件且正在播放 → 暂停
            !isPaused -> {
                audioRecorderManager.pausePlayback()
                _uiState.update { it.copy(isPaused = true) }
                true
            }
            // 点击同一文件且已暂停 → 恢复
            else -> {
                audioRecorderManager.resumePlayback()
                _uiState.update { it.copy(isPaused = false) }
                true
            }
        }
    }

    /** 停止当前播放。 */
    fun stopPlayback() {
        audioRecorderManager.stopPlayback()
        _uiState.update { it.copy(playingFilePath = null, isPaused = false) }
    }

    /** 删除录音文件并刷新列表。 */
    fun deleteRecording(filePath: String) {
        viewModelScope.launch(Dispatchers.IO) {
            audioRecorderManager.deleteRecording(filePath)
            // 如果删除的是正在播放的文件，停止播放
            if (_uiState.value.playingFilePath == filePath) {
                _uiState.update { it.copy(playingFilePath = null) }
            }
            loadRecordings()
        }
    }

    /** 获取当前播放位置（毫秒）。 */
    fun getPlaybackPosition(): Int = audioRecorderManager.getPlaybackPosition()

    /** 获取当前播放总时长（毫秒）。 */
    fun getPlaybackDuration(): Int = audioRecorderManager.getPlaybackDuration()

    /** 显示“全部清空”确认对话框。 */
    fun showClearAllDialog() {
        _uiState.update { it.copy(showClearAllDialog = true) }
    }

    /** 关闭“全部清空”确认对话框。 */
    fun dismissClearAllDialog() {
        _uiState.update { it.copy(showClearAllDialog = false) }
    }

    /** 删除所有录音文件并刷新列表。 */
    fun clearAllRecordings() {
        viewModelScope.launch(Dispatchers.IO) {
            audioRecorderManager.stopPlayback()
            val recordings = _uiState.value.recordings
            for (item in recordings) {
                audioRecorderManager.deleteRecording(item.filePath)
            }
            _uiState.update { it.copy(playingFilePath = null, isPaused = false, showClearAllDialog = false) }
            loadRecordings()
        }
    }

    /** 发送音频文件：通过 AudioMessageSender 完成发送、入列和删除源文件，结果以一句提示回给界面。 */
    fun sendAudio(filePath: String, userName: String, isConnected: Boolean, onResult: (String) -> Unit) {
        // 检查是否已连接
        if (!isConnected) {
            onResult("未连接聊天室，无法收发消息")
            return
        }

        viewModelScope.launch {
            val outcome = audioMessageSender.sendAndCache(filePath, userName)
            if (outcome is AudioSendResult.Sent) {
                // 试听中就能点发送，而发送成功后文件会被删掉：先把这条的播放停掉，
                // 不然列表刷新后声音还在响，界面上却已经没有停止按钮了。
                if (_uiState.value.playingFilePath == filePath) {
                    stopPlayback()
                }
                // 文件已经不在了，列表得重刷，否则留下的条目指向一个空路径
                loadRecordings()
            }
            onResult(when (outcome) {
                AudioSendResult.Sent -> "音频文件已发送"
                AudioSendResult.TooLarge -> "音频超过 ${SignalRRepository.MAX_SEND_MESSAGE_MB}MB，未发送"
                AudioSendResult.Failed -> "音频发送失败，录音已保留"
            })
        }
    }
}

/** 音频文件管理界面的 UI 状态。 */
data class AudioFileManagementUiState(
    val isLoading: Boolean = true,
    val recordings: List<RecordingItem> = emptyList(),
    val playingFilePath: String? = null,
    val isPaused: Boolean = false,
    val showClearAllDialog: Boolean = false
)
