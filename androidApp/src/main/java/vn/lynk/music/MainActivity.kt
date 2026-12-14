package vn.lynk.music

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.*
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.maxrave.kotlinytmusicscraper.Track
import com.maxrave.simpmusic.ui.icon.*

class MainActivity : ComponentActivity() {
    private val model by viewModels<MusicModel>()

    private fun immersive() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) immersive()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        immersive()
        val access = model.googleAccess
        consumeOAuthRedirect(intent)
        setContent {
            val message = model.account.message
            LaunchedEffect(message) {
                if (message != null) {
                    android.widget.Toast.makeText(this@MainActivity, message, android.widget.Toast.LENGTH_LONG).show()
                    model.account.message = null
                }
            }
            val shelf by model.library.state.collectAsStateWithLifecycle()
            MaterialTheme(colorScheme = if (shelf.night ?: isSystemInDarkTheme()) night else day) {
                Surface(Modifier.fillMaxSize(), color = palette.background) {
                    Dashboard(model, shelf, access) { access?.toggle(::startActivity) }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        consumeOAuthRedirect(intent)
    }

    private fun consumeOAuthRedirect(intent: Intent) {
        if (intent.action == Intent.ACTION_VIEW) {
            model.googleAccess?.onRedirect(intent)
            intent.data = null
        }
    }
}

private val night = darkColorScheme(
    background = Color(0xFF091217), surface = Color(0xFF102028),
    surfaceContainerHigh = Color(0xFF1C3139), surfaceVariant = Color(0xFF21353C),
    onBackground = Color(0xFFF4FAFB), onSurface = Color(0xFFF4FAFB),
    onSurfaceVariant = Color(0xFFB1C5CB), primary = Color(0xFF68F1CC),
    onPrimary = Color(0xFF052920), primaryContainer = Color(0xFF123F3B),
    onPrimaryContainer = Color(0xFF97F8DC), outline = Color(0xFF76959E)
)
private val day = lightColorScheme(
    background = Color(0xFFF7F9F8), surface = Color(0xFFE5EEEC),
    surfaceContainerHigh = Color(0xFFF5FAF9), surfaceVariant = Color(0xFFD3E2DF),
    onBackground = Color(0xFF0B2126), onSurface = Color(0xFF0B2126),
    onSurfaceVariant = Color(0xFF405C60), primary = Color(0xFF006553),
    onPrimary = Color.White, primaryContainer = Color(0xFFC1EEE0),
    onPrimaryContainer = Color(0xFF004436), outline = Color(0xFF567777)
)
val palette @Composable get() = MaterialTheme.colorScheme

@Composable
fun Action(icon: ImageVector, label: String, onClick: () -> Unit, enabled: Boolean = true,
           active: Boolean = false, size: Dp = 64.dp, glyph: Dp = 31.dp, filled: Boolean = false) {
    Box(Modifier.size(size).clip(CircleShape)
        .background(if (filled && enabled) palette.primary else Color.Transparent)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(glyph), tint = when {
            !enabled -> palette.onSurfaceVariant.copy(alpha = .4f)
            filled -> palette.onPrimary
            active -> palette.primary
            else -> palette.onSurface
        })
    }
}

@Composable
fun Cover(song: Track?, side: Dp) {
    Box(Modifier.size(side).clip(RoundedCornerShape(side * .1f)).background(palette.primaryContainer),
        contentAlignment = Alignment.Center) {
        Icon(if (song?.collection == true) SimpIcons.Album else SimpIcons.MusicNote, null,
            Modifier.size(side * .5f), tint = palette.onPrimaryContainer)
        if (!song?.image.isNullOrBlank()) {
            val image = song.image.replace(Regex("=w[0-9]+-h[0-9]+"), if (side > 100.dp) "=w544-h544" else "=w160-h160")
            AsyncImage(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}
