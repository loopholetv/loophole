package io.github.loopholetv.phone

import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonReader
import io.github.loopholetv.cast.net.HttpHandler
import io.github.loopholetv.cast.net.HttpRequest
import io.github.loopholetv.cast.net.HttpResponse
import io.github.loopholetv.cast.net.LocalHttpServer
import io.github.loopholetv.data.parental.PinCleared
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

const val PHONE_DEFAULT_PORT = 8765
const val PHONE_COOKIE = "loophole_phone"

/** Where a phone on the same network reaches this TV's phone page. */
data class PhoneAddress(val host: String, val port: Int) {
    val short get() = "$host:$port"
    val url get() = "http://$host:$port/"
}

/** Sends a phone's request on to another linked TV; see [PhoneServer.forwarder]. */
internal interface PhoneForwarder {
    /** Answers [req] (a request to `/api/tv/<tvId>/<rest>` from the phone whose token hashes to [tokenHash]) on [res]. */
    suspend fun forward(tvId: String, rest: String, req: HttpRequest, res: HttpResponse, tokenHash: String)
}

/**
 * Serves the phone page and its API from this TV while Loophole is in the foreground, on the TV's
 * LAN address and loopback, on a port that stays the same across restarts when it can.
 *
 * Every request must name one of those addresses in its `Host`; every POST, PUT and DELETE must come from the page
 * itself ([postAllowed]); API routes also need a paired phone's cookie. Nothing here logs codes,
 * tokens, cookies, bodies or addresses.
 */
class PhoneServer(
    private val scope: CoroutineScope,
    private val server: LocalHttpServer,
    private val pairing: PhonePairing,
    private val store: PairingStore,
    private val lanAddress: () -> Inet4Address?,
    private val watchNetwork: (() -> Unit) -> AutoCloseable,
    private val asset: (String) -> InputStream?,
    private val tvName: suspend () -> String,
    private val parental: PhoneParental = PhoneParental(),
) {
    private class ApiRoute(val method: String, val path: String, val maxBody: Long, val handler: HttpHandler)

    private val sessions = PhoneSessions(parental)

    /** Every [api] route as registered, so a request forwarded from another TV can be run without the cookie guards. */
    private val apiRoutes = CopyOnWriteArrayList<ApiRoute>()

    /** Where `/api/tv/` requests go; none while this TV can't forward. */
    @Volatile internal var forwarder: PhoneForwarder? = null

    private val _address = MutableStateFlow<PhoneAddress?>(null)

    /** Null while stopped or without a LAN address. */
    val address: StateFlow<PhoneAddress?> = _address.asStateFlow()

    @Volatile private var foreground = false

    /** The `Host` values requests may carry; empty while stopped. */
    @Volatile private var hosts: Set<String> = emptySet()

    private val lifecycle = Mutex()
    private var boundLan: Inet4Address? = null // Guarded by lifecycle.
    private var networkWatch: AutoCloseable? = null // Guarded by this.
    private val stopListeners = CopyOnWriteArrayList<() -> Unit>()

    init {
        server.route("GET", "/", 0, BODY_TIMEOUT_MS, guarded("/", auth = false, exact = true, ::page))
        server.route("GET", "/api/status", 0, BODY_TIMEOUT_MS, guarded("/api/status", auth = false, exact = true, ::status))
        server.route("POST", "/api/pair", PAIR_MAX_BODY, BODY_TIMEOUT_MS, guarded("/api/pair", auth = false, exact = true, ::pair))
        api("POST", "/api/forget", handler = ::forget)
        api("POST", PIN_PATH, PIN_MAX_BODY, ::pin)
        api("POST", FORGOT_PATH, FORGOT_MAX_BODY, ::forgotPin)
        api("GET", TV_PATH, 0, ::tv, FORWARD_TIMEOUT_MS)
        api("POST", TV_PATH, FORWARD_MAX_BODY, ::tv, FORWARD_TIMEOUT_MS)
    }

    /**
     * Whether this request's phone must enter the PIN before a protected action: a PIN exists and
     * the phone hasn't entered it. Independent of the Settings lock.
     */
    internal suspend fun pinNeeded(req: HttpRequest): Boolean = sessions.locked(token(req))

    /**
     * Proof that this request's phone may act past the PIN right now: the TV has no PIN, or this
     * phone entered it and its unlock hasn't run out. Get it when acting and don't keep it; it never
     * unlocks the TV itself.
     */
    internal suspend fun pinCleared(req: HttpRequest): PinCleared? = sessions.cleared(token(req))

    /** Runs [action] each time the server stops (it may start again later). */
    internal fun onStop(action: () -> Unit) {
        stopListeners += action
    }

    /** True: starts serving, and follows network changes. False: stops. */
    fun onForeground(foreground: Boolean) {
        synchronized(this) {
            if (foreground == this.foreground) return
            this.foreground = foreground
            if (foreground) {
                networkWatch = watchNetwork { settle() }
            } else {
                networkWatch?.let { runCatching { it.close() } }
                networkWatch = null
            }
        }
        settle()
    }

    /**
     * An authenticated API route: the handler runs only with a paired cookie (and, for POST, the
     * guard). It also receives sub-paths (`/api/x` gets `/api/x/123`) and parses them itself.
     * Routes can be added before or after the server starts, and stay across restarts.
     */
    fun api(method: String, path: String, maxBodyBytes: Long = 16 * 1024, handler: HttpHandler) =
        api(method, path, maxBodyBytes, handler, BODY_TIMEOUT_MS)

    /** As above, with its own deadline for the whole body (for large uploads). */
    fun api(method: String, path: String, maxBodyBytes: Long, handler: HttpHandler, bodyTimeoutMs: Long) {
        apiRoutes.removeAll { it.method == method && it.path == path }
        apiRoutes += ApiRoute(method, path, maxBodyBytes, handler)
        server.route(method, path, maxBodyBytes, bodyTimeoutMs, guarded(path, auth = true, exact = false, handler))
    }

    /** Brings the server in line with [foreground] and the current LAN address. */
    private fun settle() {
        scope.launch(Dispatchers.IO) { lifecycle.withLock { reconcile() } }
    }

    private suspend fun reconcile() {
        val lan = if (foreground) lanAddress() else null
        if (lan == null) return stopServer()
        if (server.port != null && lan == boundLan) return
        // Restarting on a new address keeps the port; a fresh start takes the last one bound.
        val preferred = server.port ?: store.phonePort() ?: PHONE_DEFAULT_PORT
        stopServer()
        val binds = listOf<InetAddress>(lan, LOOPBACK).distinct()
        val port = bind(binds, preferred) ?: return
        boundLan = lan
        hosts = setOf("${lan.hostAddress}:$port", "${LOOPBACK.hostAddress}:$port")
        _address.value = PhoneAddress(lan.hostAddress.orEmpty(), port)
        if (store.phonePort() != port) store.savePhonePort(port)
    }

    /** The preferred port, then the default, then any free one; null when nothing binds. */
    private fun bind(binds: List<InetAddress>, preferred: Int): Int? {
        for (port in listOf(preferred, PHONE_DEFAULT_PORT, 0).distinct()) {
            try {
                return server.start(binds, port)
            } catch (_: IOException) {
                // Taken: try the next.
            }
        }
        return null
    }

    private fun stopServer() {
        server.stop()
        boundLan = null
        hosts = emptySet()
        _address.value = null
        stopListeners.forEach { it() }
    }

    private fun guarded(path: String, auth: Boolean, exact: Boolean, handler: HttpHandler): HttpHandler = { req, res ->
        when {
            !hostAllowed(req.headers["host"], hosts) -> res.sendEmpty(421)
            exact && req.path != path -> res.sendEmpty(404)
            req.method != "GET" && !postAllowed(req.headers) -> res.sendError(403, "forbidden")
            auth && !pairing.isPaired(token(req)) -> res.sendError(401, "not_paired")
            else -> {
                // The start-up relock may still be running: nothing answers before it is done.
                if (path.startsWith("/api/")) parental.ready()
                if (auth && path != PIN_PATH && path != FORGOT_PATH && sessions.settingsLocked(token(req))) {
                    // A browser only reads the answer once its upload is sent, so a large body is read off first.
                    req.discardBody()
                    res.sendPinRequired()
                } else {
                    handler(req, res)
                }
            }
        }
    }

    /**
     * Runs [req], a phone request that another TV (the one the phone is paired with) forwarded here,
     * for the phone whose token hashes to [tokenHash]. The signed link vouched for the other TV, so
     * the cookie and CSRF checks are that TV's; everything else is as for a direct phone, with this
     * TV's own session for that phone: its PIN, its wrong-PIN limits and its Settings lock. The route
     * is looked up here, so its own body limit holds. Only `GET` and `POST` to an [api] route outside
     * the refused names are served.
     */
    internal suspend fun serveForwarded(req: HttpRequest, response: HttpResponse, tokenHash: String) {
        // Whatever this TV answers here speaks for this TV, never as the TV the phone is paired with.
        val res = response.withoutOwnMark()
        val rest = req.path.removePrefix("/api/")
        if (!req.path.startsWith("/api/") || !forwardedRestAllowed(rest) || (req.method != "GET" && req.method != "POST")) {
            req.discardBody()
            return res.sendError(403, "not_forwarded")
        }
        // This TV answers its own phones only while it is serving the page; the same holds for a phone reaching it through another TV.
        if (hosts.isEmpty()) {
            req.discardBody()
            return res.sendError(403, "phone_off")
        }
        val route = apiRoutes.filter { it.method == req.method && matchesRoute(it.path, req.path) }.maxByOrNull { it.path.length }
        if (route == null) {
            req.discardBody()
            return res.sendError(404, "not_found")
        }
        parental.ready()
        val key = sessions.forwardedKey(tokenHash)
        if (route.path != PIN_PATH && route.path != FORGOT_PATH && sessions.settingsLocked(key)) {
            req.discardBody()
            return res.sendPinRequired()
        }
        if (req.bodyLength > route.maxBody) {
            req.discardBody()
            return res.sendError(413, "too_large")
        }
        // The session id travels as the cookie handlers already read; nothing else of the sender's is kept.
        val headers = req.headers.filterKeys { it == "content-type" } + ("cookie" to "$PHONE_COOKIE=$key")
        route.handler(req.copy(headers = headers), res)
    }

    private fun matchesRoute(prefix: String, path: String) = path == prefix || path.startsWith(prefix.trimEnd('/') + "/")

    /** `/api/tv/<tvId>/<rest>`: the request, run on that linked TV for this phone. */
    private suspend fun tv(req: HttpRequest, res: HttpResponse) {
        val tail = req.path.removePrefix("$TV_PATH/")
        val tvId = tail.substringBefore('/')
        val rest = tail.substringAfter('/', "")
        val token = token(req)
        if (!req.path.startsWith("$TV_PATH/") || token == null || rest.isEmpty() || tvId.isEmpty()) {
            req.discardBody()
            return res.sendError(404, "unknown_tv")
        }
        if (!forwardedRestAllowed(rest)) {
            req.discardBody()
            return res.sendError(403, "not_forwarded")
        }
        val forwarder = forwarder
        if (forwarder == null) {
            req.discardBody()
            return res.sendError(404, "unknown_tv")
        }
        forwarder.forward(tvId, rest, req, res, sha256Hex(token))
    }

    private fun token(req: HttpRequest): String? = cookieValue(req.headers["cookie"], PHONE_COOKIE)

    @Suppress("UNUSED_PARAMETER")
    private suspend fun page(req: HttpRequest, res: HttpResponse) {
        val bytes = asset(PAGE_ASSET)?.use { it.readBytes() } ?: return res.sendEmpty(404)
        res.start(200, "text/html; charset=utf-8", bytes.size.toLong(), PAGE_HEADERS)
        res.body.write(bytes)
    }

    private suspend fun status(req: HttpRequest, res: HttpResponse) {
        val paired = pairing.isPaired(token(req))
        val tv = tvName()
        val showing = pairing.code.value != null
        res.sendJson(200) {
            beginObject()
            name("paired").value(paired)
            name("tv").value(tv)
            name("showing").value(showing)
            endObject()
        }
    }

    private suspend fun pair(req: HttpRequest, res: HttpResponse) {
        val code = try {
            readCode(req)
        } catch (_: IOException) {
            null
        } catch (_: JsonDataException) {
            null
        } ?: return res.sendError(400, "bad_request")
        when (val result = pairing.pair(code, req.remote, req.headers["user-agent"])) {
            is PairResult.Paired -> res.sendJson(200, mapOf("Set-Cookie" to cookie(result.token, COOKIE_MAX_AGE))) {
                beginObject()
                name("paired").value(true)
                endObject()
            }
            PairResult.WrongCode -> res.sendError(403, "wrong_code")
            PairResult.NotShowing -> res.sendError(409, "not_showing")
            PairResult.TooMany -> res.sendError(429, "too_many")
        }
    }

    /** `{"code":"1234"}` → "1234"; null without a string code. */
    private fun readCode(req: HttpRequest): String? {
        var code: String? = null
        req.jsonBody().use { r ->
            r.beginObject()
            while (r.hasNext()) {
                if (r.nextName() == "code") code = r.nextString() else r.skipValue()
            }
            r.endObject()
        }
        return code
    }

    private suspend fun forget(req: HttpRequest, res: HttpResponse) {
        token(req)?.let {
            sessions.forget(it)
            pairing.forget(it)
        }
        res.sendJson(200, mapOf("Set-Cookie" to cookie("", 0))) {
            beginObject()
            name("paired").value(false)
            endObject()
        }
    }

    /** `{"pin":"1234"}`: 200 `{"ok":true}`, 403 `{"ok":false}` or 429 `{"wait":N}`. */
    private suspend fun pin(req: HttpRequest, res: HttpResponse) {
        if (req.path != PIN_PATH) return res.sendError(404, "not_found")
        val token = token(req) ?: return res.sendError(401, "not_paired")
        val pin = try {
            readPin(req)
        } catch (_: IOException) {
            return res.sendError(400, "bad_request")
        } catch (_: JsonDataException) {
            return res.sendError(400, "bad_request")
        }
        when (val result = sessions.enter(token, pin)) {
            PhonePin.Ok -> res.sendJson(200) {
                beginObject()
                name("ok").value(true)
                endObject()
            }
            PhonePin.Kids -> res.sendError(403, "kids")
            PhonePin.Wrong -> res.sendJson(403) {
                beginObject()
                name("ok").value(false)
                endObject()
            }
            is PhonePin.Wait -> res.sendJson(429) {
                beginObject()
                name("wait").value(result.seconds)
                endObject()
            }
        }
    }

    /**
     * `POST /api/parental/forgot`: what the TV's own Forgot PIN does, for a phone paired with this TV (the cookie is
     * checked before this runs, and the route is never forwarded). 200 with no body, or 429 `{"wait":N}`.
     */
    private suspend fun forgotPin(req: HttpRequest, res: HttpResponse) {
        if (req.path != FORGOT_PATH) return res.sendError(404, "not_found")
        req.discardBody()
        val wait = sessions.forgot()
        if (wait == null) {
            res.sendEmpty(200)
        } else {
            res.sendJson(429) {
                beginObject()
                name("wait").value(wait)
                endObject()
            }
        }
    }

    /** The string `pin` of the body, or null when it is missing or not a string. */
    private fun readPin(req: HttpRequest): String? {
        var pin: String? = null
        req.jsonBody().use { r ->
            r.beginObject()
            while (r.hasNext()) {
                if (r.nextName() == "pin" && r.peek() == JsonReader.Token.STRING) pin = r.nextString() else r.skipValue()
            }
            r.endObject()
        }
        return pin
    }

    private fun cookie(value: String, maxAge: Int) =
        "$PHONE_COOKIE=$value; HttpOnly; SameSite=Strict; Path=/; Max-Age=$maxAge"

    private companion object {
        val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        const val PAGE_ASSET = "phone/index.html"
        const val PAIR_MAX_BODY = 256L
        const val PIN_PATH = "/api/pin"
        const val PIN_MAX_BODY = 256L
        const val FORGOT_PATH = "/api/parental/forgot"
        const val FORGOT_MAX_BODY = 256L
        const val TV_PATH = "/api/tv"

        /** The largest upload a phone may send on to another TV. */
        const val FORWARD_MAX_BODY = 20L * 1024 * 1024
        const val FORWARD_TIMEOUT_MS = 5 * 60_000L
        const val BODY_TIMEOUT_MS = 10_000L
        const val COOKIE_MAX_AGE = 31_536_000
        val PAGE_HEADERS = mapOf(
            "Content-Security-Policy" to
                "default-src 'self'; style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline'; img-src 'self' data:",
            "X-Frame-Options" to "DENY",
            "Referrer-Policy" to "no-referrer",
        )
    }
}
