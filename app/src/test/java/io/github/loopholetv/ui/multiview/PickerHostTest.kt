package io.github.loopholetv.ui.multiview

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import io.github.loopholetv.data.db.ChannelScope
import io.github.loopholetv.multiview.MultiviewUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.resetMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class PickerHostTest {
    @get:Rule val compose = createComposeRule()

    @Before fun useRealMain() = Dispatchers.resetMain()

    private var request by mutableStateOf<PickerRequest?>(null)
    private val shown = mutableListOf<PickerViewModel>()

    private fun host() = pickerHost(ChannelScope.All, MutableStateFlow(MultiviewUi.EMPTY)) { vm, _, _ -> shown += vm }

    private fun setUp() {
        val picker = host()
        compose.setContent { request?.let { picker(it, {}, {}) } }
    }

    @Test fun modesFollowTheRequest() {
        assertEquals(PickerMode.Add, pickerModeFor(PickerRequest.Add))
        assertEquals(PickerMode.Change(2), pickerModeFor(PickerRequest.Replace(2)))
    }

    @Test fun openingAddClosingThenOpeningReplaceGivesAFreshPickerInChangeMode() {
        setUp()
        request = PickerRequest.Add
        compose.waitForIdle()
        val first = shown.last()
        assertEquals(PickerMode.Add, first.mode)
        request = null
        compose.waitForIdle()
        request = PickerRequest.Replace(1)
        compose.waitForIdle()
        val second = shown.last()
        assertEquals(PickerMode.Change(1), second.mode)
        assertNotSame(first, second)
    }

    @Test fun changingTheRequestWithoutClosingStillGivesAFreshPicker() {
        setUp()
        request = PickerRequest.Add
        compose.waitForIdle()
        val first = shown.last()
        request = PickerRequest.Replace(0)
        compose.waitForIdle()
        assertEquals(PickerMode.Change(0), shown.last().mode)
        assertNotSame(first, shown.last())
    }

    @Test fun aRecompositionKeepsThePicker() {
        setUp()
        request = PickerRequest.Add
        compose.waitForIdle()
        val first = shown.last()
        compose.runOnUiThread { }
        compose.waitForIdle()
        assertSame(first, shown.last())
    }
}
