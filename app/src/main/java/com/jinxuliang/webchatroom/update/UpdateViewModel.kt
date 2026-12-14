package com.jinxuliang.webchatroom.update

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 应用自更新流程的 ViewModel：持有"关于/检查更新/发现新版本/下载进度"的界面状态。
 * 下载与安装本身仍由 Activity 侧的 [ApkUpdateManager] 完成，这里只跟踪进度。
 */
@HiltViewModel
class UpdateViewModel @Inject constructor(
    @ApplicationContext appContext: Context,
    private val appUpdateApi: AppUpdateApi
) : ViewModel() {

    private val _uiState = MutableStateFlow(UpdateUiState())
    val uiState: StateFlow<UpdateUiState> = _uiState.asStateFlow()

    // 检查更新结果的一次性提示。与 MainViewModel.sendNotices 同一套路：
    // 走独立事件流而不是 uiState，UI 收到即弹 Toast，不占对话框状态。
    private val _updateNotices = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val updateNotices: SharedFlow<String> = _updateNotices.asSharedFlow()

    private val currentVersionCode: Long

    init {
        val packageInfo = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        currentVersionCode = packageInfo.longVersionCode
        _uiState.update { it.copy(versionName = packageInfo.versionName ?: "") }
    }

    fun showAboutDialog() {
        _uiState.update { it.copy(showAboutDialog = true) }
    }

    fun hideAboutDialog() {
        _uiState.update { it.copy(showAboutDialog = false) }
    }

    fun dismissUpdateDialog() {
        _uiState.update { it.copy(showUpdateDialog = false) }
    }

    /** 检查新版本：发现更高版本则弹更新对话框，否则发一句提示。 */
    fun checkForUpdate() {
        _uiState.update { it.copy(isCheckingUpdate = true) }
        viewModelScope.launch {
            val result = try {
                val response = appUpdateApi.getLatest(APP_NAME)
                if (response.isSuccessful) response.body() else null
            } catch (_: Exception) {
                null
            }
            _uiState.update { it.copy(isCheckingUpdate = false, showAboutDialog = false) }
            when {
                result != null && result.versionCode > currentVersionCode ->
                    _uiState.update { it.copy(updateInfo = result, showUpdateDialog = true) }
                result != null -> _updateNotices.tryEmit("当前已是最新版本。")
                else -> _updateNotices.tryEmit("没有新版本可用。")
            }
        }
    }

    /** 确认更新：关闭更新对话框、进入下载中状态，返回下载地址。 */
    fun confirmUpdate(): String? {
        val info = _uiState.value.updateInfo ?: return null
        _uiState.update { it.copy(showUpdateDialog = false, isDownloading = true, downloadProgress = 0) }
        return info.downloadUrl
    }

    /** 下载进度回调：0..100 更新进度；其余值（-1）表示下载结束，关闭进度对话框。 */
    fun onDownloadProgress(progress: Int) {
        _uiState.update {
            if (progress in 0..100) it.copy(downloadProgress = progress)
            else it.copy(isDownloading = false)
        }
    }
}

data class UpdateUiState(
    val versionName: String = "",
    val showAboutDialog: Boolean = false,
    val isCheckingUpdate: Boolean = false,
    val showUpdateDialog: Boolean = false,
    val updateInfo: UpdateInfo? = null,
    val isDownloading: Boolean = false,
    val downloadProgress: Int = 0
)