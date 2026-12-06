package app.hermesandroid.auto

import android.os.Looper
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CarStateTest {
    @Test fun carUpdatesAfterLoadingWithoutAPhoneRecomposer() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val notifications = CarSnapshotNotifications(scope)
        val state = mutableStateOf("Loading")
        val observed = mutableListOf<String>()
        try {
            scope.launch { snapshotFlow { state.value }.collect { observed += it } }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("Loading"), observed)

            state.value = "Conversation"
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("Loading", "Conversation"), observed)

            state.value = "Server error"
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf("Loading", "Conversation", "Server error"), observed)
        } finally {
            notifications.close()
            scope.cancel()
        }
    }
}
