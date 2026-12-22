package io.github.loopholetv.sync

import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.loopholetv.data.db.AppDatabase
import io.github.loopholetv.data.db.ProfileEntity
import io.github.loopholetv.data.db.inMemoryDb
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProfileResolverTest {
    private lateinit var db: AppDatabase
    private lateinit var resolver: DbProfileResolver

    @Before fun setUp() {
        db = inMemoryDb()
        resolver = DbProfileResolver(db.profileDao())
    }

    @After fun tearDown() = db.close()

    private fun id(n: Int) = "%016x".format(n)

    private suspend fun live(id: String) {
        db.profileDao().upsert(ProfileEntity(id, "N$id", 0, false, false, 1, "n", 1, null))
    }

    private suspend fun gone(id: String, into: String?) {
        db.profileDao().upsert(ProfileEntity(id, null, 0, false, true, 1, "n", 1, into))
    }

    /** Tombstones 1..[hops] each merged into the next, and a live profile at the end. */
    private suspend fun chain(hops: Int) {
        for (i in 1..hops) gone(id(i), id(i + 1))
        live(id(hops + 1))
    }

    @Test fun aLiveProfileIsLive() = runTest {
        live(id(1))
        assertEquals(ProfileTarget.Live(id(1)), resolver.resolve(id(1)))
    }

    @Test fun anUnknownProfileIsDropped() = runTest {
        assertEquals(ProfileTarget.Dropped, resolver.resolve(id(7)))
    }

    @Test fun aDeletedProfileWithoutAWinnerIsDropped() = runTest {
        gone(id(1), null)
        assertEquals(ProfileTarget.Dropped, resolver.resolve(id(1)))
    }

    @Test fun aMergedProfileRedirectsToItsWinner() = runTest {
        chain(1)
        assertEquals(ProfileTarget.Redirect(id(2)), resolver.resolve(id(1)))
    }

    @Test fun aRedirectChainOfMoreThanOneHopEndsAtTheLiveWinner() = runTest {
        chain(3)
        assertEquals(ProfileTarget.Redirect(id(4)), resolver.resolve(id(1)))
        assertEquals(ProfileTarget.Redirect(id(4)), resolver.resolve(id(2)))
    }

    @Test fun eightHopsAreFollowedAndNineAreNot() = runTest {
        chain(8)
        assertEquals(ProfileTarget.Redirect(id(9)), resolver.resolve(id(1)))
        // One more hop in front of it is past the cap.
        gone(id(0), id(1))
        assertEquals(ProfileTarget.Dropped, resolver.resolve(id(0)))
        // The tail of the same chain is still within the cap.
        assertEquals(ProfileTarget.Redirect(id(9)), resolver.resolve(id(2)))
    }

    @Test fun aRedirectWhoseWinnerRowIsMissingIsDropped() = runTest {
        gone(id(1), id(2))
        assertEquals(ProfileTarget.Dropped, resolver.resolve(id(1)))
    }

    @Test fun aChainThatEndsInADeletedProfileIsDropped() = runTest {
        gone(id(1), id(2))
        gone(id(2), null)
        assertEquals(ProfileTarget.Dropped, resolver.resolve(id(1)))
    }

    @Test fun aLoopTerminatesAsDropped() = runTest {
        gone(id(1), id(2))
        gone(id(2), id(1))
        assertEquals(ProfileTarget.Dropped, resolver.resolve(id(1)))
    }
}
