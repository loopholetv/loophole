package io.github.loopholetv.i18n

import io.github.loopholetv.R
import io.github.loopholetv.data.repo.COPY_NOTICE_DATE
import io.github.loopholetv.data.repo.COPY_NOTICE_PREFIX
import io.github.loopholetv.data.repo.ImportError
import io.github.loopholetv.data.repo.PORTAL_ERROR_COPY
import io.github.loopholetv.data.repo.errorCopy
import io.github.loopholetv.record.storage.DRIVE_CREATE_FILE_MESSAGE
import io.github.loopholetv.record.storage.DRIVE_MISSING_MESSAGE
import io.github.loopholetv.record.storage.DRIVE_USE_MESSAGE
import io.github.loopholetv.record.storage.DRIVE_WRITE_MESSAGE
import io.github.loopholetv.record.storage.EXPORT_NOT_FOUND_MESSAGE
import io.github.loopholetv.record.storage.NETWORK_WRITE_MESSAGE
import io.github.loopholetv.record.storage.NFS_REFUSED_MESSAGE
import io.github.loopholetv.record.storage.READ_BACK_MESSAGE
import io.github.loopholetv.record.storage.RECORDINGS_FOLDER
import io.github.loopholetv.record.storage.SHARE_NOT_FOUND_MESSAGE
import io.github.loopholetv.record.storage.SMB_AUTH_MESSAGE
import io.github.loopholetv.record.storage.STORAGE_NOT_SET_UP_MESSAGE
import io.github.loopholetv.record.storage.STORAGE_UNAVAILABLE_MESSAGE
import io.github.loopholetv.record.storage.STORAGE_WRITE_MESSAGE
import io.github.loopholetv.record.storage.StorageKind
import io.github.loopholetv.record.storage.storageMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.MonthDay

class KnownMessagesTest {
    @Test fun storedEnglishMessagesTranslate() {
        assertEquals(UiText.Res(R.string.error_epg_unreachable), knownMessage("Couldn't reach the TV guide server."))
        assertEquals(UiText.Res(R.string.error_server_http, listOf(503)), knownMessage("The server returned an error (503)."))
        assertEquals(
            UiText.Res(R.string.error_file_copy_notice, listOf(UiText.Day(MonthDay.of(12, 2), R.string.format_day_month))),
            knownMessage("Couldn't open the file. Using the copy from 2 Dec."),
        )
        assertEquals(
            UiText.Res(R.string.error_file_copy_notice, listOf("2 Dez")),
            knownMessage("Couldn't open the file. Using the copy from 2 Dez."),
        )
        assertEquals(UiText.Raw("Provider says: banned"), knownMessage("Provider says: banned"))
    }

    @Test fun theCopyNoticeDateRoundTripsForEveryMonth() {
        for (month in 1..12) {
            val stored = COPY_NOTICE_PREFIX + COPY_NOTICE_DATE.format(LocalDate.of(2026, month, 9)) + "."
            assertEquals(stored, knownMessage(stored).resolve(EnglishTexts))
        }
    }

    @Test fun otherPatternsKeepTheirNumbersAndDetail() {
        assertEquals(UiText.Res(R.string.error_epg_http, listOf(404)), knownMessage("The TV guide server returned an error (404)."))
        assertEquals(UiText.Plural(R.plurals.error_epg_sources_failed, 1, listOf(1, 2)), knownMessage("(1 of 2 guide sources failed)"))
        assertEquals(
            UiText.Res(R.string.error_could_not_reach_server, listOf(UiText.Raw("timeout"))),
            knownMessage("Could not reach the server: timeout"),
        )
    }

    @Test fun storageMessagesTranslateWithTheirHostAndFolder() {
        assertEquals(UiText.Res(R.string.error_storage_nas_unreachable, listOf("nas")), knownMessage("Couldn't reach the NAS at nas."))
        assertEquals(
            UiText.Res(R.string.error_storage_nas_unreachable, listOf("10.0.0.9")),
            knownMessage(storageMessage(java.net.ConnectException("refused"), StorageKind.NFS, "10.0.0.9")),
        )
        assertEquals(UiText.Res(R.string.error_storage_cannot_create, listOf("Loophole Recordings")), knownMessage("Cannot create Loophole Recordings"))
        assertEquals("Cannot create Loophole Recordings", UiText.Res(R.string.error_storage_cannot_create, listOf(RECORDINGS_FOLDER)).resolve(EnglishTexts))
        assertEquals("Couldn't reach the NAS at nas.", EnglishTexts.get(R.string.error_storage_nas_unreachable, "nas"))
        assertEquals(UiText.Raw("Cannot create /sdcard/x"), knownMessage("Cannot create /sdcard/x"))
        assertEquals(UiText.Raw("Couldn't reach the NAS at ."), knownMessage("Couldn't reach the NAS at ."))
    }

    @Test fun everyStorageFailureTheScreenCanShowIsKnown() {
        for (text in listOf(
            NFS_REFUSED_MESSAGE, SMB_AUTH_MESSAGE, SHARE_NOT_FOUND_MESSAGE, EXPORT_NOT_FOUND_MESSAGE, NETWORK_WRITE_MESSAGE,
            READ_BACK_MESSAGE, STORAGE_WRITE_MESSAGE, DRIVE_CREATE_FILE_MESSAGE, DRIVE_WRITE_MESSAGE, DRIVE_USE_MESSAGE,
            DRIVE_MISSING_MESSAGE, STORAGE_NOT_SET_UP_MESSAGE, STORAGE_UNAVAILABLE_MESSAGE,
        )) {
            assertTrue(text, knownMessage(text) is UiText.Res)
        }
    }

    @Test fun peerMessagesTranslate() {
        assertEquals(UiText.Res(R.string.setup_wait_pin, listOf(30)), knownMessage("Too many tries. Try again in 30 s"))
        assertEquals(UiText.Res(R.string.setup_wrong_pin), knownMessage("Wrong PIN"))
        assertEquals(UiText.Res(R.string.setup_cancelled), knownMessage("Copy cancelled."))
        assertEquals(UiText.Res(R.string.setup_timed_out), knownMessage("The request timed out."))
        assertEquals(UiText.Res(R.string.setup_failed), knownMessage("Couldn't copy the setup."))
        assertEquals("Too many tries. Try again in 30 s", UiText.Res(R.string.setup_wait_pin, listOf(30)).resolve(EnglishTexts))
        assertEquals(UiText.Raw("Too many tries. Try again in s"), knownMessage("Too many tries. Try again in s"))
        assertEquals(UiText.Raw("Too many tries. Try again in 30 s."), knownMessage("Too many tries. Try again in 30 s."))
    }

    @Test fun nearMissesStayAsTheyAre() {
        for (text in listOf(
            "The server returned an error (abc).",
            "The server returned an error (503). Try later.",
            "Couldn't open the file. Using the copy from ",
            "",
        )) {
            assertEquals(text, UiText.Raw(text), knownMessage(text))
        }
    }

    @Test fun everyKnownMessageMatchesItsEnglish() {
        for ((english, id) in KNOWN_MESSAGES) {
            assertEquals(english, EnglishTexts.get(id))
            assertEquals(english, UiText.Res(id), knownMessage(english))
        }
        assertEquals("The server returned an error (503).", EnglishTexts.get(R.string.error_server_http, 503))
        assertEquals("The TV guide server returned an error (404).", EnglishTexts.get(R.string.error_epg_http, 404))
        assertEquals("(1 of 2 guide sources failed)", EnglishTexts.plural(R.plurals.error_epg_sources_failed, 1, 1, 2))
        assertEquals("Couldn't open the file. Using the copy from 9 Nov.", EnglishTexts.get(R.string.error_file_copy_notice, "9 Nov"))
        assertEquals(COPY_NOTICE_PREFIX + "9 Nov.", EnglishTexts.get(R.string.error_file_copy_notice, "9 Nov"))
        assertEquals("Could not reach the server: refused", EnglishTexts.get(R.string.error_could_not_reach_server, "refused"))
    }

    @Test fun everyImportErrorAndPortalTextIsKnown() {
        val errors = listOf(
            ImportError.Unreachable, ImportError.AuthFailed, ImportError.EmptyPlaylist,
            ImportError.NotAPlaylist, ImportError.Unexpected, ImportError.Http(500),
        )
        for (e in errors) assertTrue(errorCopy(e), knownMessage(errorCopy(e)) is UiText.Res)
        for (text in PORTAL_ERROR_COPY) assertTrue(text, knownMessage(text) is UiText.Res)
    }
}
