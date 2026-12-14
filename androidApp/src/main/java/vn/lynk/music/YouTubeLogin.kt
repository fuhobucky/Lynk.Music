package vn.lynk.music

import android.view.View
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.maxrave.simpmusic.ui.icon.Close
import com.maxrave.simpmusic.ui.icon.SimpIcons
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private const val LOGIN_URL =
    "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&uilel=3&passive=true&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26app%3Ddesktop%26hl%3Dvi%26next%3Dhttps%253A%252F%252Fmusic.youtube.com%252F&hl=vi"

internal fun isYouTubeMusicLoginOrigin(url: String): Boolean =
    url.toHttpUrlOrNull()?.let {
        it.isHttps && it.host == "music.youtube.com" && it.port == 443 &&
            it.username.isEmpty() && it.password.isEmpty()
    } == true

@Composable
fun YouTubeLogin(access: GoogleAccess) {
    BackHandler(onBack = access::cancel)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(80.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Action(SimpIcons.Close, "Đóng", access::cancel)
            Text("Đăng nhập YouTube Music", Modifier.padding(start = 12.dp), fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
        }
        AndroidView(factory = { context ->
            clearWebSession()
            WebView(context).apply {
                setLayerType(View.LAYER_TYPE_SOFTWARE, null)
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        if (!isYouTubeMusicLoginOrigin(url)) return
                        val cookie = CookieManager.getInstance().getCookie(url).orEmpty()
                        if (access.onSignedIn(cookie)) clearWebSession()
                    }
                }
                loadUrl(LOGIN_URL)
            }
        }, onRelease = { it.stopLoading(); it.destroy() }, modifier = Modifier.weight(1f).fillMaxWidth())
    }
}
