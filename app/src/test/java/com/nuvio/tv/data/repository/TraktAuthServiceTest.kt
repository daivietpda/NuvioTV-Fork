package com.nuvio.tv.data.repository

import android.content.Context
import com.nuvio.tv.data.local.AuthSessionNoticeDataStore
import com.nuvio.tv.data.local.TraktAuthDataStore
import com.nuvio.tv.data.local.TraktAuthState
import com.nuvio.tv.data.remote.api.TraktApi
import com.nuvio.tv.data.remote.dto.trakt.TraktDeviceTokenRequestDto
import com.nuvio.tv.data.remote.dto.trakt.TraktRefreshTokenRequestDto
import com.nuvio.tv.data.remote.dto.trakt.TraktRevokeRequestDto
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

@OptIn(ExperimentalCoroutinesApi::class)
class TraktAuthServiceTest {
    @Test
    fun `refresh token 400 clears credentials and prevents another refresh`() = runTest {
        val traktApi = mockk<TraktApi>()
        val traktAuthDataStore = mockk<TraktAuthDataStore>()
        val authSessionNoticeDataStore = mockk<AuthSessionNoticeDataStore>()
        var authState = authenticatedState()

        coEvery { traktAuthDataStore.getCurrentState() } answers { authState }
        coEvery { traktAuthDataStore.clearAuth() } answers { authState = TraktAuthState() }
        coEvery { authSessionNoticeDataStore.markTraktReconnectRequired() } returns Unit
        coEvery { traktApi.refreshToken(any()) } returns Response.error(400, "invalid_grant".toResponseBody())

        val service = TraktAuthService(
            context = mockk<Context>(relaxed = true),
            traktApi = traktApi,
            traktAuthDataStore = traktAuthDataStore,
            authSessionNoticeDataStore = authSessionNoticeDataStore
        )

        assertFalse(service.refreshTokenIfNeeded(force = true))
        assertEquals(2_000L, currentTime)
        assertFalse(service.refreshTokenIfNeeded(force = true))

        // A rejected refresh is retried once, two seconds later, before the credentials are cleared.
        coVerify(exactly = 2) { traktApi.refreshToken(any()) }
        coVerify(exactly = 1) { authSessionNoticeDataStore.markTraktReconnectRequired() }
        coVerify(exactly = 1) { traktAuthDataStore.clearAuth() }
    }

    @Test
    fun `a request without a Trakt account is skipped and the reason is kept once`() = runTest {
        val traktApi = mockk<TraktApi>()
        val traktAuthDataStore = mockk<TraktAuthDataStore>()
        coEvery { traktAuthDataStore.getCurrentState() } returns TraktAuthState()
        val service = TraktAuthService(
            context = mockk<Context>(relaxed = true),
            traktApi = traktApi,
            traktAuthDataStore = traktAuthDataStore,
            authSessionNoticeDataStore = mockk(relaxed = true)
        )

        repeat(3) {
            assertNull(service.executeAuthorizedRequest { header -> traktApi.getLastActivities(header) })
        }

        assertEquals(setOf("not signed in"), service.reportedFailureKinds())
        coVerify(exactly = 0) { traktApi.getLastActivities(any()) }
    }

    @Test
    fun `refresh token server error keeps credentials and allows a later retry`() = runTest {
        val traktApi = mockk<TraktApi>()
        val traktAuthDataStore = mockk<TraktAuthDataStore>()
        val authSessionNoticeDataStore = mockk<AuthSessionNoticeDataStore>()
        val authState = authenticatedState()

        coEvery { traktAuthDataStore.getCurrentState() } returns authState
        coEvery { traktApi.refreshToken(any()) } returns Response.error(503, "unavailable".toResponseBody())

        val service = TraktAuthService(
            context = mockk<Context>(relaxed = true),
            traktApi = traktApi,
            traktAuthDataStore = traktAuthDataStore,
            authSessionNoticeDataStore = authSessionNoticeDataStore
        )

        assertFalse(service.refreshTokenIfNeeded(force = true))
        assertFalse(service.refreshTokenIfNeeded(force = true))

        coVerify(exactly = 2) { traktApi.refreshToken(any()) }
        coVerify(exactly = 0) { authSessionNoticeDataStore.markTraktReconnectRequired() }
        coVerify(exactly = 0) { traktAuthDataStore.clearAuth() }
    }

    @Test
    fun `request DTOs omit client_secret when null and include it when provided`() {
        val moshi = Moshi.Builder()
            .add(KotlinJsonAdapterFactory())
            .build()

        val deviceTokenAdapter = moshi.adapter(TraktDeviceTokenRequestDto::class.java)
        val deviceWithoutSecret = deviceTokenAdapter.toJson(
            TraktDeviceTokenRequestDto(code = "device-code", clientId = "client-id")
        )
        assertFalse(deviceWithoutSecret.contains("client_secret"))
        val deviceWithSecret = deviceTokenAdapter.toJson(
            TraktDeviceTokenRequestDto(code = "device-code", clientId = "client-id", clientSecret = "secret")
        )
        assertTrue(deviceWithSecret.contains("\"client_secret\":\"secret\""))

        val refreshTokenAdapter = moshi.adapter(TraktRefreshTokenRequestDto::class.java)
        val refreshWithoutSecret = refreshTokenAdapter.toJson(
            TraktRefreshTokenRequestDto(
                refreshToken = "refresh-token",
                clientId = "client-id",
                redirectUri = "urn:ietf:wg:oauth:2.0:oob"
            )
        )
        assertFalse(refreshWithoutSecret.contains("client_secret"))
        val refreshWithSecret = refreshTokenAdapter.toJson(
            TraktRefreshTokenRequestDto(
                refreshToken = "refresh-token",
                clientId = "client-id",
                clientSecret = "secret",
                redirectUri = "urn:ietf:wg:oauth:2.0:oob"
            )
        )
        assertTrue(refreshWithSecret.contains("\"client_secret\":\"secret\""))

        val revokeAdapter = moshi.adapter(TraktRevokeRequestDto::class.java)
        val revokeWithoutSecret = revokeAdapter.toJson(
            TraktRevokeRequestDto(token = "access-token", clientId = "client-id")
        )
        assertFalse(revokeWithoutSecret.contains("client_secret"))
        val revokeWithSecret = revokeAdapter.toJson(
            TraktRevokeRequestDto(token = "access-token", clientId = "client-id", clientSecret = "secret")
        )
        assertTrue(revokeWithSecret.contains("\"client_secret\":\"secret\""))
    }

    @Test
    fun `credential policy accepts client id without secret and rejects blank client id`() {
        assertTrue(TraktAuthService.hasCredentials("trakt-client-id"))
        assertNull(TraktAuthService.optionalClientSecret(""))
        assertNull(TraktAuthService.optionalClientSecret("   "))
        assertNull(TraktAuthService.optionalClientSecret(null))
        assertEquals("trakt-secret", TraktAuthService.optionalClientSecret("  trakt-secret  "))

        assertFalse(TraktAuthService.hasCredentials(""))
        assertFalse(TraktAuthService.hasCredentials("   "))
        assertFalse(TraktAuthService.hasCredentials(null))
    }

    private fun authenticatedState(): TraktAuthState {
        return TraktAuthState(
            accessToken = "access-token",
            refreshToken = "refresh-token",
            tokenType = "bearer",
            createdAt = 1L,
            expiresIn = 3600
        )
    }
}
