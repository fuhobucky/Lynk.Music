package vn.lynk.music

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.platform.app.InstrumentationRegistry
import com.maxrave.kotlinytmusicscraper.Track
import com.maxrave.kotlinytmusicscraper.YouTube
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

@UnstableApi
class PlaybackTest {
    private val live = InstrumentationRegistry.getArguments().getString("live") == "true"
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as MusicApp

    private fun waitFor(predicate: () -> Boolean) {
        val limit = SystemClock.elapsedRealtime() + 12000
        while (SystemClock.elapsedRealtime() < limit) {
            var ok = false
            instrumentation.runOnMainSync { ok = predicate() }
            if (ok) return
            SystemClock.sleep(100)
        }
        fail("Timed out waiting for session state")
    }

    private fun controller(): MediaController {
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        return MediaController.Builder(app, token).buildAsync().get(10, TimeUnit.SECONDS)
    }

    private fun wav(): ByteArray {
        val length = 16000 * 30
        return ByteBuffer.allocate(length + 44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()).putInt(length + 36).put("WAVEfmt ".toByteArray())
            putInt(16).putShort(1).putShort(1).putInt(8000).putInt(16000)
            putShort(2).putShort(16).put("data".toByteArray()).putInt(length)
        }.array()
    }

    @Test fun coldMediaPlayRestoresPlaylistAndTransport() {
        assumeTrue(!live && InstrumentationRegistry.getArguments().getString("bounds") != "true")
        val factory = app.audioSource
        app.audioSource = DataSource.Factory { ByteArrayDataSource(wav()) }
        val pref = app.getSharedPreferences("playback", Context.MODE_PRIVATE)
        val queue = listOf(Track("a1234567890","Một"), Track("b1234567890","Hai"), Track("c1234567890","Ba"))
        pref.edit().clear().putString("session", Resume(queue,1,5400).encode()).commit()
        app.library.update { copy(sponsorBlock = false) }
        app.sendBroadcast(Intent(Intent.ACTION_MEDIA_BUTTON).setClass(app, ResumeReceiver::class.java)
            .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY)))
        SystemClock.sleep(1000)
        val player = controller()
        try {
            waitFor { player.isPlaying && player.currentPosition >= 5400 }
            instrumentation.runOnMainSync {
                assertEquals(3, player.mediaItemCount)
                assertEquals("Hai", player.mediaMetadata.title.toString())
                assertTrue(player.hasNextMediaItem())
                player.seekToNextMediaItem()
            }
            waitFor { player.isPlaying && player.currentMediaItemIndex == 2 }
            instrumentation.runOnMainSync { player.seekToPreviousMediaItem() }
            waitFor { player.currentMediaItemIndex == 1 }
            instrumentation.runOnMainSync { player.pause(); player.seekTo(9100) }
            waitFor { !player.isPlaying && player.currentPosition in 9000..9300 }
            waitFor { restore(pref.getString("session", null))?.position in 9000L..9300L }
        } finally {
            instrumentation.runOnMainSync { player.release() }
            app.audioSource = factory
        }
    }

    @Test fun liveYouTubeMusic() = runBlocking {
        assumeTrue(live)
        val tracks = YouTube.catalog("Sơn Tùng").tracks
        assertTrue(tracks.size > 1)
        val playlists = YouTube.catalog("nhạc Việt", true).tracks
        assertTrue(playlists.first().collection)
        assertTrue(YouTube.catalog(browseId = playlists.first().id).tracks.isNotEmpty())
        val player = controller()
        try {
            instrumentation.runOnMainSync {
                player.setMediaItems(tracks.map { it.item() })
                player.prepare()
                player.play()
            }
            for (i in 1..90) {
                var playing = false
                instrumentation.runOnMainSync {
                    assertNull(player.playerError)
                    playing = player.isPlaying && player.currentPosition > 2000
                }
                if (playing) return@runBlocking
                SystemClock.sleep(1000)
            }
            fail("No live playback after 90 seconds")
        } finally {
            instrumentation.runOnMainSync { player.pause(); player.release() }
        }
    }
}
