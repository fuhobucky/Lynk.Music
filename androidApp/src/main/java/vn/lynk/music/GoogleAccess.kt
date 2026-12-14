package vn.lynk.music

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class GoogleAccess internal constructor(
    app: Application,
    private val account: AccountLibrary,
    private val scope: CoroutineScope,
) {
    private val oauth = GoogleOAuth(BuildConfig.GOOGLE_CLIENT_ID,
        EncryptedOAuthStore(app, BuildConfig.GOOGLE_CLIENT_ID), SystemClock::elapsedRealtime)
    var busy by mutableStateOf(false)
        private set

    init {
        if (oauth.hasSession()) connect()
    }

    private fun connect() = account.connectSession(oauth::accessToken, ::clearTokens)

    private fun clearTokens() {
        runCatching { oauth.clear() }.onFailure {
            account.message = "Không thể xóa phiên YouTube đã lưu."
        }
    }

    fun toggle(openBrowser: (Intent) -> Unit) {
        if (busy) return
        if (account.connected) {
            account.disconnect()
            clearTokens()
            return
        }
        try {
            val attempt = oauth.newAttempt()
            openBrowser(Intent(Intent.ACTION_VIEW, Uri.parse(oauth.authorizationUrl(attempt).toString()))
                .addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: ActivityNotFoundException) {
            runCatching { oauth.cancelAttempt() }
            account.message = "Không tìm thấy trình duyệt để kết nối Google."
        } catch (_: Exception) {
            account.message = "Không thể bắt đầu kết nối Google."
        }
    }

    internal fun onRedirect(intent: Intent) {
        val uri = intent.data ?: return
        if (intent.action != Intent.ACTION_VIEW || !uri.isHierarchical || uri.scheme != oauth.scheme ||
            uri.encodedAuthority != null || uri.encodedPath != GOOGLE_CALLBACK_PATH || uri.encodedFragment != null) return
        val state = uri.getQueryParameters("state").singleOrNull() ?: return
        val attempt = runCatching { oauth.acceptRedirect(state) }.getOrElse {
            account.message = "Không thể khôi phục yêu cầu kết nối Google."
            return
        } ?: return
        val code = uri.getQueryParameters("code").singleOrNull()?.takeIf(String::isNotBlank)
        if (uri.getQueryParameter("error") != null || code == null) {
            account.message = "Kết nối Google đã bị hủy hoặc chưa được cấp quyền."
            return
        }
        busy = true
        scope.launch {
            try {
                oauth.exchange(attempt, code)
                connect()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                account.message = "Không thể kết nối Google. Kiểm tra mạng, quyền YouTube và cấu hình OAuth."
            } finally {
                busy = false
            }
        }
    }
}
