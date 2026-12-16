package com.nuvio.tv.core.tmdb

import com.nuvio.tv.data.local.resolveTmdbApiKey
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class TmdbApiKeySupportTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `resolveTmdbApiKey prefers non-blank custom key over buildConfig key`() {
        assertEquals("custom-key", resolveTmdbApiKey("  custom-key  ", "built-in-key"))
    }

    @Test
    fun `resolveTmdbApiKey falls back to buildConfig key when custom key is blank`() {
        assertEquals("built-in-key", resolveTmdbApiKey("", "  built-in-key  "))
        assertEquals("built-in-key", resolveTmdbApiKey("   ", "built-in-key"))
        assertEquals("", resolveTmdbApiKey("   ", "   "))
    }

    @Test
    fun `interceptor injects api_key when absent`() {
        server.enqueue(MockResponse().setBody("{}"))
        val client = OkHttpClient.Builder()
            .addInterceptor(TmdbApiKeyInterceptor { "  user-key-123  " })
            .build()

        val request = Request.Builder()
            .url(server.url("/3/movie/550?language=en-US"))
            .build()
        client.newCall(request).execute().close()

        val recorded = server.takeRequest()
        val url = recorded.requestUrl!!
        assertEquals("user-key-123", url.queryParameter("api_key"))
        assertEquals("en-US", url.queryParameter("language"))
    }

    @Test
    fun `interceptor overrides existing api_key when key provider is non-blank`() {
        server.enqueue(MockResponse().setBody("{}"))
        val client = OkHttpClient.Builder()
            .addInterceptor(TmdbApiKeyInterceptor { "custom-override-key" })
            .build()

        val request = Request.Builder()
            .url(server.url("/3/discover/movie?api_key=old-key&page=2"))
            .build()
        client.newCall(request).execute().close()

        val recorded = server.takeRequest()
        val url = recorded.requestUrl!!
        assertEquals(listOf("custom-override-key"), url.queryParameterValues("api_key"))
        assertEquals("2", url.queryParameter("page"))
    }

    @Test
    fun `interceptor leaves request untouched when key provider is blank`() {
        server.enqueue(MockResponse().setBody("{}"))
        server.enqueue(MockResponse().setBody("{}"))
        val client = OkHttpClient.Builder()
            .addInterceptor(TmdbApiKeyInterceptor { "   " })
            .build()

        client.newCall(
            Request.Builder().url(server.url("/3/genre/movie/list")).build()
        ).execute().close()
        client.newCall(
            Request.Builder().url(server.url("/3/genre/movie/list?api_key=kept-key")).build()
        ).execute().close()

        val withoutKey = server.takeRequest().requestUrl!!
        assertNull(withoutKey.queryParameter("api_key"))

        val withExistingKey = server.takeRequest().requestUrl!!
        assertEquals("kept-key", withExistingKey.queryParameter("api_key"))
    }

    @Test
    fun `interceptor reflects updated key on subsequent requests`() {
        server.enqueue(MockResponse().setBody("{}"))
        server.enqueue(MockResponse().setBody("{}"))
        var currentKey = "first-key"
        val client = OkHttpClient.Builder()
            .addInterceptor(TmdbApiKeyInterceptor { currentKey })
            .build()

        client.newCall(
            Request.Builder().url(server.url("/3/movie/550?api_key=default")).build()
        ).execute().close()

        currentKey = "second-key"
        client.newCall(
            Request.Builder().url(server.url("/3/movie/550?api_key=default")).build()
        ).execute().close()

        assertEquals("first-key", server.takeRequest().requestUrl!!.queryParameter("api_key"))
        assertEquals("second-key", server.takeRequest().requestUrl!!.queryParameter("api_key"))
    }
}
