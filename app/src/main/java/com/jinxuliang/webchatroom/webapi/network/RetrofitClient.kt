package com.jinxuliang.webchatroom.webapi.network

import com.jinxuliang.webchatroom.webapi.api.UserNameApi
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

/**
 * Retrofit 客户端单例，提供对后端 RESTful 服务的访问。
 */
object RetrofitClient {

    /** 后端基础地址 */
    private const val BASE_URL = "https://jinxuliang.com/OnlineChatRoomServer/"

    private val loggingInterceptor = HttpLoggingInterceptor().apply {
        level = HttpLoggingInterceptor.Level.BODY
    }

    private val okHttpClient = OkHttpClient.Builder()
        .addInterceptor(loggingInterceptor)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val retrofit = Retrofit.Builder()
        .baseUrl(BASE_URL)
        .client(okHttpClient)
        .addConverterFactory(GsonConverterFactory.create())
        .build()

    /** 用户名发放接口 */
    val userNameApi: UserNameApi = retrofit.create(UserNameApi::class.java)
}
