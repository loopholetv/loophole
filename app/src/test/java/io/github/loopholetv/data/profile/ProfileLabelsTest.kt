package io.github.loopholetv.data.profile

import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileLabelsTest {
    private fun p(id: String, name: String?, kids: Boolean, at: Long) =
        Profile(ProfileId.parse(id)!!, name, 0, kids, at)

    @Test fun aDuplicateOfADifferentKidsFlagGetsTheSuffixOnThisTvOnly() {
        val main = p("main", "Sam", false, 0)
        val kid = p("00000000000000aa", " sam ", true, 5)
        val flags = ProfileLabels.withDuplicateSuffix(listOf(kid, main))
        assertEquals(false, flags[main.id])
        assertEquals(true, flags[kid.id])
    }

    @Test fun anUnnamedOriginalAnswersToItsLabel() {
        val main = p("main", null, false, 0)
        val other = p("00000000000000bb", "MAIN", true, 3)
        assertEquals(true, ProfileLabels.withDuplicateSuffix(listOf(main, other), "Main")[other.id])
    }

    @Test fun uniqueNamesGetNone() {
        val list = listOf(p("main", null, false, 0), p("00000000000000cc", "Ana", false, 1))
        assertEquals(setOf(false), ProfileLabels.withDuplicateSuffix(list, "Main").values.toSet())
    }
}
