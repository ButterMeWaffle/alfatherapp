package app.hermesandroid.auto

import org.junit.Assert.*
import org.junit.Test

class CarAudioBudgetTest {
    @Test fun limitsIndividualChunksAndQueuedBytesAndReleasesCapacity() {
        val budget = CarAudioBudget()
        assertFalse(budget.acquire(1_048_577))
        repeat(4) { assertTrue(budget.acquire(1_048_576)) }
        assertFalse(budget.acquire(1))
        budget.release(1_048_576)
        assertTrue(budget.acquire(1_048_576))
        budget.clear()
        assertTrue(budget.acquire(1))
    }
}
