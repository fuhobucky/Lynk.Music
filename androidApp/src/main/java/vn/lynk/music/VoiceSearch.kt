package vn.lynk.music

import android.app.SearchManager
import android.content.Intent
import android.os.Bundle
import android.provider.MediaStore
import com.maxrave.kotlinytmusicscraper.Track

private val VOICE_SEARCH_ACTIONS = setOf(
    MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH,
    MediaStore.INTENT_ACTION_MEDIA_SEARCH,
    Intent.ACTION_SEARCH,
)

internal fun isVoiceSearchAction(action: String?): Boolean = action in VOICE_SEARCH_ACTIONS

internal fun extractVoiceSearchQuery(intent: Intent?): String? {
    intent ?: return null
    if (!isVoiceSearchAction(intent.action)) return null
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
