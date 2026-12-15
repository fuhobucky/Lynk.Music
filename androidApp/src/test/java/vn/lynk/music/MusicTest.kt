package vn.lynk.music

import com.google.gson.JsonParser
import com.maxrave.kotlinytmusicscraper.*
import com.maxrave.media3.di.invalidateFailedStreams
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.simpmusic.lyrics.*
import org.junit.Assert.*
import org.junit.Test

class MusicTest {
    @Test fun onlyThePlayingOccurrenceIsSelectedIgnoringCollectionRows() {
        val a = Track("a1234567890", "Mưa")
        val b = Track("b1234567890", "Nắng")
        val queue = listOf(a, b, a)
        val rows = listOf(a, Track("VLabc", "Nhạc", collection = true), b, a)
        assertEquals(0, playingRow(rows, queue, 0))
        assertEquals(2, playingRow(rows, queue, 1))
        assertEquals(3, playingRow(rows, queue, 2))
        assertEquals(-1, playingRow(rows, queue, -1))
        assertEquals(-1, playingRow(listOf(b), queue, 0))
        assertEquals(-1, playingRow(rows.take(2), queue, 2))
    }

    @Test fun cdnFailuresInvalidateCachedUrlsBeforeRetry() {
        for (status in listOf(200, 206, 400, 403, 404, 410, 416, 429, 500, 503)) {
            var cached = true
            val client = OkHttpClient.Builder()
                .addInterceptor(invalidateFailedStreams { cached = false })
                .addInterceptor { chain ->
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_2)
                        .code(status).message("fake").body("".toResponseBody()).build()
                }.build()
            val request = okhttp3.Request.Builder().url("https://cdn.example.invalid/audio").build()
            client.newCall(request).execute().use { assertEquals(status, it.code) }
            assertEquals("HTTP $status", status in 200..299, cached)
        }
    }

    @Test fun lyricMatchUsesMillisecondsAcrossSecondBoundary() {
        val versions = """[{"duration":270.1,"syncedLyrics":"[00:01]Radio"},
            {"duration":271.1,"syncedLyrics":"[00:12]Live"}]"""
        assertEquals("Live", selectLyrics(versions, 270900).single().text)
        assertEquals("Radio", selectLyrics(versions, 270100).single().text)
    }

    @Test fun lateMediaDurationReplacesCatalogFallbackForLyricsAndProgress() {
        val song = Track("a1234567890", "Mưa", duration = 200)
        val versions = """[{"duration":200,"syncedLyrics":"[00:01]Radio"},
            {"duration":270,"syncedLyrics":"[00:12]Live"}]"""
        assertEquals("Radio", selectLyrics(versions, song.totalMs(-1)).single().text)
        assertEquals("Live", selectLyrics(versions, song.totalMs(270300)).single().text)
        assertEquals(270300L, song.totalMs(270300))
        assertEquals(270300L, song.copy(duration = 0).totalMs(270300))
        assertEquals(0L, song.copy(duration = 0).totalMs(0))
        val measured = song.copy(duration = 0).withPlaybackDuration(270300)
        assertEquals(270, measured.duration)
        assertEquals(270300L, measured.totalMs(270300))
        assertEquals(song, song.withPlaybackDuration(270300))
    }

    @Test fun readsSongsInOrderAndKeepsPlaylistsSeparate() {
        val songs = parseCatalog("""{"contents":[
          {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"a1234567890"},
            "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Mưa"}]}}},
              {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Hà"},{"text":" • "},{"text":"3:21"}]}}}]}},
          {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Mới"}]},"navigationEndpoint":{"browseEndpoint":{"browseId":"VLabc"}}}},
          {"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Nắng"}]},"navigationEndpoint":{"watchEndpoint":{"videoId":"b1234567890"}}}}
        ]}""")
        assertEquals(listOf("Mưa", "Mới", "Nắng"), songs.map { it.title })
        assertEquals("Hà", songs.first().artist)
        assertEquals(201, songs.first().duration)
        assertEquals(listOf(false,true,false), songs.map { it.collection })
    }

    @Test fun lyricsHandleMultipleTimestampsAndFractionalSeconds() {
        val lines = parseLrc("[ar:Test]\n[00:03.05][00:01.2]Xin chào\n[00:02.345]Hà Nội\n[00:04.0]")
        assertEquals(listOf(1200L, 2345L, 3050L), lines.map { it.ms })
        assertEquals(-1, lines.activeAt(50))
        assertEquals(1, lines.activeAt(2345))
    }

    @Test fun skipOnlyActionableSegmentsAndNotTheBoundary() {
        val segments = parseSegments("""[{"actionType":"skip","segment":[2.5,7]},
            {"actionType":"mute","segment":[10,20]},{"actionType":"skip","segment":[8,3]}]""")
        assertNull(segments.skipTo(2400))
        assertEquals(7000L, segments.skipTo(2500))
        assertNull(segments.skipTo(7000))
        assertNull(segments.skipTo(11000))
    }

    @Test fun queueRestoresTrackAndPositionWithoutSignedUrls() {
        val queue = listOf(Track("a1234567890","Mưa"), Track("b1234567890","Nắng"))
        val state = Resume(queue, 1, 4321)
        assertEquals(state, restore(state.encode()))
        assertNull(restore("bad"))
        assertNull(restore(Resume(emptyList(), 0, 0).encode()))
        assertEquals(0, restore(Resume(queue, -1, -50).encode())!!.index)
        assertEquals(0L, restore(Resume(queue, 0, -50).encode())!!.position)
    }

    @Test fun playlistUsesTrackContinuationInsteadOfRecommendations() {
        val json = """{"musicPlaylistShelfRenderer":{"continuations":[{"nextContinuationData":{"continuation":"tracks"}}]},
            "related":{"continuationCommand":{"token":"suggestions"}}}"""
        assertEquals("tracks", page(json).next)
    }

    @Test fun anonymousHomeContinuationKeepsTheVisitorFromTheResponse() {
        val first = page("""{"responseContext":{"visitorData":"visitor-first"},
            "contents":{"sectionListRenderer":{"continuations":[{"nextContinuationData":{"continuation":"page-2"}}]}}}""")
        val initial = requestBody(YouTube.catalogRequest("", false, null, null, "unrelated-visitor"))
        assertEquals("FEmusic_home", initial["browseId"].asString)
        assertFalse(initial.getAsJsonObject("context").getAsJsonObject("client").has("visitorData"))
        val request = YouTube.catalogRequest("", false, null, first.next, first.visitorData)
        assertEquals("/youtubei/v1/browse", request.url.encodedPath)
        val body = requestBody(request)
        assertEquals("page-2", body["continuation"].asString)
        assertEquals("visitor-first", body.getAsJsonObject("context").getAsJsonObject("client")["visitorData"].asString)
        assertFalse(body.has("browseId"))

        val second = page("""{"continuationContents":{"sectionListContinuation":{
            "contents":[{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Bản phối"}]},
            "navigationEndpoint":{"browseEndpoint":{"browseId":"VLRDmix"}}}}],
            "continuations":[{"nextContinuationData":{"continuation":"page-3"}}]}}}""")
        assertEquals("VLRDmix", second.tracks.single().id)
        assertEquals("page-3", second.next)
    }

    @Test fun genreAndSearchContinuationsUseTheSearchEndpoint() {
        val page = page("""{"continuationContents":{"musicShelfContinuation":{
            "continuations":[{"nextContinuationData":{"continuation":"songs-next"}}]}}}""")
        for (query in listOf("Nhạc Việt", "Bolero", "Acoustic", "Nhạc trẻ", "Sơn Tùng")) {
            for (playlists in listOf(false, true)) {
                val initial = YouTube.catalogRequest(query, playlists, null, null, null)
                assertEquals(query, requestBody(initial)["query"].asString)
                val next = YouTube.catalogRequest(query, playlists, null, page.next, page.visitorData)
                assertEquals("/youtubei/v1/search", next.url.encodedPath)
                assertEquals("songs-next", requestBody(next)["continuation"].asString)
                assertFalse(requestBody(next).has("query"))
            }
        }
    }

    private fun requestBody(request: okhttp3.Request) =
        JsonParser.parseString(Buffer().also { request.body!!.writeTo(it) }.readUtf8()).asJsonObject

    @Test fun skipsUnavailablePlaylistRows() {
        val json = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"a1234567890"},
             "title":{"runs":[{"text":"Unavailable"}]},"musicItemRendererDisplayPolicy":"MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT"}}"""
        assertTrue(parseCatalog(json).isEmpty())
        val filtered = page("""[$json,{"continuationCommand":{"token":"more"}}]""", playlist = true)
        assertTrue(filtered.tracks.isEmpty())
        assertEquals("more", filtered.next)
    }

    @Test fun preservesRepeatedTracksInPlaylistOrder() {
        val row = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"a1234567890"},
             "title":{"runs":[{"text":"Mưa"}]}}}"""
        assertEquals(2, page("[$row,$row]", playlist = true).tracks.size)
        assertEquals(1, parseCatalog("[$row,$row]").size)
    }
}
