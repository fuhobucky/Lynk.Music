package vn.lynk.music

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaButtonReceiver
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.maxrave.kotlinytmusicscraper.*
import com.maxrave.media3.di.provideAudioAttributes
import com.maxrave.media3.di.provideLoadControl
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

private const val HISTORY_PLAYLIST = "history_playlist"

fun Track.item(): MediaItem = item(null)

internal fun Track.item(playlist: String?): MediaItem = MediaItem.Builder()
    .setMediaId(id)
    .setUri("lynkmusic://audio/$id")
    .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist)
        .setArtworkUri(image.takeIf { it.isNotBlank() }?.let(Uri::parse))
        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
        .setExtras(Bundle().apply {
            putInt("seconds", duration)
            if (playlist != null) putString(HISTORY_PLAYLIST, playlist)
        }).build())
    .build()

fun MediaItem.track() = Track(mediaId, mediaMetadata.title?.toString().orEmpty(),
    mediaMetadata.artist?.toString().orEmpty(), mediaMetadata.artworkUri?.toString().orEmpty(),
    mediaMetadata.extras?.getInt("seconds") ?: 0)

fun Player.tracks() = List(mediaItemCount) { getMediaItemAt(it).track() }

private val Context.playback get() = getSharedPreferences("playback", Context.MODE_PRIVATE)
private fun Context.resume() = restore(playback.getString("session", null))

@UnstableApi
class ResumeReceiver : MediaButtonReceiver() {
    override fun shouldStartForegroundService(context: Context, intent: Intent) = context.resume() != null
}

@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService(), Player.Listener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var session: MediaSession
    private lateinit var player: ExoPlayer
    private val library get() = (application as MusicApp).library
    private val current = MutableStateFlow<String?>(null)
    private var segments = emptyList<Segment>()
    private var queue = emptyList<Track>()
    private var history: PlaybackHistory? = null

    override fun onCreate() {
        super.onCreate()
        val source = DefaultMediaSourceFactory((application as MusicApp).audioSource)
        player = ExoPlayer.Builder(this).setMediaSourceFactory(source)
            .setLoadControl(provideLoadControl())
            .setAudioAttributes(provideAudioAttributes(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        player.addListener(this)
        resume()?.let { saved ->
            player.setMediaItems(saved.queue.map { it.item() }, saved.index, saved.position)
        }
        val launch = PendingIntent.getActivity(this, 0,
            packageManager.getLaunchIntentForPackage(packageName), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(launch)
            .setCallback(Callback()).build()
        val store = (application as MusicApp).youtubeSession
        scope.launch {
            combine(store.revision, library.state.map { it.sendYouTubeHistory }.distinctUntilChanged(), ::Pair)
                .collectLatest { (revision, enabled) ->
                    if (!enabled) return@collectLatest
                    val cookie = withContext(Dispatchers.IO) { runCatching { store.read() }.getOrNull() }
                        ?.takeIf(::hasYouTubeLogin) ?: return@collectLatest
                    coroutineScope {
                        history = PlaybackHistory(this, YouTubeData(), cookie, onExpired = {
                            library.clearYouTubeHistoryConsent()
                            runCatching { store.expire(revision) }
                        }) {
                            revision == store.revision.value && library.state.value.sendYouTubeHistory
                        }
                        try {
                            sampleHistory()
                            awaitCancellation()
                        } finally {
                            history = null
                        }
                    }
                }
        }
        scope.launch {
            combine(current, library.state) { id, shelf -> id.takeIf { shelf.sponsorBlock } }
                .distinctUntilChanged().collectLatest { id ->
                    segments = emptyList()
                    if (id != null) {
                        segments = try {
                            YouTube.getSkipSegments(id)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                }
        }
        scope.launch {
            var tick = 0
            while (isActive) {
                delay(250)
                if (player.isPlaying) {
                    segments.skipTo(player.currentPosition)?.let { player.seekTo(it) }
                    tick++
                    if (tick % 4 == 0) sampleHistory()
                    if (tick % 8 == 0) save()
                }
            }
        }
    }

    private inner class Callback : MediaSession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val result = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            if (controller.uid != applicationInfo.uid) {
                val commands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                    .remove(Player.COMMAND_SET_MEDIA_ITEM).remove(Player.COMMAND_CHANGE_MEDIA_ITEMS)
                if (!controller.isTrusted) commands.remove(Player.COMMAND_GET_TIMELINE)
                result.setAvailablePlayerCommands(commands.build())
            }
            return result.build()
        }

        override fun onPlaybackResumption(mediaSession: MediaSession, controller: MediaSession.ControllerInfo) =
            resume()?.let {
                Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(
                    it.queue.map(Track::item), it.index, it.position))
            } ?: Futures.immediateFailedFuture(IllegalStateException("Empty library"))
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    private fun sampleHistory() {
        val reporter = history ?: return
        if (!player.isPlaying) return
        val item = player.currentMediaItem ?: return
        reporter.playing(item.mediaId, item.mediaMetadata.extras?.getString(HISTORY_PLAYLIST), player.currentPosition)
    }

    override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
        when (reason) {
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION -> history?.finish(old.positionMs.takeIf { it > 0 })
            else -> history?.gap(old.positionMs)
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.contains(Player.EVENT_TIMELINE_CHANGED)) queue = player.tracks()
        if (events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
            history?.finish()
            if (current.value != player.currentMediaItem?.mediaId) segments = emptyList()
            current.value = player.currentMediaItem?.mediaId
        }
        if (player.playbackState == Player.STATE_ENDED) {
            history?.finish(player.duration.takeIf { it > 0 })
        } else if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_POSITION_DISCONTINUITY)) {
            if (player.isPlaying) sampleHistory() else history?.gap(player.currentPosition)
        }
        if (player.isPlaying && events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) {
            player.currentMediaItem?.track()?.let(library::record)
        }
        if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_PLAYBACK_STATE_CHANGED)) save()
    }

    private fun save() {
        if (queue.isEmpty()) return
        val position = if (player.playbackState == Player.STATE_ENDED) 0 else player.currentPosition
        val snapshot = Resume(queue, player.currentMediaItemIndex, position)
        playback.edit().putString("session", snapshot.encode()).apply()
    }

    override fun onDestroy() {
        scope.cancel()
        save()
        player.removeListener(this)
        session.release()
        player.release()
        super.onDestroy()
    }
}
