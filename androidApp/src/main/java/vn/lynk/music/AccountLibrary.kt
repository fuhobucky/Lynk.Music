package vn.lynk.music

import androidx.compose.runtime.*
import com.maxrave.kotlinytmusicscraper.Track
import kotlinx.coroutines.*

class AccountLibrary(
    private val scope: CoroutineScope,
    private val api: YouTubeData = YouTubeData(),
    private val expired: (String) -> Unit = {},
) {
    private var token: String? = null
    private var authorize: (suspend (String?) -> String)? = null
    private var onSessionExpired: (() -> Unit)? = null
    private var session: Job? = null
    private var browsing: Job? = null
    private var feeding: Job? = null
    private var selecting: Job? = null
    var connected by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var loadFailed by mutableStateOf(false)
        private set
    var likes by mutableStateOf<List<Track>>(emptyList())
        private set
    var pending by mutableStateOf<Set<String>>(emptySet())
        private set
    var message by mutableStateOf<String?>(null)
    var lists by mutableStateOf<Results?>(null)
        private set
    var feed by mutableStateOf<Results?>(null)
        private set
    var destinations by mutableStateOf<Results?>(null)
        private set
    var editing by mutableStateOf(false)
        private set

    fun connect(accessToken: String) {
        require(accessToken.isNotBlank())
        disconnect()
        token = accessToken
        beginSession()
    }

    internal fun connectSession(authorize: suspend (String?) -> String, onExpired: () -> Unit) {
        disconnect()
        this.authorize = authorize
        onSessionExpired = onExpired
        beginSession()
    }

    private fun beginSession() {
        session = SupervisorJob(scope.coroutineContext.job)
        connected = true
        refresh()
    }

    fun disconnect(): String? {
        val previous = token
        token = null
        authorize = null
        onSessionExpired = null
        session?.cancel()
        session = null
        closeLists()
        closeFeed()
        closeDestinations()
        editing = false
        connected = false
        likes = emptyList()
        pending = emptySet()
        message = null
        loading = false
        loadFailed = false
        return previous
    }

    private fun request(onError: () -> Unit, block: suspend (String) -> Unit): Job? {
        val renew = authorize
        val staticToken = token
        val clearSession = onSessionExpired
        return scope.launch(session ?: return null) {
            try {
                val access = renew?.invoke(null) ?: staticToken ?: return@launch
                try {
                    block(access)
                } catch (e: AuthorizationExpired) {
                    if (renew == null) throw e
                    block(renew(access))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                if (e is AuthorizationExpired) {
                    sessionExpired()
                    clearSession?.invoke()
                    staticToken?.let(expired)
                } else onError()
            }
        }
    }

    internal fun sessionExpired() {
        disconnect()
        message = "Phiên YouTube đã hết hạn. Kết nối lại trong Cài đặt."
    }

    fun refresh() {
        if (!connected || loading || pending.isNotEmpty()) return
        loading = true
        loadFailed = false
        request({ loadFailed = true; loading = false }) {
            likes = api.likes(it)
            loading = false
        }
    }

    fun toggle(song: Track) {
        if (!connected || loading || loadFailed || song.id in pending) return
        val add = likes.none { it.id == song.id }
        pending = pending + song.id
        request({
            pending = pending - song.id
            message = "Không cập nhật được lượt thích YouTube. Vui lòng thử lại."
        }) {
            api.rate(it, song.id, add)
            likes = if (add) listOf(song) + likes else likes.filterNot { row -> row.id == song.id }
            pending = pending - song.id
        }
    }

    fun browse(playlist: Track? = null) {
        if (!connected) return
        closeLists()
        val initial = Results(Request(lists = true, album = playlist))
        lists = initial
        browsing = request({ lists = initial.copy(busy = false, error = true) }) {
            val rows = if (playlist == null) api.playlists(it) else api.items(it, playlist.id)
            lists = initial.copy(busy = false, songs = rows)
        }
    }

    fun closeLists() {
        browsing?.cancel()
        browsing = null
        lists = null
    }

    fun loadFeed(request: Request, more: Results? = null) {
        if (!connected || request.feed == null || (more != null && (more !== feed || more.busy))) return
        feeding?.cancel()
        val old = more ?: Results(request)
        feed = old.copy(busy = true, error = false)
        feeding = request({ feed = old.copy(busy = false, error = true) }) {
            val page = when (request.feed) {
                AccountFeed.Home -> api.home(it, old.next)
                AccountFeed.History -> api.history(it, old.next)
                AccountFeed.Radio -> requireNotNull(request.album).let { seed ->
                    api.radio(it, seed.id, seed.radioSeed, old.next)
                }
            }
            val songs = if (request.feed == AccountFeed.Home) page.tracks else page.tracks.filterNot { row -> row.collection }
            feed = Results(request, (old.songs + songs).distinctBy { row -> row.id },
                page.next?.takeIf { next -> next != old.next }, busy = false)
        }
    }

    fun closeFeed() {
        feeding?.cancel()
        feeding = null
        feed = null
    }

    fun chooseDestination() {
        if (!connected || destinations != null) return
        val initial = Results(Request(lists = true))
        destinations = initial
        selecting = request({ destinations = initial.copy(busy = false, error = true) }) {
            destinations = initial.copy(busy = false, songs = api.playlists(it))
        }
    }

    fun closeDestinations() {
        selecting?.cancel()
        selecting = null
        destinations = null
    }

    fun createPlaylist(name: String, song: Track? = null) = mutatePlaylist(null) { api.create(it, name, song) }

    fun addToPlaylist(playlist: Track, song: Track) = mutatePlaylist(playlist) { api.add(it, playlist, song) }

    fun removeFromPlaylist(playlist: Track, song: Track) = mutatePlaylist(playlist) { api.remove(it, playlist, song) }

    fun renamePlaylist(playlist: Track, name: String) =
        mutatePlaylist(playlist, playlist.copy(title = name)) { api.rename(it, playlist, name) }

    private fun mutatePlaylist(playlist: Track?, updated: Track? = playlist, action: suspend (String) -> Unit) {
        if (!connected || editing) return
        editing = true
        request({
            editing = false
            message = "Không sửa được danh sách YouTube. Kiểm tra quyền chỉnh sửa và thử lại."
        }) {
            action(it)
            editing = false
            message = "Đã cập nhật danh sách YouTube."
            lists?.let { current ->
                val album = current.request.album
                if (album == null || album.id == playlist?.id) browse(if (album == null) null else updated)
            }
        }
    }
}
