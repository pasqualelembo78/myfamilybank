package com.intelligame.bank

import okhttp3.OkHttpClient

object ResilientHttpClient {
    val client: OkHttpClient = OkHttpClient.Builder()
        .dns(ResilientDns)
        .build()
}
