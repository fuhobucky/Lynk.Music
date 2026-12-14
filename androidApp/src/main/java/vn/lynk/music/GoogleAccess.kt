package vn.lynk.music

import android.app.Activity
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.Scope

private const val YOUTUBE = "https://www.googleapis.com/auth/youtube"

fun clearGoogleAccess(context: Context, token: String) {
    Identity.getAuthorizationClient(context)
        .clearToken(ClearTokenRequest.builder().setToken(token).build())
}

class GoogleAccess(private val activity: ComponentActivity, private val account: AccountLibrary) {
    private val client by lazy { Identity.getAuthorizationClient(activity) }
    var busy by mutableStateOf(false)
        private set
    private val consent = activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        busy = false
        if (it.resultCode == Activity.RESULT_OK) {
            runCatching { complete(client.getAuthorizationResultFromIntent(it.data)) }
                .onFailure { failed() }
        }
    }

    private fun complete(result: AuthorizationResult) {
        busy = false
        val access = result.accessToken
        if (access.isNullOrBlank() || YOUTUBE !in result.grantedScopes) {
            if (!access.isNullOrBlank()) clearGoogleAccess(activity, access)
            account.message = "Cần cấp quyền YouTube để đồng bộ lượt thích."
            return
        }
        account.connect(access)
    }

    private fun failed() {
        busy = false
        account.message = "Không thể kết nối Google. Kiểm tra mạng và cấu hình OAuth."
    }

    fun toggle() {
        if (!BuildConfig.GOOGLE_ENABLED || busy) return
        if (account.connected) {
            account.disconnect()?.let { clearGoogleAccess(activity, it) }
            return
        }
        if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(activity) != ConnectionResult.SUCCESS) {
            account.message = "Cần Dịch vụ Google Play để kết nối. Bạn vẫn có thể nghe nhạc không đăng nhập."
            return
        }
        // Android OAuth clients are selected by Google from the package and signing certificate.
        val request = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope("$YOUTUBE.readonly"), Scope(YOUTUBE)))
            .setPrompt(AuthorizationRequest.Prompt.SELECT_ACCOUNT)
            .build()
        busy = true
        client.authorize(request)
            .addOnSuccessListener { result ->
                if (activity.isDestroyed || activity.isFinishing) return@addOnSuccessListener
                val pending = result.pendingIntent
                if (pending == null) complete(result)
                else runCatching { consent.launch(IntentSenderRequest.Builder(pending).build()) }
                    .onFailure { failed() }
            }
            .addOnFailureListener { failed() }
            .addOnCanceledListener { busy = false }
    }
}
