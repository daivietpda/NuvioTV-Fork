package com.nuvio.tv.core.tmdb

import okhttp3.Interceptor
import okhttp3.Response

internal class TmdbApiKeyInterceptor(
    private val keyProvider: () -> String
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val key = keyProvider().trim()
        if (key.isBlank()) {
            return chain.proceed(original)
        }
        val updatedUrl = original.url.newBuilder()
            .setQueryParameter("api_key", key)
            .build()
        val updatedRequest = original.newBuilder()
            .url(updatedUrl)
            .build()
        return chain.proceed(updatedRequest)
    }
}
