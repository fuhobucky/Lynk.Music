package org.simpmusic.lyrics

import com.google.gson.JsonParser
import com.maxrave.kotlinytmusicscraper.Track
import com.maxrave.kotlinytmusicscraper.fetch
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import kotlin.math.abs

data class Line(val ms: Long, val text: String)
private val timestamp = Regex("""\[(\d+):(\d{2})(?:[.:](\d+))?]""")

fun parseLrc(body: String): List<Line> = body.lineSequence().flatMap { line ->
    val words = timestamp.replace(line, "").trim()
    timestamp.findAll(line).filter { words.isNotEmpty() }.map {
        val (minutes, seconds, part) = it.destructured
        Line(minutes.toLong() * 60000 + seconds.toLong() * 1000 +
            part.take(3).padEnd(3, '0').toLong(), words)
    }
}.sortedBy { it.ms }.toList()

fun List<Line>.activeAt(ms: Long) = indexOfLast { it.ms <= ms }

suspend fun lyrics(song: Track, durationMs: Long): List<Line> {
    val url = "https://lrclib.net/api/search".toHttpUrl().newBuilder()
        .addQueryParameter("track_name", song.title)
        .apply { if (song.artist.isNotBlank()) addQueryParameter("artist_name", song.artist) }
        .build()
    val json = fetch(Request.Builder().url(url).header("User-Agent", "LynkMusic/2.8.0").build())
    return selectLyrics(json, durationMs)
}

internal fun selectLyrics(json: String, durationMs: Long): List<Line> {
    val result = JsonParser.parseString(json).asJsonArray.map { it.asJsonObject }
        .filter { it["syncedLyrics"]?.isJsonPrimitive == true }
        .minByOrNull {
            if (durationMs <= 0) 0.0 else it["duration"]?.takeIf { value -> value.isJsonPrimitive }
                ?.asString?.toDoubleOrNull()?.let { seconds -> abs(seconds * 1000 - durationMs) } ?: Double.MAX_VALUE
        }
    return parseLrc(result?.get("syncedLyrics")?.asString.orEmpty())
}
