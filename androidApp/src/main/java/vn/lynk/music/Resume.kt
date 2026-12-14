package vn.lynk.music

import com.maxrave.kotlinytmusicscraper.Track
import com.maxrave.kotlinytmusicscraper.videoPattern

data class Resume(val queue: List<Track>, val index: Int, val position: Long) {
    fun encode(): String = gson.toJson(this)
}

fun restore(json: String?): Resume? = runCatching {
    val saved = gson.fromJson(json, Resume::class.java) ?: return null
    if (saved.queue.isEmpty() || saved.queue.any { it.collection || !videoPattern.matches(it.id) }) return null
    saved.copy(index = saved.index.coerceIn(saved.queue.indices), position = saved.position.coerceAtLeast(0))
}.getOrNull()
