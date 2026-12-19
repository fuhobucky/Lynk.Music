package vn.lynk.music

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.maxrave.kotlinytmusicscraper.Track
import com.maxrave.simpmusic.ui.icon.*
import kotlinx.coroutines.flow.first

@Composable
fun Dashboard(model: MusicModel, shelf: Shelf, access: GoogleAccess?, toggleAccess: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var adding by remember { mutableStateOf<Track?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val account = model.account
    val focus = LocalFocusManager.current
    if (access?.signingIn == true) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) { YouTubeLogin(access) }
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val short = this@BoxWithConstraints.maxHeight < 310.dp
        val narrow = this@BoxWithConstraints.maxWidth < 820.dp || short
        val compact = this@BoxWithConstraints.maxHeight < 520.dp || this@BoxWithConstraints.maxWidth < 1240.dp
        BackHandler((expanded && narrow) || model.section != Section.Explore || model.album != null ||
            account.feed?.request?.feed == AccountFeed.Radio) {
            if (expanded && narrow) expanded = false else model.back()
        }
        Row(Modifier.fillMaxSize()) {
            val showPlayer: (() -> Unit)? = if (short && !expanded && model.queue.isNotEmpty()) {
                { focus.clearFocus(); expanded = true }
            } else null
            Rail(model.section, compact, this@BoxWithConstraints.maxHeight, showPlayer) {
                focus.clearFocus()
                expanded = false
                model.select(it)
            }
            if (!narrow || !expanded) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Browser(model, shelf, access, toggleAccess, compact, this@BoxWithConstraints.maxHeight,
                        Modifier.weight(1f)) { adding = it }
                    if (narrow && !short && model.queue.isNotEmpty()) {
                        MiniPlayer(model) { expanded = true }
                    }
                }
            }
            if (!narrow || expanded) {
                PlayerPane(model, shelf, compact,
                    if (narrow) Modifier.weight(1f) else Modifier.width((this@BoxWithConstraints.maxWidth * .43f).coerceAtLeast(376.dp)),
                    if (narrow) ({ expanded = false }) else null) { adding = it }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
    LaunchedEffect(account.message) {
        val message = account.message ?: return@LaunchedEffect
        snackbar.showSnackbar(message)
        if (account.message == message) account.message = null
    }
    adding?.let { track -> AddDialog(track, shelf, model) { adding = null } }
}

@Composable
private fun Rail(selected: Section, compact: Boolean, height: Dp, showPlayer: (() -> Unit)?, select: (Section) -> Unit) {
    val icons = listOf(SimpIcons.Home, SimpIcons.Search, SimpIcons.LibraryMusic, SimpIcons.QueueMusic, SimpIcons.Settings)
    Column(Modifier.fillMaxHeight().width(if (compact) 84.dp else 136.dp)
        .background(palette.surface).verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (height < 400.dp) 0.dp else 8.dp)) {
        if (showPlayer != null) Action(SimpIcons.MusicNote, "Mở trình phát", showPlayer, filled = true)
        if (height >= 480.dp) {
            Box(Modifier.height(if (height >= 600.dp) 104.dp else 72.dp), contentAlignment = Alignment.Center) {
                Image(painterResource(R.drawable.lynk), "Lynk Music", Modifier.size(56.dp))
            }
        }
        Section.entries.forEachIndexed { i, section ->
            val chosen = section == selected
            val color = if (chosen) palette.onPrimaryContainer else palette.onSurfaceVariant
            Column(Modifier.padding(horizontal = 8.dp).fillMaxWidth()
                .height(if (height < 400.dp) 64.dp else if (height < 600.dp) 72.dp else 90.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(if (chosen) palette.primaryContainer else Color.Transparent)
                .clickable(role = Role.Tab) { select(section) },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(icons[i], section.label, Modifier.size(if (compact) 30.dp else 34.dp), tint = color)
                if (!compact) Text(section.label, color = color, fontSize = 17.sp,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

@Composable
fun Choice(label: String, selected: Boolean, modifier: Modifier = Modifier, action: () -> Unit) {
    Box(modifier.sizeIn(minWidth = 64.dp, minHeight = 64.dp).clip(RoundedCornerShape(16.dp))
        .background(if (selected) palette.primaryContainer else Color.Transparent)
        .clickable(role = Role.Tab, onClick = action).padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center) {
        Text(label, color = if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant,
            fontSize = 19.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal fun playingRow(rows: List<Track>, queue: List<Track>, index: Int): Int {
    val current = queue.getOrNull(index) ?: return -1
    var position = 0
    for ((row, track) in rows.withIndex()) {
        if (track.collection) continue
        if (position == index) return if (track.id == current.id) row else -1
        position++
    }
    return -1
}

@Composable
private fun Browser(
    model: MusicModel, shelf: Shelf, access: GoogleAccess?, toggleAccess: () -> Unit,
    compact: Boolean, height: Dp, modifier: Modifier, add: (Track) -> Unit,
) {
    val section = model.section
    val local = model.listName
    val account = model.account
    val cloud = account.lists
    val feed = account.feed
    val radio = feed?.takeIf { it.request.feed == AccountFeed.Radio }
    val album = cloud?.takeIf { it.request.album != null } ?: radio ?: model.album
    val title = album?.request?.album?.title ?: local ?: section.label
    var deleting by remember { mutableStateOf<String?>(null) }
    var naming by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val details = album != null || local != null
    val result = cloud ?: album ?: feed ?: when (section) {
        Section.Search -> model.found
        Section.Explore -> model.home
        else -> null
    }
    val rows = result?.songs ?: if (local != null) shelf.playlists[local].orEmpty()
        else if (model.recent) shelf.recent else if (account.connected) account.likes else shelf.likes
    val showingLikes = section == Section.Library && account.connected && cloud == null && feed == null && !model.recent
    fun reload() {
        when {
            cloud != null -> account.browse(cloud.request.album)
            showingLikes -> account.refresh()
            result != null -> model.load(result.request)
        }
    }

    Column(modifier.fillMaxWidth().padding(horizontal = if (compact) 12.dp else 32.dp)) {
        val header = if (height < 230.dp) Modifier.heightIn(max = 76.dp).verticalScroll(rememberScrollState())
            else Modifier
        Column(header) {
            if (section == Section.Search && !details) {
                var lists by rememberSaveable(model.found.request.lists) { mutableStateOf(model.found.request.lists) }
                fun submit() {
                    if (model.search.isBlank()) return
                    focus.clearFocus()
                    model.load(Request(model.search.trim(), lists))
                }
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(model.search, { model.search = it }, Modifier.weight(1f).heightIn(min = 64.dp),
                        singleLine = true, shape = RoundedCornerShape(16.dp),
                        textStyle = LocalTextStyle.current.copy(fontSize = 22.sp),
                        placeholder = { Text("Bài hát, nghệ sĩ…", fontSize = 19.sp) },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { submit() }),
                        trailingIcon = { if (model.search.isNotBlank()) Action(SimpIcons.Close, "Xóa", { model.search = "" }) })
                    Action(SimpIcons.Search, "Tìm", { submit() }, enabled = model.search.isNotBlank(), active = true)
                }
                Row(Modifier.padding(vertical = 4.dp).horizontalScroll(rememberScrollState())) {
                    listOf("Bài hát", "Danh sách phát").forEachIndexed { index, label ->
                        Choice(label, lists == (index == 1)) { lists = index == 1; submit() }
                    }
                }
            } else {
                Row(Modifier.height(if (compact) 68.dp else 92.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (details) Action(SimpIcons.ArrowBackIosNew, "Quay lại", model::back)
                    Text(title, Modifier.weight(1f), fontSize = if (compact) 27.sp else 36.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (result?.busy == false || showingLikes) Action(SimpIcons.Refresh, "Tải lại", ::reload)
                    if (local != null) Action(SimpIcons.Delete, "Xóa danh sách", { deleting = local })
                    if (cloud != null && !account.editing) {
                        Choice(if (cloud.request.album == null) "Tạo mới" else "Đổi tên", false) { naming = true }
                    }
                }
                if (!details && section == Section.Explore) {
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        if (account.connected) {
                            Choice("Đề xuất cho bạn", feed?.request?.feed == AccountFeed.Home) { model.showAccountHome() }
                            model.queue.getOrNull(model.index)?.let { song ->
                                Choice("Radio bài đang phát", false) { model.showRadio(song) }
                            }
                        }
                        listOf("Nhạc Việt", "Bolero", "Acoustic", "Nhạc trẻ", "").forEach {
                            Choice(it.ifEmpty { "YouTube Music" }, feed == null && model.home.request.query == it) { model.load(Request(it)) }
                        }
                    }
                }
                if (section == Section.Library && !details) {
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        Choice(if (account.connected) "Đã thích trên YouTube" else "Yêu thích", !model.recent && cloud == null && feed == null) {
                            account.closeLists()
                            account.closeFeed()
                            model.recent = false
                        }
                        Choice(if (account.connected) "Gần đây trên máy" else "Gần đây", model.recent && cloud == null && feed == null) {
                            account.closeLists()
                            account.closeFeed()
                            model.recent = true
                        }
                        if (account.connected) {
                            Choice("Gần đây trên YouTube", feed?.request?.feed == AccountFeed.History) {
                                account.closeLists()
                                model.showHistory()
                            }
                            Choice("Danh sách YouTube", cloud != null) {
                                account.closeFeed()
                                account.browse()
                            }
                        } else if (access != null) {
                            Choice("Đăng nhập trong Cài đặt", false) { model.select(Section.Settings) }
                        }
                    }
                }
            }
        }

        when {
            section == Section.Settings -> Settings(model.library, shelf, account, access, toggleAccess)
            showingLikes && account.loading -> Loading()
            showingLikes && account.loadFailed -> Empty("Không tải được lượt thích YouTube.") {
                Choice("Thử lại", true, action = ::reload)
            }
            section == Section.Lists && local == null -> {
                if (shelf.playlists.isEmpty()) Empty("Nhấn nút thêm bên cạnh bài hát để tạo danh sách phát.")
                LazyColumn {
                    items(shelf.playlists.keys.toList()) { name ->
                        val songs = shelf.playlists[name].orEmpty()
                        Row(Modifier.fillMaxWidth().clickable { model.listName = name }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Cover(songs.firstOrNull(), 68.dp)
                            Info(name, "${songs.size} bài hát", compact)
                            Action(SimpIcons.PlayArrow, "Phát danh sách", { model.open(songs.first(), songs) }, songs.isNotEmpty())
                        }
                    }
                }
            }
            result?.busy == true && rows.isEmpty() -> Loading()
            rows.isEmpty() && result?.next != null && result.error -> Choice("Thử lại", true) {
                model.load(result.request, result)
            }
            rows.isEmpty() && result?.next != null -> {
                LaunchedEffect(result) { model.load(result.request, result) }
                Loading()
            }
            result?.error == true && rows.isEmpty() -> Empty("Không tải được nhạc. Kiểm tra kết nối mạng.") {
                Choice("Thử lại", true, action = ::reload)
            }
            rows.isEmpty() -> Empty(when {
                cloud != null -> "Danh sách YouTube trống."
                feed?.request?.feed == AccountFeed.History -> "Chưa có bài nghe gần đây trên YouTube."
                section == Section.Library && !model.recent -> "Nhấn trái tim để lưu bài hát yêu thích."
                section == Section.Library -> "Các bài đã nghe sẽ hiện ở đây."
                local != null -> "Danh sách chưa có bài hát."
                section == Section.Search && result?.request?.query.isNullOrEmpty() -> "Nhập tên bài hát hoặc nghệ sĩ để tìm."
                else -> "Không tìm thấy bài hát."
            })
            else -> key(title, result?.request, model.recent) {
                val selectedRow = remember(rows, model.queue, model.index) {
                    playingRow(rows, model.queue, model.index)
                }
                val listState = rememberLazyListState()
                val pending = result?.takeIf { it.next != null && !it.busy && !it.error }
                LaunchedEffect(listState, pending) {
                    if (pending == null) return@LaunchedEffect
                    snapshotFlow {
                        val info = listState.layoutInfo
                        info.visibleItemsInfo.lastOrNull()?.let { it.index >= rows.lastIndex - 5 } == true
                    }.first { it }
                    model.load(pending.request, pending)
                }
                LazyColumn(state = listState, contentPadding = PaddingValues(vertical = if (compact) 6.dp else 16.dp)) {
                    itemsIndexed(rows, key = { i, song -> "$i:${song.id}" }) { i, song ->
                        val selected = i == selectedRow
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                            .background(if (selected) palette.primaryContainer else Color.Transparent)
                            .clickable {
                                focus.clearFocus()
                                if (cloud != null && song.collection) account.browse(song)
                                else model.open(song, rows, i)
                            }
                            .padding(horizontal = 8.dp, vertical = if (compact) 6.dp else 10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Cover(song, if (compact) 58.dp else 76.dp)
                            Info(song.title, song.artist.ifBlank { if (song.collection) "Danh sách phát" else "" }, compact)
                            if (song.collection) {
                                Icon(SimpIcons.QueueMusic, "Mở danh sách", Modifier.size(36.dp))
                            } else {
                                if (!compact && song.duration > 0) Text(clock(song.duration * 1000L),
                                    color = palette.onSurfaceVariant, fontSize = 18.sp, modifier = Modifier.padding(end = 12.dp))
                                Heart(model, shelf, song)
                                if (local == null) Action(SimpIcons.PlaylistAdd, "Thêm vào danh sách", { add(song) })
                                else Action(SimpIcons.Delete, "Bỏ khỏi danh sách", { model.library.remove(local, song) })
                                val youtubeList = cloud?.request?.album
                                if (youtubeList != null && song.setVideoId != null) {
                                    Action(SimpIcons.Delete, "Bỏ khỏi danh sách YouTube",
                                        { account.removeFromPlaylist(youtubeList, song) }, enabled = !account.editing)
                                }
                            }
                        }
                    }
                    if (result?.next != null) item {
                        if (result.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        else if (result.error) Choice("Thử lại", true, Modifier.fillMaxWidth()) {
                            model.load(result.request, result)
                        }
                    }
                }
            }
        }
    }
    if (naming && cloud != null) {
        val playlist = cloud.request.album
        PlaylistNameDialog(playlist?.title.orEmpty(), { naming = false }) { name ->
            if (playlist == null) account.createPlaylist(name) else account.renamePlaylist(playlist, name)
            naming = false
        }
    }
    deleting?.let { name ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Xóa danh sách “$name”?") },
            confirmButton = { Choice("Xóa", true) {
                model.library.update { copy(playlists = playlists - name) }
                deleting = null
                model.back()
            } }, dismissButton = { Choice("Hủy", false) { deleting = null } })
    }
}

@Composable
private fun PlaylistNameDialog(initialName: String, close: () -> Unit, save: (String) -> Unit) {
    var value by remember(initialName) { mutableStateOf(initialName) }
    AlertDialog(onDismissRequest = close, title = { Text("Tên danh sách YouTube") }, text = {
        OutlinedTextField(value, { value = it.take(60) }, singleLine = true, modifier = Modifier.fillMaxWidth())
    }, confirmButton = {
        if (value.isNotBlank()) Choice("Lưu", true) { save(value.trim()) }
    }, dismissButton = { Choice("Hủy", false, action = close) })
}

@Composable
fun RowScope.Info(title: String, subtitle: String, compact: Boolean) {
    Column(Modifier.weight(1f).padding(horizontal = if (compact) 12.dp else 20.dp)) {
        Text(title, fontSize = if (compact) 19.sp else 23.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
        if (subtitle.isNotEmpty()) Text(subtitle, fontSize = if (compact) 16.sp else 18.sp,
            color = palette.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun Loading() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
fun Empty(text: String, action: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxSize().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
        Text(text, fontSize = 20.sp, color = palette.onSurfaceVariant)
        action()
    }
}

@Composable
fun Heart(model: MusicModel, shelf: Shelf, song: Track) {
    val account = model.account
    val liked = (if (account.connected) account.likes else shelf.likes).any { it.id == song.id }
    Action(if (liked) SimpIcons.Favorite else SimpIcons.FavoriteBorder,
        if (liked) "Bỏ yêu thích" else "Yêu thích", {
            if (account.connected) account.toggle(song) else model.library.like(song)
        }, enabled = !account.loading && !account.loadFailed && song.id !in account.pending, active = liked)
}

@Composable
private fun AddDialog(song: Track, shelf: Shelf, model: MusicModel, close: () -> Unit) {
    var value by remember { mutableStateOf("") }
    var createCloud by remember { mutableStateOf(false) }
    val account = model.account
    DisposableEffect(account) { onDispose { account.closeDestinations() } }
    if (createCloud && account.connected) {
        PlaylistNameDialog("", { createCloud = false }) {
            account.createPlaylist(it, song)
            close()
        }
        return
    }
    fun save(name: String) { model.library.add(name, song); close() }
    AlertDialog(onDismissRequest = close, title = { Text("Thêm vào danh sách") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (model.queue.none { it.id == song.id }) {
                Choice("Thêm vào hàng đợi", true, Modifier.fillMaxWidth()) {
                    model.controller?.addMediaItem(song.item())
                    close()
                }
            }
            OutlinedTextField(value, { value = it.take(60) }, singleLine = true,
                label = { Text("Tên danh sách mới") }, modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp))
            shelf.playlists.forEach { (name, rows) ->
                Choice(name, rows.any { it.id == song.id }, Modifier.fillMaxWidth()) { save(name) }
            }
            if (account.connected && !account.editing) {
                HorizontalDivider(Modifier.padding(vertical = 4.dp))
                val destinations = account.destinations
                when {
                    destinations == null -> Choice("Danh sách trên YouTube", false, Modifier.fillMaxWidth()) {
                        account.chooseDestination()
                    }
                    destinations.busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    destinations.error -> Choice("Thử tải lại danh sách YouTube", false, Modifier.fillMaxWidth()) {
                        account.closeDestinations()
                        account.chooseDestination()
                    }
                    else -> destinations.songs.forEach { playlist ->
                        Choice("${playlist.title} · YouTube", false, Modifier.fillMaxWidth()) {
                            account.addToPlaylist(playlist, song)
                            close()
                        }
                    }
                }
                Choice("Tạo danh sách trên YouTube", false, Modifier.fillMaxWidth()) { createCloud = true }
            }
        }
    }, confirmButton = {
        if (value.isNotBlank()) Choice("Lưu", true) { save(value.trim()) }
    }, dismissButton = { Choice("Đóng", false, action = close) })
}

@Composable
private fun Settings(
    library: Library, shelf: Shelf, account: AccountLibrary, access: GoogleAccess?, toggleAccess: () -> Unit,
) {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (access != null) {
            Text("Tài khoản YouTube", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
            Text(if (account.connected) "Xem đề xuất, lịch sử và sửa danh sách trên YouTube. Danh sách cá nhân vẫn lưu trên máy."
                else "Chỉ đăng nhập khi xe đã dừng. Xem danh sách và đồng bộ lượt thích trên YouTube Music.",
                fontSize = 17.sp, color = palette.onSurfaceVariant)
            Choice(if (account.connected) "Đăng xuất" else "Đăng nhập YouTube Music", true, action = toggleAccess)
            if (account.connected) {
                Row(Modifier.fillMaxWidth().heightIn(min = 80.dp).clickable(role = Role.Switch) {
                    library.update { copy(sendYouTubeHistory = !sendYouTubeHistory) }
                }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Đồng bộ lịch sử nghe", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                        Text("Gửi bài đang nghe và thời gian phát vào lịch sử YouTube Music.",
                            fontSize = 17.sp, color = palette.onSurfaceVariant)
                    }
                    Switch(shelf.sendYouTubeHistory, onCheckedChange = null)
                }
            }
            HorizontalDivider()
        }
        Text("Giao diện", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            listOf(null to "Hệ thống", false to "Ngày", true to "Đêm").forEach { (mode, name) ->
                Choice(name, shelf.night == mode) { library.update { copy(night = mode) } }
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = 80.dp).clickable(role = Role.Switch) {
            library.update { copy(sponsorBlock = !sponsorBlock) }
        }, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("SponsorBlock", fontSize = 22.sp, fontWeight = FontWeight.SemiBold)
                Text("Bỏ qua đoạn quảng cáo và nội dung ngoài bài hát. Mã bài hát được gửi tới SponsorBlock.",
                    fontSize = 17.sp, color = palette.onSurfaceVariant)
            }
            Switch(shelf.sponsorBlock, onCheckedChange = null)
        }
        HorizontalDivider()
        Text("Lynk Music  ·  ${BuildConfig.VERSION_NAME}", fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Text("Phát triển từ SimpMusic của Maxrave và cộng đồng. Giấy phép GNU GPL v3. Lời bài hát từ LRCLIB.",
            color = palette.onSurfaceVariant, fontSize = 17.sp)
    }
}
