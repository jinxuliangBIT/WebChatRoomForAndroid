package com.jinxuliang.webchatroom.webapi.di

import com.jinxuliang.webchatroom.webapi.api.UserNameApi
import com.jinxuliang.webchatroom.webapi.network.RetrofitClient
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * webapi 层的 Hilt 依赖提供模块。
 *
 * 将现有的 [RetrofitClient] 单例所创建的 [UserNameApi] 暴露给 Hilt 依赖图，
 * 使得 [com.jinxuliang.webchatroom.webapi.repository.UserNameRepository]
 * 能够通过构造器注入获取到该接口，进而被注入到 ViewModel 中。
 */
@Module
@InstallIn(SingletonComponent::class)
object WebApiModule {

    /** 提供用户名发放接口的单例实例。 */
    @Provides
    @Singleton
    fun provideUserNameApi(): UserNameApi = RetrofitClient.userNameApi
}
