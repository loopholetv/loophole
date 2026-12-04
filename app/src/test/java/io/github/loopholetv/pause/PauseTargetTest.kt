package io.github.loopholetv.pause

import io.github.loopholetv.data.settings.PauseWhere
import io.github.loopholetv.record.storage.RecordingStorage
import io.github.loopholetv.record.storage.StorageKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class PauseTargetTest {
    private val usb: RecordingStorage = MemoryStorage()
    private val tv: RecordingStorage = MemoryStorage()

    private fun choose(asked: PauseWhere, kind: StorageKind) = choosePauseTarget(asked, kind, { usb }, { tv })

    @Test fun driveAskedForAndUsedForRecordingsIsUsed() {
        val t = choose(PauseWhere.USB, StorageKind.USB)
        assertSame(usb, t.storage)
        assertEquals(PauseWhere.USB, t.where)
    }

    @Test fun driveAskedForWithoutARecordingsDriveFallsBackToTheTvAndItsReserve() {
        for (kind in listOf(StorageKind.INTERNAL, StorageKind.SMB, StorageKind.NFS, StorageKind.NONE)) {
            val t = choose(PauseWhere.USB, kind)
            assertSame(tv, t.storage)
            assertEquals(PauseWhere.TV, t.where)
        }
    }

    @Test fun tvAskedForIsTheTvWhateverRecordingsUse() {
        for (kind in StorageKind.entries) {
            val t = choose(PauseWhere.TV, kind)
            assertSame(tv, t.storage)
            assertEquals(PauseWhere.TV, t.where)
        }
    }

    @Test fun onlyTheChosenStorageIsBuilt() {
        choosePauseTarget(PauseWhere.TV, StorageKind.USB, { error("drive built") }, { tv })
        choosePauseTarget(PauseWhere.USB, StorageKind.USB, { usb }, { error("tv built") })
    }
}
