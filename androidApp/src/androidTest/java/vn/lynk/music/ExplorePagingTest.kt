package vn.lynk.music

import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class ExplorePagingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun scrollingBoleroAppendsNewTracks() {
        requireLiveNetwork()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: MusicModel
            scenario.onActivity {
                model = ViewModelProvider(it)[MusicModel::class.java]
                model.load(Request("Bolero"))
            }
            var firstPage = emptySet<String>()
            await("Bolero first page") {
                scenario.onActivity {
                    if (!model.home.busy && model.home.next != null && model.home.request.query == "Bolero") {
                        firstPage = model.home.songs.map { song -> song.id }.toSet()
                    }
                }
                firstPage.isNotEmpty()
            }
            val screen = instrumentation.targetContext.resources.displayMetrics
            val x = screen.widthPixels / 2
            val command = "input swipe $x ${screen.heightPixels * 85 / 100} $x ${screen.heightPixels * 49 / 100} 240"
            await("Bolero adds tracks after scrolling", 45_000) {
                instrumentation.uiAutomation.executeShellCommand(command).use {
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
                }
                var appended = false
                scenario.onActivity {
                    val home = model.home
                    assertFalse("Bolero continuation returned an error", home.error)
                    appended = home.songs.any { it.id !in firstPage }
                }
                appended
            }
        }
    }

    @Test fun anonymousYouTubeMusicHomeLoadsContinuation() {
        requireLiveNetwork()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            var firstPage: Results? = null
            lateinit var model: MusicModel
            scenario.onActivity {
                model = ViewModelProvider(it)[MusicModel::class.java]
                model.load(Request())
            }
            await("YouTube Music first page") {
                scenario.onActivity {
                    firstPage = model.home.takeIf { !it.busy && it.request.query.isEmpty() && it.next != null }
                }
                firstPage != null
            }
            val first = checkNotNull(firstPage)
            scenario.onActivity { model.load(first.request, first) }
            await("YouTube Music appends a second page") {
                var appended = false
                scenario.onActivity {
                    assertFalse("YouTube Music continuation returned an error", model.home.error)
                    appended = model.home.songs.size > first.songs.size
                }
                appended
            }
        }
    }

    private fun requireLiveNetwork() =
        assumeTrue(InstrumentationRegistry.getArguments().getString("live") == "true")

    private fun await(label: String, timeoutMs: Long = 30_000, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!ready()) {
            assertTrue("Timed out: $label", SystemClock.elapsedRealtime() < deadline)
            SystemClock.sleep(100)
        }
    }
}
