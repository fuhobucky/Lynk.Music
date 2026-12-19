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
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaButtonReceiver
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.maxrave.kotlinytmusicscraper.*
import com.maxrave.media3.di.provideAudioAttributes
import com.maxrave.media3.di.provideLoadControl
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

private const val HISTORY_PLAYLIST = "history_playlist"
private const val LIBRARY_ROOT_ID = "lynk_music_root"
private const val MAX_CACHED_SEARCHES = 16
private const val MAX_CACHED_TRACKS = 200

fun Track.item(): MediaItem = item(null)

internal fun Track.item(playlist: String?): MediaItem = MediaItem.Builder()
    .setMediaId(id)
    .setUri("lynkmusic://audio/$id")
    .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist)
        .setArtworkUri(image.takeIf { it.isNotBlank() }?.let(Uri::parse))
        .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
        .setIsBrowsable(false)
        .setIsPlayable(true)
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
class PlaybackService : MediaLibraryService(), Player.Listener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var session: MediaLibrarySession
    private lateinit var player: ExoPlayer
    private val library get() = (application as MusicApp).library
    private val current = MutableStateFlow<String?>(null)
    private var segments = emptyList<Segment>()
    private var queue = emptyList<Track>()
    private var history: PlaybackHistory? = null
    private val searchLock = Any()
    private val searchResults = LinkedHashMap<String, List<Track>>(MAX_CACHED_SEARCHES, 0.75f, true)
    private val searchedTracks = LinkedHashMap<String, Track>(MAX_CACHED_TRACKS, 0.75f, true)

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
        session = MediaLibrarySession.Builder(this, player, Callback()).setSessionActivity(launch).build()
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

    private fun cacheSearch(query: String, songs: List<Track>) {
        val key = query.trim().lowercase(Locale.ROOT)
        synchronized(searchLock) {
            if (key.isNotEmpty()) {
                searchResults[key] = songs
                while (searchResults.size > MAX_CACHED_SEARCHES) {
                    val oldest = searchResults.keys.firstOrNull() ?: break
                    searchResults.remove(oldest)
                }
            }
            for (track in songs) {
                searchedTracks[track.id] = track
                while (searchedTracks.size > MAX_CACHED_TRACKS) {
                    val oldest = searchedTracks.keys.firstOrNull() ?: break
                    searchedTracks.remove(oldest)
                }
            }
        }
    }

    private fun cachedSearch(query: String): List<Track>? = synchronized(searchLock) {
        searchResults[query.trim().lowercase(Locale.ROOT)]
    }

    private fun resolveKnownTrackQueue(mediaId: String): Pair<List<Track>, Int>? {
        synchronized(searchLock) {
            for (list in searchResults.values.toList().asReversed()) {
                val idx = list.indexOfFirst { it.id == mediaId }
                if (idx >= 0) return list to idx
            }
            searchedTracks[mediaId]?.let { return listOf(it) to 0 }
        }
        val currentIdx = queue.indexOfFirst { it.id == mediaId }
        if (currentIdx >= 0) return queue to currentIdx
        val saved = resume()?.queue.orEmpty()
        val savedIdx = saved.indexOfFirst { it.id == mediaId }
        if (savedIdx >= 0) return saved to savedIdx
        val shelf = library.state.value
        val libTrack = (shelf.recent + shelf.likes).firstOrNull { it.id == mediaId }
        return libTrack?.let { listOf(it) to 0 }
    }

    private suspend fun searchSongs(query: String): List<Track> = withContext(Dispatchers.IO) {
        resolvePlayableSearchSongs(query) { q, browseId ->
            YouTube.catalog(q, false, browseId).tracks
        }
    }.also { if (it.isNotEmpty()) cacheSearch(query, it) }

    private inner class Callback : MediaLibrarySession.Callback {
        private val rootItem = MediaItem.Builder()
            .setMediaId(LIBRARY_ROOT_ID)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("Lynk Music")
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .build(),
            )
            .build()

        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val result = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS)
            if (controller.uid != applicationInfo.uid) {
                // Giữ COMMAND_SET_MEDIA_ITEM / CHANGE_MEDIA_ITEMS để nhận playFromSearch & playFromMediaId,
                // còn onSetMediaItems / onAddMediaItems tự chặn URI lạ từ tiến trình ngoài.
                val commands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS.buildUpon()
                if (!controller.isTrusted) commands.remove(Player.COMMAND_GET_TIMELINE)
                result.setAvailablePlayerCommands(commands.build())
            }
            return result.build()
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(rootItem, params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            if (parentId != LIBRARY_ROOT_ID) {
                return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.of(), params))
            }
            val tracks = queue.ifEmpty { resume()?.queue.orEmpty() }
            val sliced = slicePage(tracks, page, pageSize).map { it.item() }
            return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(sliced), params))
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            val future = SettableFuture.create<LibraryResult<Void>>()
            scope.launch {
                try {
                    val songs = searchSongs(query)
                    session.notifySearchResultChanged(browser, query, songs.size, params)
                    future.set(LibraryResult.ofVoid())
                } catch (e: CancellationException) {
                    future.cancel(false)
                    throw e
                } catch (_: Exception) {
                    session.notifySearchResultChanged(browser, query, 0, params)
                    future.set(LibraryResult.ofVoid())
                }
            }
            return future
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val cached = cachedSearch(query)
            if (cached != null) {
                val items = slicePage(cached, page, pageSize).map { it.item() }
                return Futures.immediateFuture(LibraryResult.ofItemList(ImmutableList.copyOf(items), params))
            }
            val future = SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            scope.launch {
                try {
                    val songs = searchSongs(query)
                    val items = slicePage(songs, page, pageSize).map { it.item() }
                    future.set(LibraryResult.ofItemList(ImmutableList.copyOf(items), params))
                } catch (e: CancellationException) {
                    future.cancel(false)
                    throw e
                } catch (_: Exception) {
                    future.set(LibraryResult.ofItemList(ImmutableList.of(), params))
                }
            }
            return future
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            if (controller.uid == applicationInfo.uid) {
                return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
            }
            val query = mediaItems.firstNotNullOfOrNull { item ->
                extractSearchQuery(item.requestMetadata.searchQuery, item.requestMetadata.extras)
            }
            if (query != null) {
                val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
                scope.launch {
                    try {
                        val songs = searchSongs(query)
                        if (songs.isEmpty()) {
                            future.setException(IllegalStateException("No search results for $query"))
                        } else {
                            future.set(MediaSession.MediaItemsWithStartPosition(songs.map { it.item() }, 0, 0L))
                        }
                    } catch (e: CancellationException) {
                        future.cancel(false)
                        throw e
                    } catch (e: Exception) {
                        future.setException(e)
                    }
                }
                return future
            }
            val requestedId = mediaItems.firstOrNull()?.mediaId?.takeIf { it.isNotBlank() }
            if (requestedId != null) {
                resolveKnownTrackQueue(requestedId)?.let { (tracks, index) ->
                    return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(tracks.map { it.item() }, index, 0L))
                }
            }
            // playFromSearch("") chuẩn Android Auto / Hub autoplay: tiếp tục hàng đợi đã lưu nếu có.
            val isBlankSearch = mediaItems.any { it.requestMetadata.searchQuery != null }
            if (isBlankSearch) {
                val saved = resume()
                if (saved != null && saved.queue.isNotEmpty()) {
                    return Futures.immediateFuture(
                        MediaSession.MediaItemsWithStartPosition(saved.queue.map(Track::item), saved.index, saved.position),
                    )
                }
                if (queue.isNotEmpty()) {
                    return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(queue.map(Track::item), 0, 0L))
                }
            }
            return Futures.immediateFailedFuture(UnsupportedOperationException("External media items require search or known mediaId"))
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            if (controller.uid == applicationInfo.uid) {
                return super.onAddMediaItems(mediaSession, controller, mediaItems)
            }
            val query = mediaItems.firstNotNullOfOrNull { item ->
                extractSearchQuery(item.requestMetadata.searchQuery, item.requestMetadata.extras)
            }
            if (query != null) {
                val future = SettableFuture.create<MutableList<MediaItem>>()
                scope.launch {
                    try {
                        val songs = searchSongs(query)
                        if (songs.isEmpty()) {
                            future.setException(IllegalStateException("No search results for $query"))
                        } else {
                            future.set(songs.map { it.item() }.toMutableList())
                        }
                    } catch (e: CancellationException) {
                        future.cancel(false)
                        throw e
                    } catch (e: Exception) {
                        future.setException(e)
                    }
                }
                return future
            }
            val resolved = mediaItems.mapNotNull { item ->
                val id = item.mediaId.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                resolveKnownTrackQueue(id)?.let { (tracks, idx) -> tracks[idx].item() }
            }.toMutableList()
            return if (resolved.isNotEmpty()) {
                Futures.immediateFuture(resolved)
            } else {
                Futures.immediateFailedFuture(UnsupportedOperationException("External media items require search or known mediaId"))
            }
        }

        override fun onPlaybackResumption(mediaSession: MediaSession, controller: MediaSession.ControllerInfo) =
            resume()?.let {
                Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(
                    it.queue.map(Track::item), it.index, it.position))
            } ?: Futures.immediateFailedFuture(IllegalStateException("Empty library"))
    }

    private fun slicePage(tracks: List<Track>, page: Int, pageSize: Int): List<Track> {
        if (tracks.isEmpty() || page < 0 || pageSize <= 0) return emptyList()
        val start = (page.toLong() * pageSize.toLong()).coerceAtMost(tracks.size.toLong()).toInt()
        if (start >= tracks.size) return emptyList()
        val end = (start + pageSize).coerceAtMost(tracks.size)
        return tracks.subList(start, end)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession = session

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
