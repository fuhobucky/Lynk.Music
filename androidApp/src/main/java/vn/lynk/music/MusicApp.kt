package vn.lynk.music

import android.annotation.SuppressLint
import android.app.Application
import android.database.CursorWindow
import android.util.Log
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import okio.Path.Companion.toOkioPath

class MusicApp : Application(), SingletonImageLoader.Factory {
    val library by lazy { Library(this) }
    internal val youtubeSession by lazy { EncryptedCookieStore(this) }
    @androidx.media3.common.util.UnstableApi
    var audioSource: androidx.media3.datasource.DataSource.Factory = com.maxrave.media3.di.audioFactory()

    @SuppressLint("DiscouragedPrivateApi")
    override fun onCreate() {
        super.onCreate()
        // API 28 head units allow this SimpMusic tuning; don't crash on newer hidden-API policies.
        runCatching {
            val field = CursorWindow::class.java.getDeclaredField("sCursorWindowSize")
            field.isAccessible = true
            field.set(null, 100 * 1024 * 1024)
        }.onFailure { Log.w("LynkMusic", "Custom CursorWindow size unavailable") }
    }

    override fun newImageLoader(context: PlatformContext) =
        ImageLoader.Builder(context)
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache").toOkioPath())
                    .maxSizeBytes(512L * 1024 * 1024)
                    .build()
            }
            .build()
}
