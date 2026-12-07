package io.github.loopholetv

import android.os.Looper
import java.util.concurrent.TimeUnit
import org.robolectric.Shadows.shadowOf

/**
 * Runs the main looper past its pending frames. A test that builds the real activity leaves Compose's process-wide
 * UI dispatcher (which Paging's lists also collect on) with a dispatch and a frame scheduled; Robolectric then drops the
 * looper's queue, the dispatcher still believes both are on their way, and no later test's paged list ever loads.
 * Call this once the activity is destroyed.
 */
fun settleMainLooper() {
    shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
}
