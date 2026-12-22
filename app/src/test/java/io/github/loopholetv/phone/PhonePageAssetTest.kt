package io.github.loopholetv.phone

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Checks on the phone page asset itself: it loads nothing from outside the TV and stays small. */
class PhonePageAssetTest {
    private val file: File = listOf("src/main/assets/phone/index.html", "app/src/main/assets/phone/index.html")
        .map(::File)
        .firstOrNull { it.isFile }
        ?: error("phone/index.html not found from ${File("").absolutePath}")

    private val page: String = file.readText()

    @Test
    fun noExternalUrls() {
        val external = Regex("""(?:\bsrc\s*=|\bhref\s*=|\burl\(|\bfetch\()\s*["'`]?\s*(?:https?:)?//""", RegexOption.IGNORE_CASE)
        val hits = external.findAll(page).map { it.value }.toList()
        assertTrue("external URLs: $hits", hits.isEmpty())
        assertFalse(page.contains("http://", ignoreCase = true))
        assertFalse(page.contains("https://", ignoreCase = true))
    }

    @Test
    fun onlyTheHelperFetches() {
        assertEquals(1, Regex("""\bfetch\(""").findAll(page).count())
        val helper = functionBody("api")
        assertTrue("fetch( is outside api()", helper.contains("fetch("))
        assertTrue(helper.contains("\"X-Loophole\": \"1\""))
        assertTrue(helper.contains("credentials: \"same-origin\""))
    }

    @Test
    fun underSizeBudget() {
        assertTrue("${file.length()} bytes", file.length() < 120 * 1024)
    }

    @Test
    fun phonePageHintNamesCompanion() {
        assertTrue(page.contains("Open Settings → Companion on your TV to see the code"))
        assertFalse(page.contains("Phone page"))
    }

    @Test
    fun hasAllTabs() {
        for (tab in listOf("Playlists", "Channels", "Groups", "More")) {
            assertTrue("tab $tab", page.contains(">$tab</button>"))
        }
    }

    @Test
    fun hasBackupSection() {
        for (text in listOf(
            "Download backup",
            "Restore backup",
            "Passwords don't match",
            "Use at least 6 characters",
            "Backup password",
            "Wrong password",
            "This isn't a Loophole backup",
            "This backup is from a newer version of Loophole. Update this TV first.",
            "Restore this backup?",
            "It replaces this TV's playlists, channel edits, favourites and settings. Backup from ",
            "Backup restored",
            "Type it again",
        )) {
            assertTrue("missing: $text", page.contains(text))
        }
        // The backup card sits above "Forget this phone".
        assertTrue(page.indexOf("Download backup") < page.indexOf(">Forget this phone<"))
    }

    @Test
    fun neverParsesHtmlFromStrings() {
        for (sink in listOf("innerHTML", "outerHTML", "insertAdjacentHTML", "document.write")) {
            assertFalse(sink, page.contains(sink))
        }
    }

    // The TV switcher and linking another TV.

    /** The text between the braces of `const TEXT = {…}`. */
    private fun textBlock(): String {
        val start = page.indexOf("const TEXT = {")
        assertTrue("const TEXT = { not found", start >= 0)
        val open = page.indexOf('{', start)
        var depth = 0
        for (i in open until page.length) {
            when (page[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return page.substring(open, i + 1)
            }
        }
        error("TEXT block is not closed")
    }

    @Test
    fun pageHasTheSwitcherAndTheTextBlock() {
        for (id in listOf("tvName", "tvMenu", "tvList", "tvAdd", "tvNote")) assertTrue(id, page.contains("id=\"$id\""))
        // The texts come first in the script, before any other code.
        val script = page.indexOf("<script>")
        assertTrue(page.indexOf("const TEXT = {") in script until page.indexOf("var TABS"))
        val block = textBlock()
        for (key in listOf("addTv", "openIt", "pinFor", "unreachableTv", "phoneOff", "typeCode", "failed")) assertTrue(key, block.contains("$key:"))
        assertTrue(block.contains("+ Add another TV"))
        assertTrue(block.contains("Open Loophole on it"))
        // The last TV chosen is remembered, where storage may be blocked.
        assertTrue(page.contains("loophole.tv"))
        assertTrue(functionBody("rememberTv").contains("catch"))
        assertTrue(functionBody("savedTv").contains("catch"))
    }

    @Test
    fun callsGoThroughOneApiHelper() {
        assertEquals(1, Regex("""\bfetch\(""").findAll(page).count())
        assertFalse(Regex("""fetch\(\s*["'`]/api/""").containsMatchIn(page))
        assertTrue(functionBody("api").contains("fetch(tvPath(path, target))") || functionBody("api").contains("fetch(tvPath(path, target), init)"))
        // Every call names a path under /api/ (the helper adds the TV).
        val calls = Regex("""\bapi\("(?:GET|POST|PUT|DELETE)",\s*([^,)]+)""").findAll(page).map { it.groupValues[1].trim() }.toList()
        assertTrue(calls.isNotEmpty())
        for (arg in calls) assertTrue(arg, arg.contains("\"/api/") || arg == "path")
    }

    @Test
    fun thisTvSelectedChangesNothing() {
        val body = functionBody("tvPath")
        assertTrue(body.contains("if (tv === null || tv === undefined) return path;"))
        // Paths about this phone and this TV itself never take a prefix.
        val direct = Regex("""var DIRECT = \[([^\]]*)]""").find(page)!!.groupValues[1]
        for (path in listOf("/api/status", "/api/pair", "/api/forget", "/api/tvs", "/api/backup")) assertTrue(path, direct.contains("\"$path\""))
        assertFalse(direct.contains("/api/pin"))
        assertTrue(body.contains("return path;"))
    }

    @Test
    fun otherTvPrefixesTheId() {
        val body = functionBody("tvPath")
        assertTrue(body.contains("\"/api/tv/\" + encodeURIComponent(tv) + path.slice(4)"))
        // The chosen TV is what the helper uses unless the caller names one (the PIN of a particular TV).
        assertTrue(functionBody("api").contains("var target = tv === undefined ? state.selected : tv;"))
    }

    @Test
    fun unreachableTvShowsTheOpenLoopholeLine() {
        assertTrue(textBlock().contains("unreachableTv: \"Can't reach {tv}. Open Loophole on it and try again.\""))
        val fail = functionBody("fail")
        assertTrue(fail.contains("e.status === 502"))
        assertTrue(fail.contains("TEXT.unreachableTv"))
        // A TV that is not serving its page is the same line.
        assertTrue(fail.contains("phone_off"))
        assertTrue(fail.contains("TEXT.phoneOff"))
        assertTrue(textBlock().contains("phoneOff: \"Open Loophole on {tv} and try again.\""))
    }

    @Test
    fun pinPromptNamesTheTvThatAsked() {
        assertTrue(textBlock().contains("pinFor: \"PIN for {tv}\""))
        assertTrue(functionBody("askPin").contains("TEXT.pinFor") || page.contains("fmt(TEXT.pinFor"))
        val helper = functionBody("api")
        // The paired TV's own refusal says so in a header; any other refusal is the chosen TV's.
        assertTrue(helper.contains("X-Loophole-Own"))
        assertTrue(helper.contains("askPin(pinTarget("))
        assertTrue(page.contains("await api(\"POST\", \"/api/pin\", { pin: pin }, tv)"))
    }

    @Test
    fun callsAboutThePairedTvNameItAsTheTarget() {
        // Every call to a route that is always the paired TV's passes the paired-TV target, so a refusal is never the chosen TV's.
        val calls = Regex("""\bapi\("(?:GET|POST|PUT|DELETE)",\s*"/api/(status|pair|forget|tvs|backup)[^\n]*""").findAll(page).map { it.value }.toList()
        assertTrue(calls.size >= 12)
        for (call in calls) assertTrue(call, call.contains("PAIRED)"))
        assertTrue(page.contains("var PAIRED = null;"))
    }

    @Test
    fun theRoutingOfAPinRefusalIsDecidedByOneFunction() {
        val body = functionBody("pinTarget")
        assertTrue(body.contains("return target !== null && !own ? target : null;"))
        assertTrue(functionBody("api").contains("askPin(pinTarget(target, res.headers.get(\"X-Loophole-Own\") === \"1\"))"))
        // Run it, where node is there: a refusal marked as the paired TV's own goes to the paired TV, whoever was asked.
        val node = listOf("/usr/local/bin/node", "/opt/homebrew/bin/node").firstOrNull { File(it).canExecute() }
            ?: System.getenv("PATH").orEmpty().split(File.pathSeparator).map { File(it, "node") }.firstOrNull { it.canExecute() }?.path
        org.junit.Assume.assumeTrue(node != null)
        val script = body + """
            var r = [pinTarget("b", false), pinTarget("b", true), pinTarget(null, false), pinTarget(null, true)];
            console.log(JSON.stringify(r));
        """.trimIndent()
        val proc = ProcessBuilder(node, "-e", script).redirectErrorStream(true).start()
        val out = proc.inputStream.bufferedReader().readText().trim()
        proc.waitFor()
        assertEquals("""["b",null,null,null]""", out)
    }

    @Test
    fun peerNamesAreOnlyEverText() {
        for (fn in listOf("tvItem", "renderTvMenu", "openAdd", "startLink", "pollLink", "finishLink", "showTv", "fmt")) {
            val body = functionBody(fn)
            assertFalse(fn, body.contains("innerHTML") || body.contains("insertAdjacentHTML"))
        }
        // {tv} is replaced through a function, so a name can't act as a replacement pattern.
        assertTrue(functionBody("fmt").contains("function () { return name; }"))
    }

    @Test
    fun noInlineEnglishOutsideTheTextBlockForNewTexts() {
        val block = textBlock()
        val values = Regex(""""((?:[^"\\]|\\.)*)"""").findAll(block).map { it.groupValues[1] }.filter { it.length > 8 && it.contains(' ') }.toList()
        assertTrue(values.size > 20)
        val outside = page.replace(block, "")
        for (text in values) assertFalse("outside the block: $text", outside.contains(text))
        // The elements the switcher builds carry no text of their own.
        val html = page.substring(page.indexOf("<header class=\"bar\">"), page.indexOf("<nav class=\"tabs\""))
        assertEquals(emptyList<String>(), Regex(">([^<>\\s][^<>]*)<").findAll(html).map { it.groupValues[1] }.filter { it != "Loophole" }.toList())
    }

    /** The text of `function <name>(…) { … }`, braces matched. */

    // The Recordings tab.

    @Test
    fun recordingsTabExistsAndFollowsGroups() {
        val groups = page.indexOf("id=\"tab-groups\"")
        val recordings = page.indexOf("id=\"tab-recordings\"")
        val more = page.indexOf("id=\"tab-more\"")
        assertTrue(groups in 0 until recordings && recordings < more)
        assertTrue(page.contains(">Recordings</button>"))
        assertTrue(page.contains("id=\"panel-recordings\""))
        assertTrue(page.contains("var TABS = [\"playlists\", \"channels\", \"groups\", \"recordings\", \"more\"];"))
        assertTrue(functionBody("loadTab").contains("state.tab === \"recordings\") loadRecordings()"))
        // Both lists come from the TV through the one helper.
        val load = functionBody("loadRecordings")
        assertTrue(load.contains("await api(\"GET\", \"/api/recordings\")"))
        assertTrue(load.contains("await api(\"GET\", \"/api/reminders\")"))
        // A TV switch drops what was read from the one before, and a late answer is dropped.
        assertTrue(functionBody("resetForTv").contains("rs.seq += 1;"))
        assertTrue(load.contains("if (seq !== rs.seq) return;"))
    }

    @Test
    fun rowsOfEachSectionOfferTheRightActions() {
        val block = textBlock()
        for (text in listOf(
            "recStop: \"Stop\"", "recCancel: \"Cancel\"", "recCancelSeries: \"Cancel series\"", "recDelete: \"Delete\"",
            "recCancelReminder: \"Cancel reminder\"",
            "recCancelSeriesAsk: \"Cancels the future showings. Recordings you already have are kept.\"",
        )) assertTrue(text, block.contains(text))
        val row = functionBody("recRow")
        assertTrue(row.contains("if (kind === \"now\") acts.push(recButton(TEXT.recStop,"))
        assertTrue(row.contains("if (kind === \"scheduled\") acts.push(recButton(TEXT.recCancel,"))
        assertTrue(row.contains("if (kind === \"over\") acts.push(recButton(TEXT.recDelete,"))
        assertTrue(row.contains("if (kind === \"reminder\") acts.push(recButton(TEXT.recCancelReminder,"))
        // A series offers Cancel series (with its explanation) on a booking and on a reminder, never on a finished recording.
        assertTrue(row.contains("r.series != null && (kind === \"scheduled\" || kind === \"reminder\")"))
        assertTrue(row.contains("window.confirm(TEXT.recCancelSeriesAsk)"))
        assertTrue(row.contains("\"/api/reminders/series/\"") && row.contains("\"/api/recordings/series/\""))
        assertTrue(row.contains("\"/api/recordings/\" + r.id + \"/cancel\""))
        assertTrue(row.contains("\"/api/reminders/\" + r.id + \"/cancel\""))
        // The sections are the TV's, in its order.
        val render = functionBody("renderRecordings")
        val order = listOf("\"now\", d.now", "\"reminders\", rs.reminders", "\"scheduled\", d.scheduled", "\"done\", d.done", "\"notDone\", d.notDone")
        assertEquals(order, order.sortedBy { render.indexOf(it) })
        assertTrue(order.all { render.contains(it) })
    }

    @Test
    fun deleteAndStopAskFirst() {
        val stop = functionBody("stopRecording")
        assertTrue(stop.indexOf("window.confirm(TEXT.recStopAsk)") in 0 until stop.indexOf("recAct("))
        val delete = functionBody("deleteRecording")
        assertTrue(delete.indexOf("window.confirm(TEXT.recDeleteAsk)") in 0 until delete.indexOf("await api("))
        // A file that can't be removed asks, and only a yes retries with force.
        assertTrue(delete.contains("e.status === 409 && e.code === \"file_not_deleted\""))
        assertTrue(delete.indexOf("window.confirm(TEXT.recRemoveAsk)") < delete.indexOf("deleteRecording(r, true)"))
        assertTrue(delete.contains("\"?force=1\""))
        assertTrue(textBlock().contains("recRemoveAsk: \"Couldn't delete the file. Remove it from the list?\""))
        assertTrue(textBlock().contains("recStopAsk:") && textBlock().contains("recDeleteAsk:"))
    }

    @Test
    fun everyStateHasALabelAndTheTabStripScrollsOnNarrowPhones() {
        val block = textBlock()
        for (state in listOf("scheduled", "recording", "done", "stopped", "failed", "skipped", "missed", "cancelled")) {
            assertTrue(state, block.contains("$state: \""))
        }
        assertFalse(block.contains("folder"))
        val css = page.substring(page.indexOf(".tabs {"), page.indexOf(".panel {"))
        assertTrue(css.contains("overflow-x: auto"))
        assertTrue(css.contains("white-space: nowrap"))
        assertFalse(css.contains("flex: 1 1 0"))
        assertTrue(functionBody("selectTab").contains("scrollIntoView"))
    }

    @Test
    fun recordingsRefreshOnFocus() {
        val listener = page.substring(page.indexOf("document.addEventListener(\"visibilitychange\""))
        assertTrue(listener.substringBefore("boot();\n})").contains("else if (!$(\"app\").hidden) loadTab();"))
        // Every action reads the lists again whatever the answer.
        assertTrue(functionBody("recAct").contains("loadRecordings();"))
        assertTrue(functionBody("deleteRecording").contains("loadRecordings();"))
    }

    @Test
    fun lockedRowsShowNothingAndTextsStayInTheBlock() {
        val row = functionBody("recRow")
        // A locked row returns before anything of the recording is read.
        assertTrue(row.indexOf("if (r.locked)") in 0 until row.indexOf("r.title"))
        assertTrue(row.indexOf("if (r.locked)") < row.indexOf("r.channel"))
        assertTrue(functionBody("unlockRecordings").contains("askPin(pinTarget(state.selected, false))"))
        // Titles and channels are only ever text.
        assertTrue(row.contains("el(\"span\", { text: r.title })"))
        for (fn in listOf("recRow", "renderRecordings", "recAct", "stopRecording", "deleteRecording", "unlockRecordings", "loadRecordings")) {
            val body = functionBody(fn)
            assertFalse(fn, Regex("""\"[A-Z][a-z]+""").containsMatchIn(body.replace("\"GET\"", "").replace("\"POST\"", "")))
            assertFalse(fn, body.contains("innerHTML"))
        }
        val block = textBlock()
        for (key in listOf("recNone", "recNoStorage", "recFree", "recWhere", "recSection", "recState", "recLocked", "recUnlock", "recNext")) {
            assertTrue(key, block.contains("$key:"))
        }
    }

    @Test
    fun addPlaylistOffersFromAFile() {
        assertTrue(page.contains("""<input type="radio" name="mode" value="file">From a file</label>"""))
        assertTrue(page.contains("""data-mode="file""""))
        assertTrue(page.contains("""id="f-file" type="file""""))
        // The file goes as the raw body through the one helper, with the name as text in the query.
        val submit = functionBody("submitFile")
        assertTrue(submit.contains("api(\"POST\", \"/api/playlists/upload?name=\" + encodeURIComponent("))
        assertTrue(submit.contains(", file)"))
        assertFalse(submit.contains("innerHTML"))
        assertTrue(functionBody("submitForm").contains("submitFile("))
        // A name that was not typed follows the file's name.
        assertTrue(functionBody("pickFile").contains("name"))
        // Too big a file is refused before it is sent, and the refusals read as the TV's words.
        val block = textBlock()
        for (key in listOf("fileTooBig", "uploadTimeout", "uploadFailed", "sending")) assertTrue(key, block.contains("$key:"))
        assertTrue(functionBody("submitFile").contains("MAX_UPLOAD_BYTES"))
        assertFalse(Regex("""\"[A-Z][a-z]+ """).containsMatchIn(functionBody("submitFile").replace("\"POST\"", "")))
    }

    @Test
    fun fileModeIsHiddenWhileEditing() {
        val open = functionBody("openForm")
        assertTrue(open.contains("""input[name=mode][value=file]"""))
        assertTrue(open.contains(".hidden = editing"))
        // Even if it were reached, a file is never sent for an edit.
        assertTrue(functionBody("submitFile").contains("f.id != null"))
    }

    @Test
    fun replaceFileOnlyForUploaded() {
        val card = functionBody("playlistCard")
        assertTrue(card.contains("p.uploaded === true && el(\"button\", { class: \"btn\", text: TEXT.replaceFile"))
        assertTrue(card.contains("p.uploaded === true && el(\"button\", { class: \"btn\", text: TEXT.rename"))
        val replace = functionBody("replaceFile")
        assertTrue(replace.contains("api(\"POST\", \"/api/playlists/\" + p.id + \"/file\", file)"))
        assertTrue(replace.contains("trackJob("))
        assertTrue(textBlock().contains("replaceFile:"))
        assertEquals(1, Regex("""\bfetch\(""").findAll(page).count())
    }

    @Test
    fun backupAndTmdbCardsBelongToThePairedTvOnly() {
        val body = functionBody("showTv")
        assertTrue(body.contains("\$(\"backupCard\").hidden = state.selected !== null"))
        assertTrue(body.contains("\$(\"tmdbCard\").hidden = state.selected !== null"))
    }

    @Test
    fun theProfileLineThePinRefusalLineAndTheForgotButtonAreInTheTextTable() {
        val block = textBlock()
        for (key in listOf("favouritesOf", "profileMain", "profileChanged", "kidsLocked", "forgotPin", "forgotNote", "forgotAsk", "forgotDone")) {
            assertTrue(key, block.contains("$key:"))
        }
        assertTrue(block.contains("Favourites are {name}'s on this TV."))
        assertTrue(block.contains("Locked items stay hidden in a Kids profile"))
        assertTrue(block.contains("Works on the TV this phone is paired with"))
        assertTrue(page.contains("id=\"forgotBtn\""))
        // The profile line shows only once there are two profiles, and an unrenamed original reads "Main".
        val line = functionBody("showProfile")
        assertTrue(line.contains(") >= 2"))
        assertTrue(line.contains("TEXT.profileMain"))
        // The refusal shows where the PIN pad would have opened.
        assertTrue(page.contains("e.code === \"kids\""))
        // A star names the profile it was drawn for, and a refusal reloads the list.
        assertTrue(functionBody("toggleFavourite").contains("profileId: cs.profileId"))
        assertTrue(functionBody("toggleFavourite").contains("profile_changed"))
    }

    @Test
    fun theForgotButtonAsksToConfirmBeforePosting() {
        val body = functionBody("forgotPin")
        val ask = body.indexOf("window.confirm(TEXT.forgotAsk)")
        val post = body.indexOf("api(\"POST\", \"/api/parental/forgot\", undefined, PAIRED)")
        assertTrue("confirm is missing", ask >= 0)
        assertTrue("the request is missing", post >= 0)
        assertTrue("the request comes before the confirmation", ask < post)
        assertTrue(page.contains("\$(\"forgotBtn\").addEventListener(\"click\", forgotPin)"))
        // It is the only caller of the route, and nothing sends it through the TV switcher.
        assertEquals(1, Regex("""/api/parental/forgot""").findAll(page).count())
    }

    @Test
    fun theButtonIsHiddenWhileBrowsingAnotherTv() {
        assertTrue(functionBody("showTv").contains("\$(\"forgotCard\").hidden = state.selected !== null"))
        assertTrue(page.contains("id=\"forgotCard\""))
    }

    private fun functionBody(name: String): String {
        val start = page.indexOf("function $name(")
        assertTrue("function $name not found", start >= 0)
        val open = page.indexOf('{', start)
        var depth = 0
        for (i in open until page.length) {
            when (page[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return page.substring(start, i + 1)
            }
        }
        error("function $name is not closed")
    }
}
