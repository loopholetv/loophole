package io.github.loopholetv.ui.multiview

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** A view model that notes when it is created, cleared, and what it hears while alive. */
private class Probe(private val shared: MutableSharedFlow<String>) : ViewModel() {
    val heard = mutableListOf<String>()

    init {
        alive++
        created++
        viewModelScope.launch { shared.collect { heard += it } }
        all += this
    }

    override fun onCleared() {
        alive--
    }

    companion object {
        var alive = 0
        var created = 0
        val all = mutableListOf<Probe>()
    }
}

/** A view model that keeps state in its saved-state handle, as the player's does. */
private class Handled(val handle: SavedStateHandle) : ViewModel() {
    init {
        all += this
    }

    companion object {
        val all = mutableListOf<Handled>()
    }
}

@RunWith(RobolectricTestRunner::class)
class HostedViewModelStoreTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private var shown by mutableStateOf(false)
    private val events = MutableSharedFlow<String>(extraBufferCapacity = 8)

    private fun host() {
        Probe.alive = 0
        Probe.created = 0
        Probe.all.clear()
        compose.setContent {
            if (shown) HostedViewModelStore {
                viewModel { Probe(events) }
            }
        }
    }

    private fun visit(on: Boolean) {
        compose.runOnUiThread { shown = on }
        compose.waitForIdle()
    }

    @Test fun afterManyVisitsNoViewModelIsAlive() {
        host()
        repeat(4) {
            visit(true)
            assertEquals("one while full screen shows", 1, Probe.alive)
            visit(false)
            assertEquals("none after Back", 0, Probe.alive)
        }
        assertEquals(4, Probe.created)
    }

    @Test fun aSignalWhileTheGridShowsReachesNoOldViewModel() {
        host()
        visit(true)
        visit(false)
        compose.runOnUiThread { events.tryEmit("sleep timer expired") }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), Probe.all.single().heard)
    }

    @Test fun aSignalWhileFullScreenShowsReachesItsViewModel() {
        host()
        visit(true)
        compose.runOnUiThread { events.tryEmit("sleep timer expired") }
        compose.waitForIdle()
        assertEquals(listOf("sleep timer expired"), Probe.all.single().heard)
    }

    @Test fun aSavedStateHandleEndsWithTheVisitAndTheNextVisitStartsEmpty() {
        Handled.all.clear()
        compose.setContent {
            if (shown) HostedViewModelStore {
                viewModel<Handled>(factory = viewModelFactory { initializer { Handled(createSavedStateHandle()) } })
            }
        }
        visit(true)
        Handled.all.single().handle["handedOff"] = true
        visit(false)
        visit(true)
        assertEquals(2, Handled.all.size)
        assertEquals(null, Handled.all.last().handle.get<Boolean>("handedOff"))
    }
}
