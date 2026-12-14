package com.jinxuliang.webchatroom.update

import com.google.gson.annotations.SerializedName
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Query

data class UpdateInfo(
    @SerializedName("versionCode") val versionCode: Long,
    @SerializedName("version") val versionName: String,
    @SerializedName("releaseNotes") val releaseNotes: String?,
    @SerializedName("downloadUrl") val downloadUrl: String
)

internal const val UPDATE_DOMAIN = "https://jinxuliang.com/AppUpdateService"
internal const val APP_NAME = "WebChatRoom"

interface AppUpdateApi {
    @GET("api/AppInfos/latest")
    suspend fun getLatest(@Query("appName") appName: String): Response<UpdateInfo>
}