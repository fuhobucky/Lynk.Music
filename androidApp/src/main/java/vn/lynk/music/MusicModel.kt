package vn.lynk.music

import android.app.Application
import android.content.ComponentName
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.maxrave.kotlinytmusicscraper.*
import kotlinx.coroutines.*

enum class Section(val label: String) {
    Explore("Khám phá"), Search("Tìm kiếm"), Library("Thư viện"), Lists("Danh sách"), Settings("Cài đặt")
}

enum class AccountFeed { Home, History, Radio }

data class Request(val query: String = "", val lists: Boolean = false, val album: Track? = null,
                   val feed: AccountFeed? = null)

internal fun Track.totalMs(playbackMs: Long) = playbackMs.takeIf { it > 0 } ?: duration * 1000L

internal fun Track.withPlaybackDuration(ms: Long) =
    if (duration == 0 && ms >= 1000) copy(duration = (ms / 1000).toInt()) else this

data class Results(
    val request: Request,
    val songs: List<Track> = emptyList(),
    val next: String? = null,
    val busy: Boolean = true,
    val error: Boolean = false,
    val visitorData: String? = null,
)

class MusicModel(app: Application) : AndroidViewModel(app) {
    private val musicApp = app as MusicApp
    val account = AccountLibrary(viewModelScope)
    val library = musicApp.library
    val googleAccess = GoogleAccess(account, musicApp.youtubeSession,
        resetHistoryConsent = library::clearYouTubeHistoryConsent)
    private val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
    private val future = MediaController.Builder(app, token).buildAsync()
    var controller by mutableStateOf<MediaController?>(null)
        private set
    var section by mutableStateOf(Section.Explore)
        private set
    var search by mutableStateOf("")
    var listName by mutableStateOf<String?>(null)
    var recent by mutableStateOf(false)
    var home by mutableStateOf(Results(Request("Nhạc Việt")))
        private set
    var found by mutableStateOf(Results(Request(), busy = false))
        private set
    var album by mutableStateOf<Results?>(null)
        private set
    var queue by mutableStateOf<List<Track>>(emptyList())
        private set
    var index by mutableIntStateOf(0)
        private set
    var durationMs by mutableLongStateOf(0L)
        private set
    var playing by mutableStateOf(false)
        private set
    var waiting by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var shuffle by mutableStateOf(false)
        private set
    var repeat by mutableIntStateOf(0)
        private set

    private val jobs = mutableMapOf<String, Job>()
    private var pendingAutoPlay: Pair<Track, List<Track>>? = null
    private var autoPlayGeneration = 0

    private fun cancelPendingAutoPlay() {
        autoPlayGeneration++
        pendingAutoPlay = null
    }
    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) =
            refresh(player, events.contains(Player.EVENT_TIMELINE_CHANGED))
    }

    init {
        viewModelScope.launch {
            val store = musicApp.youtubeSession
            store.revision.collect { revision ->
                if (revision == store.expiredRevision) googleAccess.onStoredSessionExpired()
            }
        }
        future.addListener({
            if (!future.isCancelled) {
                controller = runCatching { future.get() }.getOrNull()?.also {
                    it.addListener(listener)
                    refresh(it)
                    val pending = pendingAutoPlay
                    if (pending != null) {
                        pendingAutoPlay = null
                        open(pending.first, pending.second)
                    }
                }
            }
        }, app.mainExecutor)
        load(home.request)
    }

    private fun refresh(player: Player, reload: Boolean = true) {
        if (reload) queue = player.tracks()
        index = player.currentMediaItemIndex
        durationMs = player.duration.coerceAtLeast(0L)
        queue.getOrNull(index)?.let { track ->
            val timed = track.withPlaybackDuration(durationMs)
            if (timed != track) queue = queue.toMutableList().apply { set(index, timed) }
        }
        failed = player.playerError != null
        waiting = player.playWhenReady && player.playbackState == Player.STATE_BUFFERING
        playing = player.isPlaying || waiting
        shuffle = player.shuffleModeEnabled
        repeat = player.repeatMode
    }

    override fun onCleared() {
        controller?.removeListener(listener)
        MediaController.releaseFuture(future)
    }

    fun select(next: Section) {
        cancelPendingAutoPlay()
        account.closeLists()
        account.closeFeed()
        section = next
        jobs.remove("album")?.cancel()
        album = null
        listName = null
    }

    fun back() {
        when {
            account.lists?.request?.album != null -> account.browse()
            account.lists != null -> account.closeLists()
            account.feed?.request?.feed == AccountFeed.Radio -> {
                account.closeFeed()
                if (section == Section.Explore) showAccountHome()
            }
            album != null -> { jobs.remove("album")?.cancel(); album = null }
            listName != null -> listName = null
            else -> select(Section.Explore)
        }
    }

    fun showAccountHome() = account.loadFeed(Request(feed = AccountFeed.Home))

    fun showHistory() = account.loadFeed(Request(feed = AccountFeed.History))

    fun showRadio(song: Track) {
        val mix = if (song.id.startsWith("RD")) song else Track(
            "RDAMVM${song.id}", "Radio · ${song.title}", collection = true, radioSeed = song.id,
        )
        account.loadFeed(Request(album = mix, feed = AccountFeed.Radio))
    }


    fun load(request: Request, more: Results? = null) {
        if (more == null) cancelPendingAutoPlay()
        if (request.feed != null) {
            account.loadFeed(request, more)
            return
        }
        if (request.album == null && more == null) account.closeFeed()
        val key = when {
            request.album != null -> "album"
            section == Section.Search -> "search"
            else -> "home"
        }
        val current = when (key) {
            "album" -> album
            "home" -> home
            else -> found
        }
        if (more != null && (more !== current || more.busy || more.next == null)) return
        fun show(value: Results) {
            when (key) {
                "album" -> album = value
                "home" -> home = value
                else -> found = value
            }
        }
        jobs.remove(key)?.cancel()
        val old = more ?: Results(request)
        show(old.copy(busy = true, error = false))
        jobs[key] = viewModelScope.launch {
            try {
                val page = YouTube.catalog(request.query, request.lists, request.album?.id, old.next, old.visitorData)
                val rows = if (request.album != null) page.tracks.filterNot { it.collection } else page.tracks
                val all = old.songs + rows
                show(Results(request, if (request.album == null) all.distinctBy { it.id } else all,
                    page.next?.takeIf { it != old.next }, busy = false, visitorData = page.visitorData ?: old.visitorData))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                show(old.copy(busy = false, error = true))
            }
        }
    }

    /** Tìm kiếm theo lệnh giọng nói / intent và phát luôn bài đầu tiên tìm được trong danh sách. */
    fun searchAndPlayFirst(rawQuery: String) {
        val query = rawQuery.trim()
        if (query.isEmpty()) return
        select(Section.Search)
        search = query
        val generation = ++autoPlayGeneration
        val request = Request(query)
        jobs.remove("search")?.cancel()
        found = Results(request, busy = true, error = false)
        jobs["search"] = viewModelScope.launch {
            try {
                val page = YouTube.catalog(query, false)
                val rows = page.tracks.distinctBy { it.id }
                found = Results(request, rows, page.next, busy = false, visitorData = page.visitorData)
                val directSongs = rows.filterNot { it.collection }
                val playable = if (directSongs.isNotEmpty()) {
                    directSongs
                } else {
                    val firstCollection = rows.firstOrNull { it.collection && it.id.isNotBlank() }
                    if (firstCollection != null) {
                        YouTube.catalog("", false, firstCollection.id).tracks.filterNot { it.collection }.distinctBy { it.id }
                    } else {
                        emptyList()
                    }
                }
                if (generation != autoPlayGeneration) return@launch
                val firstSong = playable.firstOrNull() ?: return@launch
                if (controller != null) {
                    open(firstSong, playable)
                } else {
                    pendingAutoPlay = firstSong to playable
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                found = Results(request, busy = false, error = true)
            }
        }
    }

    fun open(track: Track, rows: List<Track>, index: Int = rows.indexOf(track)) {
        cancelPendingAutoPlay()
        if (track.collection) {
            if (account.connected && track.id.startsWith("RD")) showRadio(track) else load(Request(album = track))
            return
        }
        val songs = rows.filterNot { it.collection }
        val playlist = (account.lists ?: account.feed?.takeIf { it.request.feed == AccountFeed.Radio })
            ?.takeIf { it.songs === rows }?.request?.album?.id?.removePrefix("VL")
        controller?.apply {
            setMediaItems(songs.map { it.item(playlist) }, rows.take(index.coerceAtLeast(0)).count { !it.collection }, 0)
            prepare()
            play()
        }
    }

    fun toggle() {
        cancelPendingAutoPlay()
        val player = controller ?: return
        if (playing) player.pause() else {
            if (player.playbackState == Player.STATE_ENDED) player.seekToDefaultPosition()
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
            player.play()
        }
    }

    fun goTo(i: Int) {
        cancelPendingAutoPlay()
        controller?.apply {
            seekToDefaultPosition(i)
            if (playbackState == Player.STATE_IDLE) prepare()
            play()
        }
    }
}
