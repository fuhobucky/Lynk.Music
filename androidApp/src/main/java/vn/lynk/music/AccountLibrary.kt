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
                    disconnect()
                    message = "Phiên YouTube đã hết hạn. Kết nối lại trong Cài đặt."
                    clearSession?.invoke()
                    staticToken?.let(expired)
                } else onError()
            }
        }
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
}
