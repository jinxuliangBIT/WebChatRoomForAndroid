package com.jinxuliang.webchatroom.webapi.repository

import com.jinxuliang.webchatroom.webapi.api.UserNameApi
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 用户名仓库。
 *
 * 内部通过 Retrofit（[UserNameApi]）访问后端，封装“获取用户名”这一功能，
 * 对上层屏蔽网络响应模型与 Retrofit 细节。
 *
 * 使用构造器注入 [UserNameApi]，可被 Hilt 提供，后续可直接注入到 ViewModel 中；
 * 同时便于在单元测试中替换为 Mock 实现。
 */
@Singleton
class UserNameRepository @Inject constructor(
    private val userNameApi: UserNameApi
) {

    /**
     * 获取一个当前可用、且近期不会重复发放的用户名。
     *
     * @return 后端发放的用户名字符串
     */
    suspend fun getUserName(): String {
        return userNameApi.getUserName("Android").userName
    }

    /**
     * 检查指定用户名是否已被其他用户占用。
     *
     * @param userName 待检查的用户名
     * @return true 表示已被占用，false 表示可用
     */
    suspend fun isUserNameTaken(userName: String): Boolean {
        return userNameApi.checkUserName(userName).exist
    }
}
