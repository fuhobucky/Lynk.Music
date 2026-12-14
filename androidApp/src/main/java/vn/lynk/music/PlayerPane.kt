package vn.lynk.music

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.media3.common.Player
import com.maxrave.kotlinytmusicscraper.Track
import com.maxrave.simpmusic.ui.icon.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.simpmusic.lyrics.*
import java.util.Locale

fun clock(ms: Long) = if (ms >= 3600000) {
    String.format(Locale.ROOT, "%d:%02d:%02d", ms / 3600000, ms / 60000 % 60, ms / 1000 % 60)
} else String.format(Locale.ROOT, "%d:%02d", ms / 60000, ms / 1000 % 60)

@Composable
fun MiniPlayer(model: MusicModel, open: () -> Unit) {
    val song = model.queue.getOrNull(model.index) ?: return
    Row(Modifier.fillMaxWidth().background(palette.surface).clickable(onClick = open).padding(6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Cover(song, 58.dp)
        Info(song.title, song.artist, true)
        Action(if (model.playing) SimpIcons.Pause else SimpIcons.PlayArrow,
            if (model.playing) "Tạm dừng" else "Phát", model::toggle, filled = true)
        Action(SimpIcons.SkipNext, "Bài tiếp", { model.controller?.seekToNextMediaItem() },
            model.controller?.hasNextMediaItem() == true)
    }
}

@Composable
fun PlayerPane(model: MusicModel, shelf: Shelf, compact: Boolean, modifier: Modifier, close: (() -> Unit)?, add: (Track) -> Unit) {
    val current = model.queue.getOrNull(model.index)
    val suggestions = model.home.songs.filterNot { it.collection }
    val song = current ?: suggestions.firstOrNull()
    val controller = model.controller
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Column(modifier.fillMaxHeight().background(palette.surface)
        .padding(horizontal = if (compact) 10.dp else 32.dp, vertical = if (compact) 0.dp else 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            if (close != null) Action(SimpIcons.ArrowBackIosNew, "Thu nhỏ", close)
            Choice(if (current == null) "Gợi ý" else "Đang phát", tab == 0) { tab = 0 }
            if (compact) {
                Action(SimpIcons.QueueMusic, "Hàng đợi", { tab = 1 }, active = tab == 1)
                Action(SimpIcons.Lyrics, "Lời bài hát", { tab = 2 }, active = tab == 2)
            } else {
                Choice("Hàng đợi", tab == 1) { tab = 1 }
                Choice("Lời bài hát", tab == 2) { tab = 2 }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            when {
                tab == 1 -> Queue(model)
                song == null -> Empty("Chọn bài hát để bắt đầu.")
                tab == 2 -> Lyrics(song, if (current != null) controller else null, compact)
                else -> NowPlaying(song, model, shelf, compact, add)
            }
        }
        if (song != null) {
            when {
                model.failed -> Text("Không phát được bài này. Nhấn phát để thử lại.", fontSize = 17.sp, color = palette.error)
                model.waiting -> LinearProgressIndicator(Modifier.fillMaxWidth(.8f))
            }
            Progress(controller, song.duration * 1000L, current != null)
            Row(Modifier.fillMaxWidth().padding(bottom = if (compact) 4.dp else 16.dp),
                horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                Action(SimpIcons.Shuffle, "Phát ngẫu nhiên", {
                    controller?.shuffleModeEnabled = !model.shuffle
                }, current != null, active = model.shuffle)
                Action(SimpIcons.SkipPrevious, "Bài trước", {
                    if (current == null) model.open(suggestions.last(), suggestions)
                    else controller?.seekToPreviousMediaItem()
                }, enabled = if (current == null) suggestions.size > 1 else controller?.hasPreviousMediaItem() == true,
                    glyph = if (compact) 38.dp else 50.dp, size = if (compact) 64.dp else 84.dp)
                Action(if (model.playing) SimpIcons.Pause else SimpIcons.PlayArrow,
                    if (model.playing) "Tạm dừng" else "Phát", {
                        if (current == null) model.open(song, suggestions) else model.toggle()
                    }, enabled = controller != null, size = if (compact) 76.dp else 108.dp,
                    glyph = if (compact) 46.dp else 68.dp, filled = true)
                Action(SimpIcons.SkipNext, "Bài tiếp", {
                    if (current == null) model.open(suggestions[1], suggestions) else controller?.seekToNextMediaItem()
                }, enabled = if (current == null) suggestions.size > 1 else controller?.hasNextMediaItem() == true,
                    glyph = if (compact) 38.dp else 50.dp, size = if (compact) 64.dp else 84.dp)
                Action(if (model.repeat == Player.REPEAT_MODE_ONE) SimpIcons.RepeatOne else SimpIcons.Repeat,
                    "Lặp lại", {
                        controller?.repeatMode = when (model.repeat) {
                            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                            else -> Player.REPEAT_MODE_OFF
                        }
                    }, current != null, active = model.repeat != Player.REPEAT_MODE_OFF)
            }
        }
    }
}

@Composable
private fun NowPlaying(song: Track, model: MusicModel, shelf: Shelf, compact: Boolean, add: (Track) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (this@BoxWithConstraints.maxHeight < 280.dp) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Cover(song, minOf(this@BoxWithConstraints.maxWidth * .28f, this@BoxWithConstraints.maxHeight * .9f))
                Info(song.title, song.artist, compact)
                Heart(model, shelf, song)
            }
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Cover(song, minOf(this@BoxWithConstraints.maxHeight - 118.dp, this@BoxWithConstraints.maxWidth * .68f))
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Action(SimpIcons.PlaylistAdd, "Thêm vào danh sách", { add(song) })
                    Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(song.title, fontWeight = FontWeight.Bold, fontSize = if (compact) 25.sp else 32.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(song.artist, color = palette.onSurfaceVariant, fontSize = if (compact) 18.sp else 22.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Heart(model, shelf, song)
                }
            }
        }
    }
}

@Composable
private fun Progress(player: Player?, fallback: Long, canSeek: Boolean) {
    var position by remember { mutableLongStateOf(0) }
    var duration by remember { mutableLongStateOf(0) }
    var dragged by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(player) {
        while (true) {
            position = player?.currentPosition ?: 0
            duration = player?.duration?.coerceAtLeast(0) ?: 0
            delay(350)
        }
    }
    val total = duration.takeIf { it > 0 } ?: fallback
    Row(Modifier.fillMaxWidth().height(64.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(clock(dragged?.toLong() ?: position), fontSize = 17.sp, color = palette.onSurfaceVariant)
        Slider(dragged ?: position.toFloat(), { dragged = it },
            modifier = Modifier.weight(1f).height(64.dp).padding(horizontal = 10.dp),
            colors = SliderDefaults.colors(inactiveTrackColor = palette.outline.copy(alpha = .4f)),
            valueRange = 0f..total.coerceAtLeast(1).toFloat(), enabled = canSeek && duration > 0,
            onValueChangeFinished = {
                dragged?.let { position = it.toLong(); player?.seekTo(position) }
                dragged = null
            })
        Text(clock(total), fontSize = 17.sp, color = palette.onSurfaceVariant)
    }
}

@Composable
private fun Queue(model: MusicModel) {
    if (model.queue.isEmpty()) {
        Empty("Hàng đợi trống. Chọn một bài để phát.")
        return
    }
    val state = rememberLazyListState()
    LaunchedEffect(model.index) { state.scrollToItem(model.index) }
    LazyColumn(Modifier.fillMaxSize(), state) {
        itemsIndexed(model.queue) { i, track ->
            val selected = model.index == i
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                .background(if (selected) palette.primaryContainer else Color.Transparent)
                .clickable { model.goTo(i) }.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Cover(track, 54.dp)
                Info(track.title, track.artist, true)
                if (selected) Icon(SimpIcons.MusicNote, "Bài hiện tại", Modifier.size(32.dp), tint = palette.primary)
                else Action(SimpIcons.Close, "Bỏ khỏi hàng đợi", { model.controller?.removeMediaItem(i) })
            }
        }
    }
}

@Composable
private fun Lyrics(song: Track, player: Player?, compact: Boolean) {
    var lines by remember(song.id) { mutableStateOf<List<Line>?>(null) }
    var failed by remember(song.id) { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val durationMs = player?.duration?.takeIf { it > 0 } ?: song.duration * 1000L
    LaunchedEffect(song.id, durationMs, attempt) {
        failed = false
        lines = try { lyrics(song, durationMs) } catch (e: CancellationException) { throw e } catch (_: Exception) {
            failed = true
            emptyList()
        }
    }
    val data = lines
    when {
        data == null -> Loading()
        failed -> Empty("Không tải được lời bài hát.") { Choice("Thử lại", true) { attempt++ } }
        data.isEmpty() -> Empty("Chưa có lời đồng bộ cho bài này.")
        else -> {
            val state = rememberLazyListState()
            var active by remember(song.id) { mutableIntStateOf(-1) }
            LaunchedEffect(player, data) {
                while (true) {
                    val next = data.activeAt(player?.currentPosition ?: 0)
                    if (active != next) {
                        active = next
                        if (next >= 0) state.animateScrollToItem(next, -state.layoutInfo.viewportEndOffset / 3)
                    }
                    delay(200)
                }
            }
            LazyColumn(Modifier.fillMaxSize(), state, horizontalAlignment = Alignment.CenterHorizontally) {
                itemsIndexed(data) { i, line ->
                    Box(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(enabled = player != null) {
                        player?.seekTo(line.ms)
                    }, contentAlignment = Alignment.Center) {
                        Text(line.text, fontWeight = FontWeight.SemiBold, fontSize = if (compact) 21.sp else 27.sp,
                            lineHeight = if (compact) 27.sp else 36.sp, textAlign = TextAlign.Center,
                            color = if (i == active) palette.primary else palette.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
