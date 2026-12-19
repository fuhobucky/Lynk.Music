package vn.lynk.music

import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import android.provider.MediaStore
import com.maxrave.kotlinytmusicscraper.Track
import java.util.Locale

private val VOICE_SEARCH_ACTIONS = setOf(
    MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH,
    MediaStore.INTENT_ACTION_MEDIA_SEARCH,
    Intent.ACTION_SEARCH,
)

internal fun isVoiceSearchAction(action: String?): Boolean = action in VOICE_SEARCH_ACTIONS

internal fun shouldHandleVoiceSearchIntent(action: String?, flags: Int): Boolean =
    isVoiceSearchAction(action) && (flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0

internal fun extractVoiceSearchQuery(intent: Intent?): String? {
    intent ?: return null
    if (!shouldHandleVoiceSearchIntent(intent.action, intent.flags)) return null
    return extractSearchQuery(
        directQuery = intent.getStringExtra(SearchManager.QUERY),
        title = intent.getStringExtra(MediaStore.EXTRA_MEDIA_TITLE),
        artist = intent.getStringExtra(MediaStore.EXTRA_MEDIA_ARTIST),
        album = intent.getStringExtra(MediaStore.EXTRA_MEDIA_ALBUM),
    )
}

internal fun extractSearchQuery(query: String?, extras: Bundle?): String? = extractSearchQuery(
    directQuery = query?.takeIf { it.isNotBlank() } ?: extras?.getString(SearchManager.QUERY),
    title = extras?.getString(MediaStore.EXTRA_MEDIA_TITLE),
    artist = extras?.getString(MediaStore.EXTRA_MEDIA_ARTIST),
    album = extras?.getString(MediaStore.EXTRA_MEDIA_ALBUM),
)

internal fun extractSearchQuery(
    directQuery: String?,
    title: String?,
    artist: String?,
    album: String?,
): String? {
    val cleanQuery = directQuery?.trim().orEmpty()
    if (cleanQuery.isNotEmpty()) return cleanQuery
    val cleanTitle = title?.trim().orEmpty()
    val cleanArtist = artist?.trim().orEmpty()
    if (cleanTitle.isNotEmpty() && cleanArtist.isNotEmpty()) return "$cleanTitle $cleanArtist"
    if (cleanTitle.isNotEmpty()) return cleanTitle
    if (cleanArtist.isNotEmpty()) return cleanArtist
    return album?.trim()?.takeIf { it.isNotEmpty() }
}

/**
 * Lấy danh sách bài phát được từ kết quả tìm kiếm (bỏ qua thẻ album/playlist nếu đã có bài hát;
 * nếu toàn bộ là bộ sưu tập thì mở bộ sưu tập đầu tiên để lấy bài đầu phát ngay).
 */
internal suspend fun resolvePlayableSearchSongs(
    query: String,
    fetch: suspend (query: String, browseId: String?) -> List<Track>,
): List<Track> {
    val clean = query.trim()
    if (clean.isEmpty()) return emptyList()
    val rows = fetch(clean, null)
    val directSongs = rows.filterNot { it.collection }.distinctBy { it.id }
    if (directSongs.isNotEmpty()) return directSongs
    val firstCollection = rows.firstOrNull { it.collection && it.id.isNotBlank() } ?: return emptyList()
    return fetch("", firstCollection.id).filterNot { it.collection }.distinctBy { it.id }
}

/**
 * Bộ nhớ đệm ngắn hạn cho kết quả tìm kiếm `MediaLibraryService`:
 * - Lưu cả kết quả rỗng trong thời gian ngắn để `onSearch` → `onGetSearchResult` không gọi mạng 2 lần.
 * - Hết hạn theo TTL để các lần tìm sau không trả kết quả cũ mãi.
 * - Lưu ánh xạ `mediaId → Track` phục vụ `playFromMediaId` an toàn (không nhận URI lạ từ ngoài).
 */
internal class VoiceSearchCache(
    private val maxSearches: Int = 16,
    private val maxTracks: Int = 200,
    private val resultsTtlMs: Long = 5 * 60_000L,
    private val emptyResultsTtlMs: Long = 30_000L,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private data class Entry(val tracks: List<Track>, val expiresAtMs: Long)

    private val lock = Any()
    private val searchResults = LinkedHashMap<String, Entry>(maxSearches, 0.75f, true)
    private val searchedTracks = LinkedHashMap<String, Track>(maxTracks, 0.75f, true)

    fun put(query: String, songs: List<Track>) {
        val key = query.trim().lowercase(Locale.ROOT)
        val ttl = if (songs.isEmpty()) emptyResultsTtlMs else resultsTtlMs
        val expiresAt = nowMs() + ttl
        synchronized(lock) {
            if (key.isNotEmpty()) {
                searchResults[key] = Entry(songs, expiresAt)
                while (searchResults.size > maxSearches) {
                    val oldest = searchResults.keys.firstOrNull() ?: break
                    searchResults.remove(oldest)
                }
            }
            for (track in songs) {
                searchedTracks[track.id] = track
                while (searchedTracks.size > maxTracks) {
                    val oldest = searchedTracks.keys.firstOrNull() ?: break
                    searchedTracks.remove(oldest)
                }
            }
        }
    }

    fun get(query: String): List<Track>? {
        val key = query.trim().lowercase(Locale.ROOT)
        if (key.isEmpty()) return null
        val now = nowMs()
        synchronized(lock) {
            val entry = searchResults[key] ?: return null
            if (now >= entry.expiresAtMs) {
                searchResults.remove(key)
                return null
            }
            return entry.tracks
        }
    }

    fun resolveTrackQueue(mediaId: String): Pair<List<Track>, Int>? = synchronized(lock) {
        val now = nowMs()
        val expired = mutableListOf<String>()
        var found: Pair<List<Track>, Int>? = null
        for ((key, entry) in searchResults.entries.toList().asReversed()) {
            if (now >= entry.expiresAtMs) {
                expired += key
                continue
            }
            val idx = entry.tracks.indexOfFirst { it.id == mediaId }
            if (idx >= 0) {
                found = entry.tracks to idx
                break
            }
        }
        expired.forEach(searchResults::remove)
        found ?: searchedTracks[mediaId]?.let { listOf(it) to 0 }
    }
}
