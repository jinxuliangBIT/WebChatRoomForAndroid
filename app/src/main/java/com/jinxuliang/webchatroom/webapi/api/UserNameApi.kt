package com.jinxuliang.webchatroom.webapi.api

import com.jinxuliang.webchatroom.webapi.model.UserNameResponse
import com.jinxuliang.webchatroom.webapi.model.UserNameCheckResponse
import retrofit2.http.GET
import retrofit2.http.Query

/**
 * 用户名发放接口。
 * 客户端启动时先调用本接口获取唯一用户名，
 * 再用该用户名连接 SignalR 并调用 Register。
 */
interface UserNameApi {

    /**
     * 获取一个当前未被使用、且近期不会重复发放的用户名。
     * 对应后端：GET /api/username
     * @param clientType 客户端类型，如 "Android"、"PC"，未指定则返回 "用户XXXX"
     * @return 返回示例：{ "userName": "Android用户1234" }
     */
    @GET("api/username")
    suspend fun getUserName(@Query("clientType") clientType: String): UserNameResponse

    /**
     * 检查指定用户名是否已被其他用户占用。
     * 对应后端：GET /api/username/check?userName=xxx
     * 返回示例：{ "exist": true }（已占用） / { "exist": false }（可用）
     */
    @GET("api/username/check")
    suspend fun checkUserName(@Query("userName") userName: String): UserNameCheckResponse
}
