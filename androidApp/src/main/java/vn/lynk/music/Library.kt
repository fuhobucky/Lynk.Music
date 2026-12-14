package vn.lynk.music

import android.content.Context
import com.google.gson.Gson
import com.maxrave.kotlinytmusicscraper.Track
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal val gson = Gson()

data class Shelf(
    val likes: List<Track> = emptyList(),
    val recent: List<Track> = emptyList(),
    val playlists: Map<String, List<Track>> = emptyMap(),
    val sponsorBlock: Boolean = true,
    val night: Boolean? = null,
    val sendYouTubeHistory: Boolean = false,
)

class Library(context: Context) {
    private val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)
    private val data = MutableStateFlow(runCatching {
        gson.fromJson(prefs.getString("shelf", null), Shelf::class.java)
    }.getOrNull() ?: Shelf())
    val state = data.asStateFlow()

    fun update(change: Shelf.() -> Shelf) {
        val next = data.value.change()
        if (next == data.value) return
        data.value = next
        prefs.edit().putString("shelf", gson.toJson(next)).apply()
    }

    fun like(track: Track) = update {
        copy(likes = if (likes.any { it.id == track.id }) likes.filterNot { it.id == track.id }
            else listOf(track) + likes)
    }

    fun record(track: Track) = update {
        copy(recent = (listOf(track) + recent.filterNot { it.id == track.id }).take(60))
    }

    fun clearYouTubeHistoryConsent() = update { copy(sendYouTubeHistory = false) }

    fun add(name: String, track: Track) = update {
        val songs = playlists[name].orEmpty()
        copy(playlists = playlists + (name to (songs + track).distinctBy { it.id }))
    }

    fun remove(name: String, track: Track) = update {
        copy(playlists = playlists + (name to playlists[name].orEmpty().filterNot { it.id == track.id }))
    }
}
