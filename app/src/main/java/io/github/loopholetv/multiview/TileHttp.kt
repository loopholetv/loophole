package io.github.loopholetv.multiview

import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient

/** The HTTP side of picture tiles: their own client and pool, and their own busy codes and delays. */
object TileHttp {
    /** Status codes a provider uses to say another connection is not welcome right now. */
    val BUSY_CODES: Set<Int> = setOf(403, 429, 503, 509, 458)

    /** Waits before each retry of a busy refusal, in milliseconds. */
    val BUSY_RETRY_MS: List<Long> = listOf(500L, 1000L, 2000L)

    /**
     * A client with [base]'s timeouts, interceptors and settings and a [ConnectionPool] and
     * [Dispatcher] of its own, so tiles never share an idle connection or a per-host request limit with the
     * player or the recorder. The dispatcher is never shut down: it is owned by the client for the whole session.
     */
    fun newClient(base: OkHttpClient): OkHttpClient =
        base.newBuilder().connectionPool(ConnectionPool()).dispatcher(Dispatcher()).build()
}
