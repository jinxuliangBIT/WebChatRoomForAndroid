package com.jinxuliang.webchatroom.update.di

import com.jinxuliang.webchatroom.update.AppUpdateApi
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory

private const val UPDATE_BASE_URL = "https://jinxuliang.com/AppUpdateService/"

/**
 * 更新功能的 Hilt 依赖提供模块，对齐 webapi/di 的约定：
 * 将应用更新检查接口以单例暴露，供 UpdateViewModel 构造器注入。
 */
@Module
@InstallIn(SingletonComponent::class)
object UpdateModule {

    /** 提供应用更新检查接口的单例实例。 */
    @Provides
    @Singleton
    fun provideAppUpdateApi(): AppUpdateApi = Retrofit.Builder()
        .baseUrl(UPDATE_BASE_URL)
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(AppUpdateApi::class.java)
}