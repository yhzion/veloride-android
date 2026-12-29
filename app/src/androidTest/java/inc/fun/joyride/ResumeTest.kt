package inc.`fun`.joyride

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.lifecycle.Lifecycle.State.CREATED
import androidx.lifecycle.Lifecycle.State.RESUMED
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.AndroidJUnitRunner
import androidx.test.runner.intercepting.SingleActivityFactory
import inc.`fun`.joyride.skydive.Ride
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Simulated stops and resumes only. No Recents, device input, preferences, native node or browser. */
class ResumeTest {
    private val runner = InstrumentationRegistry.getInstrumentation() as AndroidJUnitRunner

    private class Connection : TailnetConnection() {
        override val current = MutableStateFlow<TailnetState>(TailnetState.Off)
        private var enabled = false
        val starts = mutableListOf<Boolean>()
        var opens = 0
        lateinit var result: CompletableDeferred<String?>
        val status = MutableStateFlow<TailnetState>(TailnetState.NeedsLogin(""))

        override fun enabled(context: Context) = enabled
        override fun setEnabled(context: Context, enabled: Boolean) { this.enabled = enabled }
        override suspend fun start(app: Context, restart: Boolean): String? {
            starts.add(restart)
            result = CompletableDeferred()
            return result.await()
        }

        override suspend fun poll() {
            status.collect { publish(it) }
        }

        override suspend fun stop() = Unit
        override suspend fun logout(): String? = error("No signed-in node")
    }

    private class Screen(private val connection: Connection) : MainActivity(connection, { _, _ -> connection.opens++ }) {
        override fun onCreate(state: Bundle?) {
            // Use the normal page restoration path without changing the phone's setup.
            super.onCreate(state ?: Bundle().apply { putString("page", "TAILNET") })
        }

        var failAfterSave = false
        override fun onSaveInstanceState(out: Bundle) {
            super.onSaveInstanceState(out)
            // Fail between the old activity's snapshot and its replacement, not on a prior resume.
            if (failAfterSave) connection.result.complete("failed")
        }

        override fun stopService(service: Intent): Boolean = false
    }

    private fun withScreen(test: ActivityScenario<MainActivity>.(Connection) -> Unit) {
        assumeTrue("neither an emulator nor lent", Build.HARDWARE == "ranchu" || InstrumentationRegistry.getArguments().getString("lent") == Build.MODEL)
        assumeTrue(!Updates.possible(runner.targetContext) && !Ride.active && !MainActivity.open)
        val connection = Connection()
        runner.interceptActivityUsing(object : SingleActivityFactory<MainActivity>(MainActivity::class.java) {
            override fun create(intent: Intent) = Screen(connection)
        })
        try {
            ActivityScenario.launch(MainActivity::class.java).use { it.test(connection) }
        } finally {
            runner.useDefaultInterceptingActivityFactory()
            runner.runOnMainSync { connection.cancel(runner.targetContext) }
        }
    }

    private fun View.buttons(): Sequence<Button> = sequence {
        if (this@buttons is Button && isShown) yield(this@buttons)
        if (this@buttons is ViewGroup) for (i in 0 until childCount) yieldAll(getChildAt(i).buttons())
    }

    private fun MainActivity.press(label: Int) {
        check(this is Screen)
        val button = window.decorView.buttons().single { it.text == getString(label) }
        assertTrue(button.isEnabled && button.callOnClick())
    }

    @Test fun stoppedFailureRetriesOnceWithoutReopeningLogin() = withScreen { connection ->
        lateinit var original: MainActivity
        onActivity {
            original = it
            assertTrue(connection.starts.isEmpty())
            it.press(R.string.tailnet_login)
            assertEquals(listOf(true), connection.starts)
        }
        moveToState(CREATED)
        runner.runOnMainSync {
            connection.result.complete("failed")
            assertTrue(connection.state.value is TailnetState.Failed)
            assertEquals(listOf(true), connection.starts)
        }
        moveToState(RESUMED)
        onActivity {
            assertSame(original, it)
            assertEquals(listOf(true, false), connection.starts)
        }
        moveToState(CREATED)
        moveToState(RESUMED)
        onActivity {
            assertSame(original, it)
            assertEquals(listOf(true, false), connection.starts)
            connection.result.complete(null)
            assertTrue(connection.state.value is TailnetState.NeedsLogin)
            assertEquals(0, connection.opens)
            it.press(android.R.string.cancel)
            it.press(R.string.tailnet_login)
            assertEquals(listOf(true, false, true), connection.starts)
            connection.result.complete(null)
            assertEquals(1, connection.opens)
        }
        recreate()
        onActivity {
            assertNotSame(original, it)
            assertEquals(1, connection.opens)
            assertEquals(listOf(true, false, true), connection.starts)
        }
    }

    @Test fun failureDuringPollingDiscardsLoginEvenWithoutAnotherStart() = withScreen { connection ->
        onActivity { it.press(R.string.tailnet_login) }
        moveToState(CREATED)
        runner.runOnMainSync {
            // The same node recovers before the UI collects either status. No retry can clear the request.
            connection.status.value = TailnetState.Failed("stopped")
            connection.result.complete(null)
            assertTrue(connection.state.value is TailnetState.Failed)
            connection.status.value = TailnetState.NeedsLogin("")
            assertTrue(connection.state.value is TailnetState.NeedsLogin)
        }
        moveToState(RESUMED)
        onActivity {
            assertEquals(listOf(true), connection.starts)
            assertEquals(0, connection.opens)
            it.press(R.string.tailnet_continue)
            assertEquals(1, connection.opens)
        }
    }

    @Test fun recreationKeepsOnlyTheUnfinishedRequest() = withScreen { connection ->
        onActivity {
            it.press(R.string.tailnet_login)
            (it as Screen).failAfterSave = true
        }
        recreate()
        onActivity {
            assertEquals(listOf(true, false), connection.starts)
            connection.result.complete(null)
            assertEquals(0, connection.opens)
            it.press(android.R.string.cancel)
            it.press(R.string.tailnet_login)
        }
        recreate()
        onActivity {
            assertEquals(listOf(true, false, true), connection.starts)
            connection.result.complete(null)
            assertEquals(1, connection.opens)
        }
    }
}
