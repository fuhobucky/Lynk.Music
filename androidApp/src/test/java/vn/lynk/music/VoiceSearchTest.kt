package vn.lynk.music

import com.maxrave.kotlinytmusicscraper.Track
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSearchTest {
    @Test fun recognizesSupportedVoiceSearchActions() {
        assertTrue(isVoiceSearchAction("android.media.action.MEDIA_PLAY_FROM_SEARCH"))
        assertTrue(isVoiceSearchAction("android.intent.action.MEDIA_SEARCH"))
        assertTrue(isVoiceSearchAction("android.intent.action.SEARCH"))
        assertFalse(isVoiceSearchAction("android.intent.action.MAIN"))
        assertFalse(isVoiceSearchAction(null))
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
}
