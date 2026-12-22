package io.github.loopholetv.ui.player

import android.text.format.DateFormat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.loopholetv.LoopholeApp
import io.github.loopholetv.R
import io.github.loopholetv.data.db.isChannelLocked
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.data.db.ref
import io.github.loopholetv.ui.guide.GuideFormat
import io.github.loopholetv.record.bookedChannelIds
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.ZoneId

/** Builds [PlayerViewModel] from the app container (see [PlayerViewModel.factory]). */
internal fun playerViewModelFactory(channelId: Long, scope: ChannelScope, archiveFrom: Instant?, multiview: Boolean = false, castOffered: Boolean = true): ViewModelProvider.Factory =
    viewModelFactory {
        initializer {
            val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as LoopholeApp
            val c = app.container
            // Built per call: the language can change while the player is open.
            fun format() = GuideFormat(
                DateFormat.is24HourFormat(app), ZoneId.systemDefault(), c.appLocale.locale(),
                c.appLocale.texts().get(R.string.format_day_date),
            )
            val profile = c.currentProfile()
            PlayerViewModel(
                channelId = channelId,
                scope = scope,
                playback = c.playback,
                channels = DaoPlayerChannels(c.db.channelDao(), c.scopedChannels, profile),
                nowAndNext = c.shiftedProgrammes::nowAndNext,
                formatClock = { instant -> format().let { "${it.date(instant)}  ${it.time(instant)}" } },
                favouriteRefs = c.favourites.refs(profile),
                toggleFavourite = { c.favourites.toggle(profile, it) },
                recent = c.history.recent(profile),
                startGate = c.startGate,
                settings = c.settingsStore.settings.map { it.playback },
                updatePlayback = { t -> c.settingsStore.update { it.copy(playback = t(it.playback)) } },
                channelPlayback = { c.channelPlayback.observe(it.ref) },
                setAspect = { ch, mode -> c.channelEdits.setAspect(ch.ref, mode) },
                sleepTimer = c.sleepTimer,
                previewHold = c.previewHold,
                pipSupported = c.pipSupported,
                savedState = createSavedStateHandle(),
                pipGate = c.pipGate,
                remote = c.settingsStore.settings.map { it.remote },
                archiveFrom = archiveFrom,
                multiviewOffered = multiview,
                castOffered = castOffered,
                format = format(),
                cast = c.castController,
                beforePlay = { ch, live -> c.recordingCoordinator.beforeUserPlay(ch, live) },
                isLocked = { ch -> !c.parentalLock.isUnlocked && c.db.lockDao().isChannelLocked(ch.playlistId, ch.key) },
                schedule = c.scheduleActions,
                recordingChannels = c.recordingRunner.active.map { it.bookedChannelIds() },
                isKids = c.profiles.isKids,
                hideAfterMs = { c.settingsSnapshot.current.appearance.panelHideMs },
            )
        }
    }
