package io.github.loopholetv.phone

import com.squareup.moshi.JsonDataException
import com.squareup.moshi.JsonReader
import io.github.loopholetv.cast.CastAnnounce
import io.github.loopholetv.cast.CastPeer
import io.github.loopholetv.cast.net.HttpRequest
import io.github.loopholetv.cast.net.HttpResponse
import io.github.loopholetv.link.LinkFailure
import io.github.loopholetv.link.LinkGroup
import io.github.loopholetv.link.LinkRequest
import io.github.loopholetv.link.LinkState
import io.github.loopholetv.link.LinkView
import io.github.loopholetv.link.groupTag
import java.io.IOException

/**
 * The phone page's list of TVs and its way to link another one. Only a paired phone reaches any of
 * it, never through another TV.
 *
 * `GET /api/tvs` lists this TV, the TVs of its group (online when they announce that group) and the
 * TVs announced on the network that could be linked. Linking runs the one ceremony of [link], with
 * this TV typing the code: `POST /api/tvs/link` starts it (the PIN first, when there is one), the
 * phone then types the code the other TV shows (`POST /api/tvs/link/code`) and reads how it goes
 * (`GET /api/tvs/link`). The other TV's person still has to agree on its own screen. One link at a
 * time; the phone that started it is the only one that can type or cancel it. Names come from the
 * TVs' announcements and are only ever data for the page. Nothing here logs.
 */
class TvsApi(
    private val selfId: suspend () -> String,
    private val selfName: suspend () -> String,
    private val peers: () -> List<CastPeer>,
    private val group: () -> LinkGroup?,
    private val link: LinkView,
) {
    @Volatile private var pinNeeded: suspend (HttpRequest) -> Boolean = { false }

    private val lock = Any()

    /** The phone (the hash of its token) and the ceremony it started; a later ceremony is never its own. */
    private class Owner(val phone: String, val ceremony: Any?)

    private var owner: Owner? = null

    /** Called with [lock] held: whether the link now running (or its result, still showing) is [req]'s phone's. */
    private fun owns(req: HttpRequest): Boolean {
        val mine = owner ?: return false
        if (link.state.value == LinkState.Idle) {
            owner = null
            return false
        }
        if (mine.phone != tokenHash(req)) return false
        val current = link.ceremony
        return current === mine.ceremony || (current == null && finished(link.state.value))
    }

    private fun finished(state: LinkState) = state is LinkState.Done || state is LinkState.Failed

    fun register(server: PhoneServer) {
        pinNeeded = server::pinNeeded
        server.api("GET", TVS, handler = ::get)
        server.api("POST", LINK, MAX_BODY, ::post)
    }

    private suspend fun get(req: HttpRequest, res: HttpResponse) = when (req.path) {
        TVS -> list(res)
        LINK -> poll(req, res)
        else -> res.sendError(404, "not_found")
    }

    private suspend fun post(req: HttpRequest, res: HttpResponse) = when (req.path) {
        LINK -> start(req, res)
        "$LINK/code" -> code(req, res)
        "$LINK/cancel" -> cancel(req, res)
        else -> {
            req.discardBody()
            res.sendError(404, "not_found")
        }
    }

    private suspend fun list(res: HttpResponse) {
        val me = selfId()
        val name = selfName()
        val mine = group()
        val tag = mine?.let { groupTag(it.id) }
        val seen = peers()
        val linked = mine?.tvs.orEmpty().filter { it.id != me }.map { member ->
            val announced = tag?.let { t -> seen.firstOrNull { it.id == member.id && it.grp == t } }
            Entry(member.id, announced?.name ?: member.name, announced != null)
        }
        val unlinked = linkable(me, tag, seen).map { Entry(it.id, it.name, true) }
        res.sendJson(200) {
            beginObject()
            name("self").beginObject().name("id").value(me).name("name").value(name).endObject()
            name("tvs").beginArray()
            linked.forEach { beginObject().name("id").value(it.id).name("name").value(it.name).name("online").value(it.online).endObject() }
            endArray()
            name("unlinked").beginArray()
            unlinked.forEach { beginObject().name("id").value(it.id).name("name").value(it.name).endObject() }
            endArray()
            endObject()
        }
    }

    private class Entry(val id: String, val name: String, val online: Boolean)

    /** Announced TVs that speak linking and are not in this TV's group. */
    private fun linkable(me: String, tag: String?, seen: List<CastPeer>) =
        seen.filter { it.id != me && it.sync >= CastAnnounce.MIN_LINK_SYNC && (tag == null || it.grp != tag) }

    private suspend fun start(req: HttpRequest, res: HttpResponse) {
        val id = try {
            readString(req, "id")
        } catch (_: IOException) {
            null
        } catch (_: JsonDataException) {
            null
        } ?: return res.sendError(400, "bad_request")
        if (pinNeeded(req)) return res.sendPinRequired()
        val me = selfId()
        val peer = linkable(me, group()?.let { groupTag(it.id) }, peers()).firstOrNull { it.id == id }
            ?: return res.sendError(404, "unknown_tv")
        synchronized(lock) {
            if (busy()) return res.sendError(409, "busy")
            link.start(peer)
            // A start that changed nothing means a link was already under way.
            if (link.state.value == LinkState.Idle) return res.sendError(409, "busy")
            owner = Owner(tokenHash(req), link.ceremony)
        }
        res.sendJson(202) {
            beginObject()
            name("state").value("working")
            endObject()
        }
    }

    /** A link is running on this TV, whoever started it; a finished one (its result still showing) is not. */
    private fun busy() = when (link.state.value) {
        LinkState.Idle, is LinkState.Done, is LinkState.Failed -> false
        else -> true
    }

    private suspend fun code(req: HttpRequest, res: HttpResponse) {
        val code = try {
            readString(req, "code")
        } catch (_: IOException) {
            null
        } catch (_: JsonDataException) {
            null
        }
        val mine = synchronized(lock) { owns(req) }
        if (!mine) return res.sendError(409, "busy")
        if (code == null || code.length != LinkRequest.CODE_LENGTH || code.any { it !in '0'..'9' }) return res.sendError(400, "bad_request")
        if (link.state.value !is LinkState.EnteringCode) return res.sendError(409, "not_ready")
        link.submitCode(code)
        res.sendJson(202) {
            beginObject()
            name("state").value("working")
            endObject()
        }
    }

    private fun cancel(req: HttpRequest, res: HttpResponse) {
        req.discardBody()
        synchronized(lock) {
            if (!owns(req)) return res.sendError(409, "busy")
            link.cancel()
            // A code already sent can't be cut off: the link is still running, and still the phone's.
            if (link.state.value != LinkState.Idle) return res.sendJson(200) {
                beginObject()
                name("state").value("working")
                endObject()
            }
            owner = null
        }
        res.sendJson(200) {
            beginObject()
            name("state").value("idle")
            endObject()
        }
    }

    /**
     * Where the link this phone started stands: `showing_code` (type the code the other TV shows),
     * `wrong` (as that, after a wrong one; `left` tries remain), `working`, `waiting` (for the other TV's
     * person to agree), `done`, `failed` (with a `reason`) or `idle` (it ended some other way). A link
     * somebody else started shows as `busy`. A finished link is reported once and then cleared.
     */
    private fun poll(req: HttpRequest, res: HttpResponse) {
        val reply = synchronized(lock) {
            val state = link.state.value
            val mine = owns(req)
            when {
                state == LinkState.Idle -> Poll("idle")
                !mine -> Poll(if (busy()) "busy" else "idle")
                else -> describe(state).also { if (it.state == "done" || it.state == "failed") finish() }
            }
        }
        res.sendJson(200) {
            beginObject()
            name("state").value(reply.state)
            reply.left?.let { name("left").value(it) }
            if (reply.leaves) name("leaves").value(true)
            reply.reason?.let { name("reason").value(it) }
            endObject()
        }
    }

    /** Called with [lock] held: the result has been told, so the TV goes back to idle. */
    private fun finish() {
        owner = null
        link.cancel()
    }

    private class Poll(val state: String, val left: Int? = null, val leaves: Boolean = false, val reason: String? = null)

    private fun describe(state: LinkState): Poll = when (state) {
        is LinkState.EnteringCode ->
            Poll(if (state.wrongCodes > 0) "wrong" else "showing_code", left = (LinkRequest.MAX_ATTEMPTS - state.wrongCodes).coerceAtLeast(0), leaves = state.otherLeaves)
        LinkState.Working -> Poll("working")
        LinkState.Waiting -> Poll("waiting")
        is LinkState.Done -> Poll("done")
        is LinkState.Failed -> Poll("failed", reason = state.reason.wire())
        // This TV is the one being asked: not a link this phone started.
        else -> Poll("busy")
    }

    private fun LinkFailure.wire() = name.lowercase()

    private fun tokenHash(req: HttpRequest): String = sha256Hex(cookieValue(req.headers["cookie"], PHONE_COOKIE).orEmpty())

    /** The string [field] of a JSON object body; null when missing or not a string. */
    private fun readString(req: HttpRequest, field: String): String? {
        var found: String? = null
        req.jsonBody().use { r ->
            r.beginObject()
            while (r.hasNext()) {
                if (r.nextName() == field && r.peek() == JsonReader.Token.STRING) found = r.nextString() else r.skipValue()
            }
            r.endObject()
        }
        return found
    }

    private companion object {
        const val TVS = "/api/tvs"
        const val LINK = "/api/tvs/link"
        const val MAX_BODY = 256L
    }
}
