package vn.lynk.music

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YouTubeLoginOriginTest {
    @Test fun onlyTheYouTubeMusicHttpsOriginCanCompleteLogin() {
        assertTrue(isYouTubeMusicLoginOrigin("https://music.youtube.com/library"))
        assertFalse(isYouTubeMusicLoginOrigin("https://music.youtube.com.example.org/"))
        assertFalse(isYouTubeMusicLoginOrigin("https://music.youtube.com@example.org/"))
        assertFalse(isYouTubeMusicLoginOrigin("http://music.youtube.com/"))
        assertFalse(isYouTubeMusicLoginOrigin("https://music.youtube.com:8443/"))
    }
}
