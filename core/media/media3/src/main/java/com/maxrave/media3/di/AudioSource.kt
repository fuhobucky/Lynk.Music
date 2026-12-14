package com.maxrave.media3.di

import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.maxrave.kotlinytmusicscraper.extractor.Extractor
import com.maxrave.kotlinytmusicscraper.models.YouTubeClient
import com.maxrave.kotlinytmusicscraper.videoPattern
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import java.io.IOException

private data class AudioUrl(val uri: Uri, val created: Long)
private val order = listOf(251, 140, 250, 249, 139)

internal fun invalidateFailedStreams(invalidate: () -> Unit) = Interceptor { chain ->
    chain.proceed(chain.request()).also { if (!it.isSuccessful) invalidate() }
}

@UnstableApi
fun audioFactory(): DataSource.Factory {
    val extractor = Extractor()
    val urls = android.util.LruCache<String, AudioUrl>(10)
    val client = OkHttpClient.Builder().addInterceptor(invalidateFailedStreams(urls::evictAll)).build()
    val upstream = OkHttpDataSource.Factory(client).setUserAgent(YouTubeClient.USER_AGENT_WEB)
    return ResolvingDataSource.Factory(upstream) { spec ->
        val id = spec.uri.lastPathSegment
        if (id == null || !videoPattern.matches(id)) throw IOException("Invalid track")
        val now = SystemClock.elapsedRealtime()
        val resolved = urls.get(id)?.takeIf { now - it.created < 15 * 60_000 } ?: run {
            val streams = try {
                extractor.newPipePlayer(id)
            } catch (e: Exception) {
                throw IOException("Cannot resolve audio", e)
            }
            val url = streams.filter { it.second.startsWith("https://") }
                .minByOrNull { order.indexOf(it.first).takeIf { n -> n >= 0 } ?: order.size }
                ?.second ?: throw IOException("No audio stream")
            AudioUrl(Uri.parse(url), now).also { urls.put(id, it) }
        }
        spec.withUri(resolved.uri)
    }
}
