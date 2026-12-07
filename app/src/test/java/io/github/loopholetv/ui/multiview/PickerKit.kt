package io.github.loopholetv.ui.multiview

import androidx.paging.PagingSource
import androidx.paging.testing.asPagingSourceFactory
import io.github.loopholetv.data.db.ChannelEntity
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.data.db.GroupRow
import io.github.loopholetv.data.db.GroupSort
import io.github.loopholetv.data.db.RecordingEntity
import io.github.loopholetv.data.db.RecordingState
import io.github.loopholetv.i18n.UiText
import io.github.loopholetv.multiview.MultiviewUi
import io.github.loopholetv.multiview.TileSource
import io.github.loopholetv.multiview.TileStatus
import io.github.loopholetv.multiview.TileUi
import java.time.Instant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

fun pickerChannel(id: Long, name: String = "Channel $id", playlistId: Long = 1, group: String = "News", key: String = "k$id") =
    ChannelEntity(
        id = id, playlistId = playlistId, key = key, number = id.toInt(), name = name, streamUrl = "http://s.example.test/$id",
        logo = null, groupTitle = group, groupOrder = 0, sortOrder = id.toInt(), tvgId = null, tvgName = null,
        userAgent = null, referrer = null, catchupType = null, catchupDays = null, catchupSource = null,
        epgChannelId = "e$id",
    )

val pickerT0: Instant = Instant.parse("2026-12-05T20:00:00Z")

fun pickerRecording(
    id: Long,
    title: String = "Programme $id",
    state: RecordingState = RecordingState.DONE,
    fileName: String? = "f$id.ts",
    start: Instant = pickerT0.plusSeconds(id * 3600),
    channelKey: String = "k1",
    channelName: String = "Channel 1",
    bytes: Long = 1_000,
) = RecordingEntity(
    id = id, playlistId = 1, channelKey = channelKey, channelName = channelName, epgChannelId = null, title = title,
    subTitle = null, episodeKey = null, description = null, start = start, stop = start.plusSeconds(1800),
    padBeforeMin = 0, padAfterMin = 0, state = state, fileName = fileName, bytes = bytes, createdAt = pickerT0,
    startedAt = start, endedAt = if (state == RecordingState.RECORDING) null else start.plusSeconds(1800),
)

/** The lists the picker reads, as rows the test edits. */
class FakePickerSource : PickerSource {
    val lists = mutableMapOf<ChannelScope, List<ChannelEntity>>()
    val groupRows = MutableStateFlow<List<GroupRow>>(emptyList())
    val historyRows = MutableStateFlow<List<ChannelEntity>>(emptyList())
    val recordingRows = MutableStateFlow<List<RecordingEntity>>(emptyList())
    val asked = mutableListOf<ChannelScope>()
    var resolved: (ChannelScope) -> ChannelScope = { it }

    override suspend fun resolve(scope: ChannelScope): ChannelScope = resolved(scope)

    override fun channels(scope: ChannelScope): PagingSource<Int, ChannelEntity> {
        asked += scope
        return (lists[scope] ?: emptyList()).asPagingSourceFactory()()
    }

    override fun groups(): Flow<List<GroupRow>> = groupRows

    override fun history(): Flow<List<ChannelEntity>> = historyRows

    override fun recordings(): Flow<List<RecordingEntity>> = recordingRows
}

fun groupRow(playlistId: Long, title: String, label: String = title, count: Int = 1, playlistName: String = "P") =
    GroupRow(playlistId, title, label, 0, count, playlistName, GroupSort.PLAYLIST)

fun gridOf(vararg sources: TileSource, canAdd: Boolean = true, addNotice: UiText? = null) = MultiviewUi(
    tiles = sources.mapIndexed { i, s ->
        TileUi(i, s, TileStatus.Playing, UiText.Raw("tile"), hasSound = i == 0, recording = s is TileSource.Recording)
    },
    focus = if (sources.isEmpty()) null else 0,
    soundTile = if (sources.isEmpty()) null else 0,
    maxPictures = 4,
    notice = null,
    canAdd = canAdd,
    addNotice = addNotice,
)
