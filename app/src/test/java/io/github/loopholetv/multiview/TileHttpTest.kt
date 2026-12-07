package io.github.loopholetv.multiview

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TileHttpTest {

    @Test fun tileClientHasItsOwnConnectionPool() {
        val base = OkHttpClient.Builder().build()
        val tiles = TileHttp.newClient(base)
        assertNotSame(base.connectionPool, tiles.connectionPool)
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("a"))
            server.enqueue(MockResponse().setBody("b"))
            server.start()
            val request = Request.Builder().url(server.url("/")).build()
            base.newCall(request).execute().use { it.body.string() }
            tiles.newCall(request).execute().use { it.body.string() }
            assertEquals(1, base.connectionPool.idleConnectionCount())
            assertEquals(1, tiles.connectionPool.idleConnectionCount())

            tiles.connectionPool.evictAll()

            assertEquals(1, base.connectionPool.idleConnectionCount())
            assertEquals(0, tiles.connectionPool.idleConnectionCount())
        }
    }

    @Test fun tileClientHasItsOwnDispatcher() {
        val base = OkHttpClient.Builder().build()
        assertNotSame(base.dispatcher, TileHttp.newClient(base).dispatcher)
    }

    @Test fun twoTileClientsDoNotShareAPool() {
        val base = OkHttpClient.Builder().build()
        assertNotSame(TileHttp.newClient(base).connectionPool, TileHttp.newClient(base).connectionPool)
    }

    @Test fun busyRetriesAreHalfASecondOneAndTwo() {
        assertEquals(listOf(500L, 1000L, 2000L), TileHttp.BUSY_RETRY_MS)
    }

    @Test fun busyCodesAreTheTilesOwnSet() {
        assertEquals(setOf(403, 429, 503, 509, 458), TileHttp.BUSY_CODES)
    }

    @Test fun userAgentAndHeadersAreTheBaseClientsOnes() {
        val marker = Interceptor { chain: Interceptor.Chain -> chain.proceed(chain.request()) }
        val base = OkHttpClient.Builder()
            .addInterceptor(marker)
            .connectTimeout(java.time.Duration.ofSeconds(15))
            .readTimeout(java.time.Duration.ofSeconds(60))
            .build()
        val tiles = TileHttp.newClient(base)
        assertEquals(1, tiles.interceptors.size)
        assertSame(marker, tiles.interceptors.single())
        assertEquals(base.connectTimeoutMillis, tiles.connectTimeoutMillis)
        assertEquals(base.readTimeoutMillis, tiles.readTimeoutMillis)
        assertTrue(tiles.networkInterceptors.isEmpty())
    }
}
