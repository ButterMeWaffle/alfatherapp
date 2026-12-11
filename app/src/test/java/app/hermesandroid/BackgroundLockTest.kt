package app.hermesandroid

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundLockTest {
    @Test fun onlyLocksWithBiometricsEnabledAfterFiveMinutesAway() {
        val stoppedAt = 1_000L
        assertFalse(shouldLockAfterBackground(false, stoppedAt, stoppedAt + 300_001))
        assertFalse(shouldLockAfterBackground(true, 0, 301_000))
        assertFalse(shouldLockAfterBackground(true, stoppedAt, stoppedAt + 300_000))
        assertTrue(shouldLockAfterBackground(true, stoppedAt, stoppedAt + 300_001))
    }
}
