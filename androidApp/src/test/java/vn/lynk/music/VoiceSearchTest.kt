package vn.lynk.music

import android.content.Intent
import com.maxrave.kotlinytmusicscraper.Track
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSearchTest {
    @Test fun recognizesSupportedVoiceSearchActionsAndIgnoresHistoryRelaunch() {
        assertTrue(isVoiceSearchAction("android.media.action.MEDIA_PLAY_FROM_SEARCH"))
        assertTrue(isVoiceSearchAction("android.intent.action.MEDIA_SEARCH"))
        assertTrue(isVoiceSearchAction("android.intent.action.SEARCH"))
        assertFalse(isVoiceSearchAction("android.intent.action.MAIN"))
        assertFalse(isVoiceSearchAction(null))

        assertTrue(shouldHandleVoiceSearchIntent("android.media.action.MEDIA_PLAY_FROM_SEARCH", 0))
        assertTrue(shouldHandleVoiceSearchIntent("android.media.action.MEDIA_PLAY_FROM_SEARCH", Intent.FLAG_ACTIVITY_NEW_TASK))
        assertFalse(
            shouldHandleVoiceSearchIntent(
                "android.media.action.MEDIA_PLAY_FROM_SEARCH",
                Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY,
            ),
        )
    }

    @Test fun extractsSearchQueryWithFallbackPriority() {
        assertEquals("Sơn Tùng", extractSearchQuery("  Sơn Tùng  ", "Lạc Trôi", "MTP", "Album"))
        assertEquals("Lạc Trôi Sơn Tùng", extractSearchQuery(" ", "Lạc Trôi", "Sơn Tùng", null))
        assertEquals("Lạc Trôi", extractSearchQuery(null, "Lạc Trôi", null, null))
        assertEquals("Sơn Tùng", extractSearchQuery(null, null, "Sơn Tùng", null))
        assertEquals("m-tp M-TP", extractSearchQuery(null, null, null, "m-tp M-TP"))
        assertNull(extractSearchQuery(" ", "", null, "   "))
    }

    @Test fun resolvesDirectPlayableSongsFirstAndExpandsCollectionIfOnlyCollectionsReturned() = runBlocking {
        val song1 = Track("id1", "Lạc Trôi")
        val song2 = Track("id2", "Nơi Này Có Anh")
        val album = Track("VL123", "Tuyển tập", collection = true)

        val direct = resolvePlayableSearchSongs("Sơn Tùng") { _, _ ->
            listOf(album, song1, song2, song1)
        }
        assertEquals(listOf(song1, song2), direct)

        val expanded = resolvePlayableSearchSongs("Tuyển tập") { q, browseId ->
            if (browseId == null) {
                assertEquals("Tuyển tập", q)
                listOf(album)
            } else {
                assertEquals("VL123", browseId)
                listOf(song2, song1)
            }
        }
        assertEquals(listOf(song2, song1), expanded)

        assertTrue(resolvePlayableSearchSongs("   ") { _, _ -> error("Should not fetch blank query") }.isEmpty())
    }

    @Test fun searchCacheRespectsTtlAndCachesEmptyResultsBriefly() {
        var now = 1_000L
        val cache = VoiceSearchCache(
            maxSearches = 2,
            resultsTtlMs = 60_000L,
            emptyResultsTtlMs = 10_000L,
            nowMs = { now },
        )
        val s1 = Track("id1", "Lạc Trôi")
        val s2 = Track("id2", "Nơi Này Có Anh")

        cache.put("Sơn Tùng", listOf(s1, s2))
        assertEquals(listOf(s1, s2), cache.get("sơn tùng"))
        assertEquals(listOf(s1, s2) to 1, cache.resolveTrackQueue("id2"))

        // Kết quả rỗng vẫn được cache ngắn hạn để onSearch -> onGetSearchResult không gọi mạng lần 2.
        cache.put("khong co bai", emptyList())
        assertEquals(emptyList<Track>(), cache.get("khong co bai"))
        now += 10_000L
        assertNull(cache.get("khong co bai"))
        assertEquals(listOf(s1, s2), cache.get("sơn tùng"))

        // Hết TTL kết quả chính thì miss cache (nhưng track đã biết vẫn resolve đơn lẻ được).
        now += 50_000L
        assertNull(cache.get("sơn tùng"))
        assertEquals(listOf(s2) to 0, cache.resolveTrackQueue("id2"))
    }
}
