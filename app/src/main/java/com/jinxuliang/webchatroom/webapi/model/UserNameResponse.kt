package com.jinxuliang.webchatroom.webapi.model

/**
 * 用户名发放接口的响应体。
 * 对应后端 [UserNameResponse] 记录：{ "userName": "用户1234" }
 */
data class UserNameResponse(
    val userName: String
)

/**
 * 检查用户名占用接口的响应体。
 * 对应后端 Check 方法返回：{ "exist": true }（已占用） / { "exist": false }（可用）
 */
data class UserNameCheckResponse(
    val exist: Boolean
)
