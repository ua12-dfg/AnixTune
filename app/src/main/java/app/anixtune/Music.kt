package app.anixtune

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.withContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import moe.rukamori.archivetune.innertube.YouTube
import moe.rukamori.archivetune.innertube.models.SongItem
import moe.rukamori.archivetune.innertube.pages.HomePage

internal class MusicTabState {
    val accountName = mutableStateOf<String?>(null)
    val accountLoaded = mutableStateOf(false)
    val homeChips = mutableStateOf(emptyList<HomePage.Chip>())
    val selectedChip = mutableStateOf<HomePage.Chip?>(null)
    val personalShelves = mutableStateOf(emptyList<MusicShelf>())
    val cloudPlaylists = mutableStateOf<List<MusicCollection>?>(null)
    val searched = mutableStateOf(false)
    val tracks = mutableStateOf(emptyList<SongItem>())
    val onlineError = mutableStateOf<String?>(null)
    val shelves = mutableStateOf(emptyList<MusicShelf>())
    val recent = mutableStateOf(emptyList<RecentAudio>())
    val played = mutableStateOf(emptyList<SongItem>())
    val refresh = mutableIntStateOf(0)
    val feedFailed = mutableStateOf(false)
    val playlistError = mutableStateOf(false)
    val personalizedError = mutableStateOf(false)
    var libraryLoaded = false
    var historyRevision = -1
    var homeRequest: Pair<Int, Boolean>? = null
    var personalRequest: Triple<String?, HomePage.Chip?, Pair<Int, Boolean>>? = null
    var playlistRequest: Triple<String, Int, Boolean>? = null
}

@Composable
internal fun MiniPlayer(player: LocalPlayer, modifier: Modifier = Modifier, open: () -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), color = Panel) {
        Column {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClick = open)
                        .padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CatalogArtwork(player.song?.thumbnail.orEmpty(), Icons.Rounded.MusicNote, Lime, Modifier.size(42.dp))
                    Column {
                        Text(player.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall)
                        Text(player.source.ifBlank { if (player.playing) "Воспроизводится" else "На паузе" },
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                FilledIconButton(
                    onClick = if (player.error != null) open else player::toggle,
                    enabled = player.ready || player.error != null,
                    colors = IconButtonDefaults.filledIconButtonColors(containerColor = Lime, contentColor = Ink),
                ) {
                    Icon(if (player.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if (player.playing) "Пауза в мини-плеере" else "Воспроизвести в мини-плеере")
                }
            }
            if (player.duration > 0) {
                LinearProgressIndicator(
                    progress = { (player.position.toFloat() / player.duration.coerceAtLeast(1)).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp).height(2.dp),
                    color = Lime,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MusicScreen(player: LocalPlayer, tab: MusicTabState, openPlayer: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val queueMessage = remember { SnackbarHostState() }
    val library = remember(context) { MusicLibrary(context) }
    val account = remember(context) { MusicAccount(context) }
    var accountName by tab.accountName
    val accountLoaded by tab.accountLoaded
    var showAccount by remember { mutableStateOf(false) }
    var showLogin by remember { mutableStateOf(false) }
    var homeChips by tab.homeChips
    var selectedChip by tab.selectedChip
    var personalShelves by tab.personalShelves
    var personalizedError by tab.personalizedError
    var cloudPlaylists by tab.cloudPlaylists
    var playlistError by tab.playlistError
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var searched by tab.searched
    var tracks by tab.tracks
    var loading by remember { mutableStateOf(false) }
    val resolving = player.resolving
    var onlineError by tab.onlineError
    var shelves by tab.shelves
    var recent by tab.recent
    val liked = player.liked
    var played by tab.played
    var showLibrary by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var showSearch by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var collection by remember { mutableStateOf<MusicCollection?>(null) }
    var collectionTracks by remember { mutableStateOf<List<SongItem>?>(null) }
    var collectionError by remember { mutableStateOf(false) }
    var feedBusy by remember { mutableStateOf(false) }
    var feedFailed by tab.feedFailed
    var refresh by tab.refresh
    val tunnel by TunnelService.state.collectAsState()
    val vpnActive = tunnel == TunnelState.Running
    LaunchedEffect(account) {
        if (!accountLoaded) {
            accountName = withContext(Dispatchers.IO) { account.restore() }
            tab.accountLoaded.value = true
        }
    }
    LaunchedEffect(player.historyRevision) {
        val revision = player.historyRevision
        if (tab.historyRevision != revision) {
            played = withContext(Dispatchers.IO) { library.playedSongs() }
            tab.historyRevision = revision
        }
    }
    LaunchedEffect(collection) {
        val selected = collection ?: return@LaunchedEffect
        collectionTracks = null
        collectionError = false
        try {
            collectionTracks = loadMusicCollection(selected).distinctBy { it.id }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            collectionError = true
        }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = player.open(uri)
            try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                recent = library.addRecent(RecentAudio(uri, name))
            } catch (_: SecurityException) {
                // Some document providers only grant access for the current session.
            }
        }
    }

    LaunchedEffect(refresh, vpnActive) {
        val request = refresh to vpnActive
        if (!tab.libraryLoaded) {
            val (cached, files) = withContext(Dispatchers.IO) { library.shelves() to library.recent() }
            shelves = cached
            recent = files
            tab.libraryLoaded = true
        }
        if (tab.homeRequest == request) return@LaunchedEffect
        if (tab.homeRequest == null && refresh == 0 && shelves.any { !it.publicChart } && library.isFresh()) {
            tab.homeRequest = request
            return@LaunchedEffect
        }
        feedBusy = true
        feedFailed = false
        try {
            coroutineScope {
                val backup = launch {
                    delay(850)
                    if (shelves.none { !it.publicChart } && (shelves.isEmpty() || refresh > 0 || !library.isFresh())) {
                        try {
                            val chart = loadPublicYouTubeChart()
                            if (chart != null && shelves.none { !it.publicChart }) {
                                shelves = listOf(chart)
                                withContext(Dispatchers.IO) { library.saveShelves(listOf(chart)) }
                            }
                        } catch (failure: CancellationException) {
                            throw failure
                        } catch (failure: Exception) {
                            android.util.Log.w("AnixTune", "Public music chart failed: ${failure.javaClass.simpleName}")
                        }
                    }
                }
                val loaded = try {
                    loadMusicShelves { chips ->
                        if (accountName == null) homeChips = chips.filter { it.endpoint?.params != null }
                    }
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    android.util.Log.w("AnixTune", "YouTube Music discovery failed: ${failure.javaClass.simpleName}")
                    emptyList()
                }
                if (loaded.isNotEmpty()) {
                    backup.cancelAndJoin()
                    shelves = loaded
                    withContext(Dispatchers.IO) { library.saveShelves(loaded) }
                } else {
                    backup.join()
                    feedFailed = shelves.isEmpty()
                }
            }
            tab.homeRequest = request
        } finally {
            feedBusy = false
        }
    }

    LaunchedEffect(accountName, selectedChip, refresh, vpnActive) {
        val request = Triple(accountName, selectedChip, refresh to vpnActive)
        if (tab.personalRequest == request) return@LaunchedEffect
        personalShelves = emptyList()
        personalizedError = false
        if (accountName == null && selectedChip == null) return@LaunchedEffect
        val params = selectedChip?.endpoint?.params
        try {
            val page = if (accountName == null) YouTube.anonymousHome(params).getOrThrow()
                else YouTube.personalizedHome(params).getOrThrow()
            if (selectedChip == null || !page.chips.isNullOrEmpty()) {
                homeChips = page.chips.orEmpty().filter { it.endpoint?.params != null }
            }
            if (accountName != null || selectedChip != null) {
                personalShelves = page.shelves()
                personalizedError = personalShelves.isEmpty()
            }
            tab.personalRequest = request
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            personalizedError = accountName != null || selectedChip != null
        }
    }

    LaunchedEffect(accountName, refresh, vpnActive) {
        val activeAccount = accountName ?: return@LaunchedEffect
        val request = Triple(activeAccount, refresh, vpnActive)
        if (tab.playlistRequest == request) return@LaunchedEffect
        playlistError = false
        try {
            cloudPlaylists = loadAccountPlaylists()
            tab.playlistRequest = request
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            playlistError = true
        }
    }

    fun search() {
        val term = query.trim()
        if (term.isEmpty() || loading) return
        searched = true
        loading = true
        onlineError = null
        tracks = emptyList()
        scope.launch {
            try {
                val result = searchOnlineMusic(term)
                tracks = result.songs
                onlineError = if (tracks.isEmpty()) "Треки не найдены." else result.source
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                android.util.Log.w("AnixTune", "YouTube Music search failed: ${failure.javaClass.simpleName}")
                tracks = (liked + played + shelves.flatMap { it.songs }).distinctBy { it.id }.filter { song ->
                    (song.title + " " + song.artists.joinToString { it.name }).contains(term, ignoreCase = true)
                }
                onlineError = if (tracks.isNotEmpty()) "Совпадения в сохранённых треках" else
                    "Поиск YouTube недоступен. Попробуй ещё раз."
            } finally {
                loading = false
            }
        }
    }

    fun play(song: SongItem) {
        onlineError = null
        val queue = when {
            searched -> tracks
            showLibrary -> (if (liked.any { it.id == song.id }) liked else played)
            else -> personalShelves.flatMap { it.songs } + shelves.flatMap { it.songs }
        }
        player.play(song, queue)
    }

    fun like(song: SongItem) { player.toggleLiked(song) }

    fun playNext(song: SongItem) {
        if (player.song?.id == song.id) return
        val idle = player.title.isBlank()
        player.playNext(song)
        scope.launch {
            queueMessage.currentSnackbarData?.dismiss()
            queueMessage.showSnackbar(if (idle) "Запускаем трек" else "Следующим · ${song.title}")
        }
    }

    Box(Modifier.fillMaxSize()) {
    PullToRefreshBox(isRefreshing = feedBusy, onRefresh = { refresh++ }, modifier = Modifier.fillMaxSize()
        .background(Brush.verticalGradient(0f to Lime.copy(alpha = .08f), .6f to Ink))) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
    item("controls") {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Surface(shape = RoundedCornerShape(15.dp), color = Lime, contentColor = Ink, modifier = Modifier.size(36.dp)) {
            Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.GraphicEq, null) }
        }
        Spacer(Modifier.width(9.dp))
        Text(if (showLibrary) "Медиатека" else "AnixTune", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        IconButton(onClick = {
            showSearch = !showSearch
            if (showSearch) showLibrary = false
            else { searched = false; query = ""; onlineError = null }
        }) {
            Icon(if (showSearch) Icons.Rounded.Close else Icons.Rounded.Search,
                if (showSearch) "Закрыть поиск" else "Открыть поиск")
        }
        IconButton(onClick = {
            showLibrary = !showLibrary
            showSearch = false
            searched = false
            query = ""
        }) {
            Icon(if (showLibrary) Icons.Rounded.Home else Icons.Rounded.LibraryMusic, if (showLibrary) "Главная" else "Медиатека")
        }
        IconButton(enabled = accountLoaded, onClick = { if (accountName == null) showLogin = true else showAccount = true }) {
            Icon(Icons.Rounded.AccountCircle, if (accountName == null) "Войти в Google" else "Аккаунт YouTube Music")
        }
        DeveloperMenu()
    }
    if (showSearch) SearchField(query, {
        query = it
        if (it.isBlank()) {
            searched = false
            onlineError = null
        }
    }, "Поиск в YouTube Music", !loading && resolving == null, ::search)
    if (searched) {
        TextButton(onClick = {
            searched = false
            query = ""
            onlineError = null
        }) { Text("К подборкам") }
    }
    player.error?.let {
        DetailRow("Ошибка воспроизведения", it, Icons.Rounded.ErrorOutline, Peach, onClick = openPlayer)
    }
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    onlineError?.let { Text(it, color = Muted) }
    }
    }
    if (searched) {
        items(tracks, key = { "search-${it.id}" }) { song ->
            LibrarySongRow(song, resolving, liked.any { it.id == song.id }, ::play, ::like, ::playNext)
        }
    } else if (showLibrary) {
        item("library-header") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (accountName == null) {
            DetailRow("Войти в Google", "Плейлисты из YouTube Music", Icons.Rounded.AccountCircle, Lime,
                onClick = if (accountLoaded) ({ showLogin = true }) else null)
        } else {
            Text("Плейлисты YouTube Music", style = MaterialTheme.typography.titleLarge)
            when {
                playlistError -> TextButton(onClick = { refresh++ }) { Text("Загрузить плейлисты ещё раз") }
                cloudPlaylists == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                cloudPlaylists.isNullOrEmpty() -> Text("В аккаунте нет доступных плейлистов.", color = Muted)
                else -> MusicShelfRow(MusicShelf("", emptyList(), collections = cloudPlaylists.orEmpty()),
                    resolving, ::play) { collection = it }
            }
        }
        Text("Понравившиеся треки", style = MaterialTheme.typography.titleLarge)
        if (liked.isEmpty()) Text("Здесь появятся треки, отмеченные сердечком.", color = Muted)
        }
        }
        items(liked, key = { "liked-${it.id}" }) { song ->
            LibrarySongRow(song, resolving, true, ::play, ::like, ::playNext)
        }
        if (played.isNotEmpty()) {
            item("history-header") { Text("Недавно слушали", style = MaterialTheme.typography.titleLarge) }
            items(played.take(8), key = { "played-${it.id}" }) { song ->
                LibrarySongRow(song, resolving, liked.any { it.id == song.id }, ::play, ::like, ::playNext)
            }
        }
        item("local-files") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("С устройства", style = MaterialTheme.typography.titleLarge)
        DetailRow("Выбрать аудио", "Открыть файл", Icons.Rounded.LibraryMusic, Lime,
            trailing = { Icon(Icons.Rounded.Add, null) }, onClick = { pick.launch(arrayOf("audio/*")) })
        recent.forEach { audio ->
            DetailRow(audio.name, "", Icons.Rounded.History, Lime, onClick = {
                player.open(audio.uri)
                recent = library.addRecent(audio)
            })
        }
        }
        }
    } else {
        val visibleShelves = personalShelves.ifEmpty { if (selectedChip == null) shelves else emptyList() }
        item("home-controls") {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (homeChips.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(homeChips) { chip ->
                FilterChip(selected = selectedChip == chip, onClick = {
                    selectedChip = if (selectedChip == chip) null else chip
                }, label = { Text(chip.title) })
            }
        }
        val quickPicks = (personalShelves.flatMap { it.songs } + played + visibleShelves.flatMap { it.songs } + liked)
            .distinctBy { it.id }.take(12)
        if (quickPicks.isNotEmpty() && selectedChip == null) {
            Text("Быстрый выбор", style = MaterialTheme.typography.headlineSmall)
            if (personalShelves.isEmpty() && played.isEmpty() && shelves.isNotEmpty() && shelves.all { it.publicChart }) {
                Text(shelves.first().title, color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            MusicQuickPicks(quickPicks, resolving, liked.map { it.id }.toSet(), { player.play(it, quickPicks) }, ::like)
        }
        if (selectedChip == null) {
            if (liked.isNotEmpty()) MusicShelfRow(MusicShelf("Быстрый доступ", liked.take(8)), resolving,
                { player.play(it, liked) }) {}
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = { pick.launch(arrayOf("audio/*")) }, label = { Text("С устройства") },
                    leadingIcon = { Icon(Icons.Rounded.FolderOpen, null) })
                AssistChip(onClick = { showLibrary = true }, label = { Text("Плейлисты") },
                    leadingIcon = { Icon(Icons.Rounded.QueueMusic, null) })
            }
            cloudPlaylists?.takeIf { it.isNotEmpty() }?.let { playlists ->
                MusicShelfRow(MusicShelf("Твои плейлисты YouTube", emptyList(), collections = playlists),
                    resolving, ::play) { collection = it }
            }
        }
        if (feedBusy && shelves.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (played.isNotEmpty() && selectedChip == null) {
            MusicShelfRow(MusicShelf("Продолжить слушать", played.take(8)), resolving, { player.play(it, played) }) {}
        }
        val favorites = liked.filter { song -> played.take(5).none { it.id == song.id } }
        if (favorites.isNotEmpty() && selectedChip == null) {
            MusicShelfRow(MusicShelf("Забытое избранное", favorites.take(12)), resolving,
                { player.play(it, favorites) }) {}
        }
        if (accountName != null && personalShelves.isNotEmpty()) {
            Text("Для тебя в YouTube Music", style = MaterialTheme.typography.headlineSmall)
        }
        if (personalizedError) TextButton(onClick = { refresh++ }) {
            Text("Загрузить рекомендации ещё раз")
        }
        }
        }
        items(visibleShelves.filterNot { it.publicChart }) { shelf ->
            MusicShelfRow(shelf, resolving, { player.play(it, shelf.songs) }) { collection = it }
        }
        if (feedFailed) item("feed-error") { Text("Подборки сейчас недоступны.", color = Muted) }
    }
    }
    }
    if (showLogin) MusicSignIn(account, close = { showLogin = false }) {
        accountName = it
        selectedChip = null
        cloudPlaylists = null
        showLogin = false
    }
    if (showAccount) AlertDialog(
        onDismissRequest = { showAccount = false },
        title = { Text(accountName.orEmpty()) },
        text = { Text("Аккаунт YouTube Music") },
        confirmButton = { TextButton(onClick = {
            account.disconnect()
            tab.personalRequest = null
            tab.playlistRequest = null
            accountName = null
            cloudPlaylists = null
            collection = null
            selectedChip = null
            homeChips = emptyList()
            personalShelves = emptyList()
            showAccount = false
        }) { Text("Выйти из аккаунта") } },
        dismissButton = { TextButton(onClick = { showAccount = false }) { Text("Закрыть") } },
    )
    collection?.let { active ->
        ModalBottomSheet(onDismissRequest = { collection = null }, containerColor = Ink) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 600.dp),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text(active.title, style = MaterialTheme.typography.headlineSmall)
                    if (collectionError) Text("Список треков недоступен.", color = Muted)
                    else if (collectionTracks == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else if (collectionTracks.isNullOrEmpty()) Text("В подборке нет доступных треков.", color = Muted)
                }
                items(collectionTracks.orEmpty(), key = { it.id }) { song ->
                    LibrarySongRow(song, resolving, liked.any { it.id == song.id }, {
                        player.play(it, collectionTracks.orEmpty())
                        collection = null
                    }, ::like, ::playNext)
                }
            }
        }
    }
    SnackbarHost(queueMessage, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun LibrarySongRow(song: SongItem, resolving: String?, liked: Boolean, play: (SongItem) -> Unit,
    like: (SongItem) -> Unit, next: (SongItem) -> Unit) {
    Surface(Modifier.fillMaxWidth(), color = Panel, shape = RoundedCornerShape(18.dp)) {
        Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).heightIn(min = 60.dp).clickable(enabled = resolving == null) { play(song) }
                    .padding(vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CatalogArtwork(song.thumbnail, Icons.Rounded.MusicNote, Lime, Modifier.size(45.dp))
                Column(Modifier.weight(1f)) {
                    Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                    if (song.artists.isNotEmpty()) Text(song.artists.joinToString { it.name },
                        maxLines = 1, overflow = TextOverflow.Ellipsis, color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                if (resolving == song.id) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            IconButton(onClick = { like(song) }) {
                Icon(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    if (liked) "Убрать из понравившихся" else "В понравившиеся", tint = if (liked) Lime else Muted)
            }
            IconButton(onClick = { next(song) }) {
                Icon(Icons.Rounded.PlaylistPlay, "Играть следующим", tint = Muted)
            }
        }
    }
}

internal fun trackTime(ms: Int): String {
    val seconds = ms / 1_000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
