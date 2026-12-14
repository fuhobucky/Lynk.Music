package vn.lynk.music

import com.maxrave.kotlinytmusicscraper.videoPattern
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

internal class PlaybackHistory(
    private val scope: CoroutineScope,
    private val api: YouTubeData,
    private val cookie: String,
    private val onExpired: () -> Unit = {},
    private val validSession: () -> Boolean,
) {
    private var active: Listen? = null

    fun playing(video: String?, playlist: String?, position: Long) {
        if (!validSession() || video == null || !videoPattern.matches(video)) return
        if (active?.video != video) {
            finish()
            active = Listen(video, playlist)
        }
        active?.sample(position)
    }

    fun gap(position: Long? = null) {
        active?.let {
            if (position != null) it.sample(position)
            it.flush()
        }
    }

    fun finish(completedAt: Long? = null) {
        active?.finish(completedAt)
        active = null
    }

    private data class WatchTime(val start: Long, val end: Long)

    private inner class Listen(val video: String, playlist: String?) {
        private val updates = Channel<WatchTime>(Channel.BUFFERED)
        private var first = true
        private var start: Long? = null
        private var last: Long? = null

        init {
            scope.launch {
                try {
                    if (!validSession()) return@launch
                    val cpn = newHistoryCpn()
                    val tracking = api.playbackTracking(cookie, video, cpn, playlist) ?: return@launch
                    if (!validSession() || !api.reportPlayback(cookie, tracking, HistoryEvent.Playback, cpn, playlist)) {
                        return@launch
                    }
                    var sentAtr = false
                    for ((from, to) in updates) {
                        if (!validSession()) break
                        val sent = api.reportPlayback(cookie, tracking, HistoryEvent.Watchtime, cpn, playlist, from, to)
                        if (sent && !sentAtr && validSession()) {
                            sentAtr = true
                            api.reportPlayback(cookie, tracking, HistoryEvent.Atr, cpn, playlist)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: AuthorizationExpired) {
                    if (validSession()) onExpired()
                } catch (_: Exception) {
                } finally {
                    updates.cancel()
                }
            }
        }

        fun sample(position: Long) {
            val previous = last
            if (previous == null || position < previous || position - previous > 4_000) {
                flush()
                start = position
            }
            last = position
            val from = start ?: return
            if (position - from >= if (first) 5_000 else 20_000) {
                flush()
                start = position
                last = position
            }
        }

        fun flush() {
            val from = start
            val to = last
            if (from != null && to != null && to > from) {
                updates.trySend(WatchTime(from, to))
                first = false
            }
            start = null
            last = null
        }

        fun finish(completedAt: Long?) {
            val beforeEnd = last
            val completed = completedAt != null && beforeEnd != null && completedAt - beforeEnd in 0..4_000
            if (completed && completedAt != null) sample(completedAt)
            flush()
            if (completed && completedAt != null) updates.trySend(WatchTime(completedAt, completedAt))
            updates.close()
        }
    }
}
