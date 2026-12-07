package io.github.loopholetv.multiview

import io.github.loopholetv.R
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.displayName
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.player.Playback
import io.github.loopholetv.player.StreamResolver
import io.github.loopholetv.record.RecordingCoordinator
import io.github.loopholetv.record.StreamUse
import io.github.loopholetv.record.TileClaim
import io.github.loopholetv.record.Use
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the grid needs of the provider connection count; [RecordingCoordinator] answers it in the app. */
interface TileClaims {
    /** Counts a live picture of [channel] on its provider when there is room; [register] runs inside the same decision. */
    suspend fun claimTile(channel: ChannelEntity, register: suspend () -> Unit): TileClaim

    /**
     * The provider refused a connection the count allowed. Pictures of [notOpened] channels are claimed but have
     * connected nothing yet, so they are not part of what worked.
     */
    suspend fun learnRefusal(channel: ChannelEntity, notOpened: Set<Long> = emptySet())
}

/** [TileClaims] answered by the recording coordinator. */
class CoordinatorClaims(private val coordinator: RecordingCoordinator) : TileClaims {
    override suspend fun claimTile(channel: ChannelEntity, register: suspend () -> Unit): TileClaim =
        coordinator.claimTile(channel, register)

    override suspend fun learnRefusal(channel: ChannelEntity, notOpened: Set<Long>) =
        coordinator.learnRefusal(channel, notOpened)
}

/**
 * The pictures of Multiview. Each live picture is one use of its provider's host from the moment its slot is
 * claimed until it is released: a picture that is not granted opens nothing and holds nothing, and every
 * reconnect of a granted one reuses the slot it has. Pictures open one at a time, and the idle connections of
 * the pictures' own client are cleared before each open, so a provider that counts a released connection a
 * little longer than we do is not asked for two.
 *
 * Used on the main thread. A tile that was removed, replaced or released never touches the grid again.
 */
class MultiviewController(
    private val scope: CoroutineScope,
    private val claims: TileClaims,
    private val resolver: StreamResolver,
    private val tileFactory: TilePlayerFactory,
    private val decoderBudget: DecoderBudget,
    private val playback: Playback,
    private val channelOf: suspend (channelId: Long) -> ChannelEntity?,
    private val hostOf: suspend (ChannelEntity) -> String?,
    /** Clears the idle connections of the player, the cast relay and the recorder-free pools, as a channel change does. */
    private val evictPlayerIdle: suspend () -> Unit,
    /** Clears the idle connections of the pictures' own client. */
    private val evictTileIdle: suspend () -> Unit,
    private val clockMs: () -> Long = { System.nanoTime() / NANOS_PER_MS },
    private val recordings: RecordingTileSource = RecordingTileSource.NONE,
    /** Whether a decoder that is not a hardware one exists for a video format, as the full-screen player would use. */
    private val softwareDecoderExists: (mime: String) -> Boolean = { false },
    /** The lock lookups and the PIN state; a picture of a locked channel never plays. */
    private val locks: TileLocks = TileLocks.NONE,
) {
    private val slots = mutableListOf<Picture>()
    private var nextId = 0

    /** The picture the focus is on; null when it is on the add tile. */
    private var focusId: Int? = null

    /** The picture that has the sound, by id. Moves to another picture only after the focus has rested on it. */
    private var soundId: Int? = null

    /** True while the sound is on its way to another picture: nobody is heard until the focus has rested. */
    private var soundMoving = false
    private var soundMoveJob: Job? = null

    /** Bumped by every entry and by [forget]: an entry that finds it changed meanwhile is no longer wanted. */
    private var epoch = 0

    /** The end of the chain of tiles opening one after another. */
    private var tail: Deferred<Unit> = CompletableDeferred(Unit)

    /** What [releaseAll] let go of, in order, for [reopenAll]; empty once the grid is forgotten or started afresh. */
    private var remembered: List<TileSource> = emptyList()

    /** Serialises entering and leaving, so a leave that comes in while an entry is under way waits for it. */
    private val lifecycle = Mutex()

    /** Set when the grid was dropped from outside the screen (the sleep timer); cleared by the next entry. */
    private var ended = false

    /** What the notice line of the grid says now, for a while after locked pictures were closed. */
    private var notice: UiText? = null
    private var noticeJob: Job? = null

    private val held = MutableStateFlow<Map<Int, StreamUse>>(emptyMap())
    private val _ui = MutableStateFlow(MultiviewUi.EMPTY)
    private val _playing = MutableStateFlow(false)

    val ui: StateFlow<MultiviewUi> = _ui.asStateFlow()

    /** Whether any picture is playing (the screen stays on while it is). */
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    /** The provider streams the live pictures hold now, as an immutable snapshot readable from any thread. */
    fun uses(): List<StreamUse> = held.value.values.toList()

    private val hooks = object : TileHooks {
        override fun changed(tile: Picture) = publish()

        override fun freed(tile: Picture) {
            held.update { it - tile.id }
        }

        override suspend fun providerRefused(tile: Tile) {
            val refused = tile.channel ?: return
            val queued = slots.filterIsInstance<Tile>()
                .filter { it !== tile && it.channel == null && !it.released }
                .map { it.source.channelId }
            claims.learnRefusal(refused, queued.toSet())
        }

        override fun decoderFailed(tile: Picture, noDecoder: Boolean): Int {
            // Every picture that holds a decoder counts, the failed one too: one fewer than that was working.
            val holding = slots.count { it.decoderHeld }
            if (noDecoder) return R.string.multiview_channel_not_supported
            decoderBudget.learnFailure(holding)
            return if (holding <= 1) R.string.multiview_channel_not_supported else R.string.multiview_no_more_pictures
        }

        override fun formatUnsupported(tile: Picture, mime: String?): Int {
            val onlySoftware = mime != null && mime.startsWith("video/") && softwareDecoderExists(mime)
            return if (onlySoftware) R.string.multiview_channel_not_supported else R.string.multiview_format_unsupported
        }

        override fun firstFrame(tile: Picture) {
            slots.filter { it !== tile }.forEach { it.checkSilent() }
        }

        override fun anotherRendered(tile: Picture): Boolean = slots.any { it !== tile && it.hasRenderedFirstFrame }

        override fun maxVideo(): Pair<Int, Int> = decoderBudget.perTileMaxVideo(slots.size)

        override suspend fun recordingAllowed(tile: Picture, info: RecordingInfo): Boolean {
            if (!recordingIsLocked(info.lock)) return true
            dropLocked(tile)
            return false
        }
    }

    init {
        // The PIN went back to locked (the lock timer, leaving the app): whatever is locked closes at once.
        scope.launch {
            locks.pinLocked.distinctUntilChanged().catch { }.collect { locked -> if (locked) closeLocked() }
        }
    }

    /**
     * Starts a grid with [entering] as its one picture (and the add tile): lets go of the live player's
     * stream exactly as a channel change does, then claims and opens [entering]. Returns the generation of this
     * grid, which [forget] accepts so a late call for a grid that was replaced does nothing.
     */
    suspend fun open(entering: ChannelEntity): Int {
        val mine = ++epoch
        lifecycle.withLock {
            remembered = emptyList()
            ended = false
            clearNotice()
            releaseTiles()
            playback.stop()
            playback.endBuffer()
            evictPlayerIdle()
            if (mine != epoch) return@withLock
            placeAt(0, TileSource.Live(entering.id, entering.playlistId), entering)
            focusId = slots.firstOrNull()?.id
            publish()
        }
        return mine
    }

    /**
     * Moves the focus to the picture at [index]; null, or an index past the last picture, is the add tile. The
     * picture that had the sound is muted at once; the new one gets it after the focus has rested on it for
     * [SOUND_REST_MS]. Focus on the add tile, or on a picture that shows a message, leaves the sound where it was.
     */
    fun focus(index: Int?) {
        focusId = index?.let { slots.getOrNull(it) }?.id
        val focused = slots.firstOrNull { it.id == focusId }
        val holder = slots.firstOrNull { it.id == soundId }
        soundMoveJob?.cancel()
        soundMoveJob = null
        soundMoving = false
        if (focused != null && focused.canHaveSound && holder != null && holder.canHaveSound && focused !== holder) {
            soundMoving = true
            soundMoveJob = scope.launch {
                delay(SOUND_REST_MS)
                if (focusId == focused.id && focused.canHaveSound) soundId = focused.id
                soundMoving = false
                soundMoveJob = null
                publish()
            }
        }
        publish()
    }

    /** Pauses or resumes the focused picture when it is a recording; a live picture is left alone. */
    fun togglePlayPause() {
        val focused = slots.firstOrNull { it.id == focusId } as? RecordingTile ?: return
        focused.togglePause()
    }

    /**
     * Where the recording picture at [index] is, saved as where that recording was left, for the player that takes
     * it full screen; null for any other picture. This is the only place a position is written.
     */
    suspend fun positionForFullScreen(index: Int): Long? {
        val recording = slots.getOrNull(index) as? RecordingTile ?: return null
        val position = recording.positionMs()
        recordings.savePosition(recording.source.id, position)
        return position
    }

    /** Adds a picture to the grid when there is room for it and it is not already in it. */
    fun add(source: TileSource) {
        if (!mayAdd(source)) return
        placeAt(slots.size, source)
    }

    /** Replaces the picture at [index] with [source]; the old one is released first and the cell is kept. */
    fun replace(index: Int, source: TileSource) {
        val old = slots.getOrNull(index) ?: return
        if (old.source == source || slots.any { it !== old && it.source == source }) return
        if (!decoderBudget.mayAdd(slots.count { it !== old && it.holdsDecoder })) return
        val focusedOld = focusId == old.id
        old.release()
        slots.removeAt(index)
        // The new picture takes the cell and, with it, the focus, so the sound moves to it.
        if (focusedOld) focusId = nextId
        placeAt(index, source)
    }

    /** Removes the picture at [index], freeing its connection at once; the grid ends with its last picture. */
    fun remove(index: Int) {
        val tile = slots.getOrNull(index) ?: return
        tile.release()
        slots.removeAt(index)
        publish()
    }

    /**
     * Releases every picture and returns once their idle connections are cleared. Safe to call again. The set of
     * pictures is kept, for [reopenAll], until the grid is forgotten or started afresh.
     */
    suspend fun releaseAll() {
        lifecycle.withLock {
            // Nothing to let go of: no suspension, so a play after a grid was left starts as it always did.
            if (slots.isEmpty()) return
            remembered = slots.filter { it.status !is TileStatus.Closed }.map { it.source }
            releaseTiles()
            evictTileIdle()
        }
    }

    /**
     * Opens again the pictures [releaseAll] let go of, in their order and one after another, with the picture of
     * [focus] (else the first) focused so it has the sound. Whatever a full-screen player held is let go of first,
     * as a channel change does. Does nothing while a grid shows, or once the grid was forgotten.
     */
    suspend fun reopenAll(focus: TileSource? = null) {
        val mine = epoch
        lifecycle.withLock {
            if (mine != epoch || slots.isNotEmpty() || remembered.isEmpty()) return@withLock
            playback.stop()
            playback.endBuffer()
            evictPlayerIdle()
            if (mine != epoch) return@withLock
            val again = remembered
            remembered = emptyList()
            var closedLocked = false
            for (source in again) {
                // Locks are looked at again before anything opens: the PIN may have been left behind meanwhile.
                if (source is TileSource.Live && lockedNow(source)) {
                    closedLocked = true
                    continue
                }
                if (!decoderBudget.mayAdd(slots.count { it.holdsDecoder })) break
                placeAt(slots.size, source)
            }
            if (closedLocked) flagLocked()
            focusId = (slots.firstOrNull { it.source == focus } ?: slots.firstOrNull())?.id
            // The picture that was taken full screen gets the sound at once: nobody is moving the focus onto it.
            soundId = focusId
            publish()
        }
    }

    /** Whether a live picture of [channelId] is up and has not been released. */
    fun liveTileOn(channelId: Long): Boolean =
        slots.any { it is Tile && !it.released && it.source.channelId == channelId }

    /**
     * Closes one live picture that holds a connection on [host], for a recording that needs it: the last one added
     * that does not have the sound, else the one that has it. The picture stays in its cell, closed, and offers the
     * picker; its player and connection are let go of, and the pictures' idle connections cleared, before this
     * returns. False when no live picture holds [host].
     */
    suspend fun closeOneLiveTileOn(host: String): Boolean {
        val holding = held.value
        val onHost = slots.filterIsInstance<Tile>().filter { !it.released && holding[it.id]?.host == host }
        val pick = onHost.filter { it.id != soundId }.maxByOrNull { it.id } ?: onHost.maxByOrNull { it.id } ?: return false
        pick.close(TileStatus.Closed(UiText.Res(R.string.multiview_closed_for_recording)))
        publish()
        evictTileIdle()
        return true
    }

    /**
     * Turns the live picture of [channelId] into the picture of recording [recordingId], in the same cell with the
     * same focus and sound. The live picture lets go of its player and connection, and the pictures' idle connections
     * are cleared, before this returns; the recording's picture opens only when the recording has something to play.
     * A live picture the grid does not have changes nothing.
     */
    suspend fun convertToRecording(channelId: Long, recordingId: Long) {
        val index = slots.indexOfFirst { it is Tile && !it.released && it.source.channelId == channelId }
        if (index < 0) return
        val old = slots[index]
        val source = TileSource.Recording(recordingId)
        val focused = focusId == old.id
        val heard = soundId == old.id
        old.release()
        slots.removeAt(index)
        if (slots.any { it.source == source }) {
            if (focused) focusId = slots.firstOrNull()?.id
            publish()
        } else {
            // The next picture made takes this one's focus and sound, so neither moves.
            if (focused) focusId = nextId
            if (heard) soundId = nextId
            val tile = RecordingTile(nextId++, source, scope, recordings, tileFactory, clockMs, hooks)
            slots.add(index.coerceIn(0, slots.size), tile)
            tile.begin(startsLater = true)
            publish()
        }
        evictTileIdle()
    }

    /**
     * Drops the whole grid at once, without waiting for the pictures' idle connections (they are cleared in the
     * background, so none lingers while the next player connects): the person left Multiview. With [generation],
     * the grid [open] returned that for, a call that finds a newer grid does nothing.
     */
    fun forget(generation: Int? = null) {
        if (generation != null && generation != epoch) return
        epoch++
        remembered = emptyList()
        clearNotice()
        releaseTiles()
        scope.launch {
            try {
                evictTileIdle()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Idle connections close on their own; nothing else is waiting on this.
            }
        }
    }

    /**
     * Drops the whole grid because the TV is going to sleep: every picture is released at once and the set is
     * forgotten; the idle connections are cleared in the background.
     */
    fun releaseAllAndForget() {
        ended = true
        forget()
    }

    // Locks

    private suspend fun channelIsLocked(channel: ChannelEntity): Boolean = try {
        locks.channelLocked(channel.playlistId, channel.key)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // A lookup that fails counts as locked, as in the player.
        true
    }

    private suspend fun recordingIsLocked(lock: RecordingLock): Boolean = try {
        locks.recordingLocked(lock)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        true
    }

    /** Whether the live picture of [source] is locked now; a channel that can not be found is left to its own failure. */
    private suspend fun lockedNow(source: TileSource.Live): Boolean {
        val channel = channelOf(source.channelId) ?: return false
        return channelIsLocked(channel)
    }

    /** Closes every picture that is locked now, without a name or a word about which. */
    private suspend fun closeLocked() {
        for (picture in slots.toList()) {
            // One picture's lookup failing closes that picture and never stops the others or later relocks.
            val locked = try {
                when (picture) {
                    is Tile -> (picture.channel ?: channelOf(picture.source.channelId))?.let { channelIsLocked(it) } ?: false
                    is RecordingTile -> picture.lock?.let { recordingIsLocked(it) } ?: false
                    else -> false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                true
            }
            if (locked) dropLocked(picture)
        }
    }

    /** Lets go of [picture] and takes it out of the grid, and says that locked pictures were closed. */
    private fun dropLocked(picture: Picture) {
        val index = slots.indexOf(picture)
        picture.release()
        held.update { it - picture.id }
        if (index < 0) return
        slots.removeAt(index)
        flagLocked()
        publish()
    }

    private fun flagLocked() {
        notice = UiText.Res(R.string.multiview_locked_closed)
        noticeJob?.cancel()
        noticeJob = scope.launch {
            delay(NOTICE_MS)
            notice = null
            noticeJob = null
            publish()
        }
        publish()
    }

    private fun clearNotice() {
        noticeJob?.cancel()
        noticeJob = null
        notice = null
    }

    private fun releaseTiles() {
        val all = slots.toList()
        slots.clear()
        soundMoveJob?.cancel()
        soundMoveJob = null
        soundMoving = false
        focusId = null
        soundId = null
        for (tile in all) tile.release()
        held.value = emptyMap()
        tail = CompletableDeferred(Unit)
        publish()
    }

    private fun mayAdd(source: TileSource): Boolean {
        if (slots.size >= MAX_PICTURES) return false
        if (slots.any { it.source == source }) return false
        return decoderBudget.mayAdd(slots.count { it.holdsDecoder })
    }

    private fun placeAt(index: Int, source: TileSource, preloaded: ChannelEntity? = null) {
        when (source) {
            is TileSource.Live -> {
                val tile = Tile(nextId++, source, scope, resolver, tileFactory, evictTileIdle, clockMs, hooks)
                slots.add(index.coerceIn(0, slots.size), tile)
                val previous = tail
                tail = tile.settled
                scope.launch { start(tile, previous, preloaded) }
            }
            is TileSource.Recording -> {
                // A recording is a local file: no connection to wait for, and none held.
                val tile = RecordingTile(nextId++, source, scope, recordings, tileFactory, clockMs, hooks)
                slots.add(index.coerceIn(0, slots.size), tile)
                tile.begin()
            }
        }
        publish()
    }

    /** Claims the tile's slot at once, then opens it after the picture before it has settled. */
    private suspend fun start(tile: Tile, previous: Deferred<Unit>, preloaded: ChannelEntity?) {
        try {
            startClaimed(tile, previous, preloaded)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A lookup that failed ends this picture and lets the next one open.
            tile.refuse(TileStatus.Message(UiText.Res(R.string.multiview_error_cant_open)), shownName = null)
        }
    }

    private suspend fun startClaimed(tile: Tile, previous: Deferred<Unit>, preloaded: ChannelEntity?) {
        val channel = preloaded ?: channelOf(tile.source.channelId)
        if (tile.released || tile.closed) return
        if (channel == null) {
            tile.refuse(TileStatus.Message(UiText.Res(R.string.multiview_error_cant_open)), shownName = null)
            return
        }
        // Before anything is claimed or opened: a locked channel costs no connection and no decoder.
        if (channelIsLocked(channel)) {
            if (!tile.released) dropLocked(tile)
            return
        }
        if (tile.released) return
        val host = hostOf(channel)
        val claim = claims.claimTile(channel) {
            // Inside the count's own decision: only note the use, and only for a picture still wanted.
            if (host != null && !tile.released && !tile.closed) {
                held.update { it + (tile.id to StreamUse(host, Use.MULTIVIEW, channel.id)) }
            }
        }
        if (tile.released || tile.closed) {
            held.update { it - tile.id }
            return
        }
        when (claim) {
            TileClaim.Granted, TileClaim.UnknownProvider -> {
                previous.await()
                if (tile.released || tile.closed) return
                // The wait may have been long: look once more just before the picture plays.
                if (channelIsLocked(channel)) {
                    if (!tile.released) dropLocked(tile)
                    return
                }
                if (tile.released) return
                tile.begin(channel)
            }
            TileClaim.Locked -> dropLocked(tile)
            is TileClaim.Refused -> tile.refuse(limitMessage(claim), UiText.Raw(channel.displayName))
        }
    }

    private fun limitMessage(refused: TileClaim.Refused): TileStatus.Message {
        val why = refused.reason
        val hint = UiText.Res(R.string.multiview_limit_default_hint).takeIf { why.limitIsDefault && !why.learned }
        val recordings = UiText.Plural(R.plurals.multiview_limit_recordings, why.byRecordings).takeIf { why.byRecordings > 0 }
        return TileStatus.Message(
            UiText.Plural(R.plurals.multiview_limit_reached, why.limit),
            details = listOfNotNull(hint, recordings),
        )
    }

    private fun publish() {
        settleSound()
        applyMaxVideo()
        val picturesHoldingDecoders = slots.count { it.holdsDecoder }
        val roomForMore = slots.size < MAX_PICTURES
        val allowed = roomForMore && decoderBudget.mayAdd(picturesHoldingDecoders)
        val soundIndex = if (soundMoving) null else slots.indexOfFirst { it.id == soundId }.takeIf { it >= 0 }
        _ui.value = MultiviewUi(
            tiles = slots.mapIndexed { index, it ->
                TileUi(
                    it.id, it.source, it.status, it.name,
                    hasSound = index == soundIndex,
                    recording = it.source is TileSource.Recording,
                    inProgress = it.inProgress,
                    player = it.player,
                )
            },
            focus = slots.indexOfFirst { it.id == focusId }.takeIf { it >= 0 },
            soundTile = soundIndex,
            maxPictures = decoderBudget.cap,
            notice = notice,
            canAdd = allowed,
            addNotice = capNotice(roomForMore && !allowed),
            resting = slots.isEmpty() && remembered.isNotEmpty(),
            ended = ended,
        )
        _playing.value = slots.any { it.status == TileStatus.Playing || it.status == TileStatus.Connecting }
    }

    /** The video limit the live pictures were last given; null when none has been given since the grid started. */
    private var appliedMaxVideo: Pair<Int, Int>? = null

    /** Gives every picture the limit for the number of pictures now, when that limit differs from the last one. */
    private fun applyMaxVideo() {
        val limit = decoderBudget.perTileMaxVideo(slots.size)
        if (limit == appliedMaxVideo) return
        appliedMaxVideo = limit
        for (picture in slots) picture.setMaxVideo(limit.first, limit.second)
    }

    /** What the add tile says when the device, not the count of four, stops another picture. */
    private fun capNotice(stoppedByCap: Boolean): UiText? = when {
        !stoppedByCap -> null
        decoderBudget.cap <= 1 -> UiText.Res(R.string.multiview_one_picture_only)
        else -> UiText.Plural(R.plurals.multiview_up_to_pictures, decoderBudget.cap)
    }

    /**
     * Keeps the sound with a picture that can have it: when the one that had it is gone or shows a message it goes to
     * the focused picture, else to the first that can; then each picture is told whether it is heard. Muting comes
     * before unmuting, so two pictures never hold audio focus at once.
     */
    private fun settleSound() {
        val holder = slots.firstOrNull { it.id == soundId }
        if (holder == null || !holder.canHaveSound) {
            soundMoveJob?.cancel()
            soundMoveJob = null
            soundMoving = false
            soundId = (slots.firstOrNull { it.id == focusId && it.canHaveSound } ?: slots.firstOrNull { it.canHaveSound })?.id
        }
        val heard = if (soundMoving) null else soundId
        for (picture in slots) if (picture.id != heard) picture.setSound(false)
        slots.firstOrNull { it.id == heard }?.setSound(true)
    }

    companion object {
        /** How long the focus rests on a picture before it gets the sound. */
        const val SOUND_REST_MS = 250L

        /** How long "Locked channels were closed." stays on the grid. */
        const val NOTICE_MS = 6_000L

        private const val MAX_PICTURES = 4
        private const val NANOS_PER_MS = 1_000_000L
    }
}
