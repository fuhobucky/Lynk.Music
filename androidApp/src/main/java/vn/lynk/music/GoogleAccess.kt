package vn.lynk.music

import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal fun clearWebSession() {
    CookieManager.getInstance().removeAllCookies(null)
    CookieManager.getInstance().flush()
    WebStorage.getInstance().deleteAllData()
}

/** YouTube Music sign-in in a WebView, the way upstream SimpMusic does it. */
class GoogleAccess internal constructor(
    private val account: AccountLibrary,
    private val store: CookieStore,
    private val resetHistoryConsent: () -> Unit = {},
    private val clearWeb: () -> Unit = ::clearWebSession,
) {
    var signingIn by mutableStateOf(false)
        private set

    init {
        runCatching { store.read() }.getOrNull()?.takeIf(::hasYouTubeLogin)?.let(::connect)
    }

    private fun connect(cookie: String) = account.connectSession({ rejected ->
        if (rejected != null) throw AuthorizationExpired()
        cookie
    }, ::forget)

    private fun forget() {
        resetHistoryConsent()
        runCatching { store.clear() }.onFailure { account.message = "Không thể xóa phiên YouTube đã lưu." }
        runCatching(clearWeb)
    }

    internal fun onStoredSessionExpired() {
        if (!account.connected) return
        account.sessionExpired()
        runCatching(clearWeb)
    }

    fun toggle() {
        if (account.connected) {
            account.disconnect()
            forget()
        } else signingIn = true
    }

    fun cancel() {
        signingIn = false
        runCatching(clearWeb)
    }

    /** Returns true once [cookie] carries a signed-in YouTube Music session. */
    internal fun onSignedIn(cookie: String): Boolean {
        if (!signingIn || !hasYouTubeLogin(cookie)) return false
        signingIn = false
        resetHistoryConsent()
        runCatching { store.write(cookie) }.onFailure {
            account.message = "Không lưu được phiên YouTube; cần đăng nhập lại sau khi mở lại ứng dụng."
        }
        connect(cookie)
        return true
    }
}
