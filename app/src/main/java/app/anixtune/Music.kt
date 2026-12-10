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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import moe.rukamori.archivetune.innertube.YouTube
import moe.rukamori.archivetune.innertube.models.SongItem
import moe.rukamori.archivetune.innertube.pages.HomePage
import moe.rukamori.archivetune.morideobfuscator.youtubei.YoutubeiFailureKind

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
                    Icon(Icons.Rounded.GraphicEq, null, tint = Lime)
                    Column {
                        Text(player.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall)
                        Text(if (player.playing) "Воспроизводится" else "На паузе",
                            color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                FilledIconButton(
                    onClick = player::toggle,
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
internal fun MusicScreen(player: LocalPlayer) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val library = remember(context) { MusicLibrary(context) }
    val account = remember(context) { MusicAccount(context) }
    var accountName by remember(account) { mutableStateOf(account.restore()) }
    var showAccount by remember { mutableStateOf(false) }
    var showLogin by remember { mutableStateOf(false) }
    var homeChips by remember { mutableStateOf(emptyList<HomePage.Chip>()) }
    var selectedChip by remember { mutableStateOf<HomePage.Chip?>(null) }
    var personalShelves by remember { mutableStateOf(emptyList<MusicShelf>()) }
    var personalizedError by remember { mutableStateOf(false) }
    var cloudPlaylists by remember { mutableStateOf<List<MusicCollection>?>(null) }
    var playlistError by remember { mutableStateOf(false) }
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var searched by remember { mutableStateOf(false) }
    var tracks by remember { mutableStateOf(emptyList<SongItem>()) }
    var loading by remember { mutableStateOf(false) }
    var resolving by remember { mutableStateOf<String?>(null) }
    var onlineError by remember { mutableStateOf<String?>(null) }
    var failedSong by remember { mutableStateOf<SongItem?>(null) }
    var streamRequest by remember { mutableStateOf<Job?>(null) }
    var shelves by remember { mutableStateOf(library.shelves()) }
    var recent by remember { mutableStateOf(library.recent()) }
    var liked by remember { mutableStateOf(library.likedSongs()) }
    val played = remember(player.historyRevision) { library.playedSongs() }
    var showLibrary by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var showSearch by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var collection by remember { mutableStateOf<MusicCollection?>(null) }
    var collectionTracks by remember { mutableStateOf<List<SongItem>?>(null) }
    var collectionError by remember { mutableStateOf(false) }
    var feedBusy by remember { mutableStateOf(false) }
    var feedFailed by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val tunnel by TunnelService.state.collectAsState()
    val vpnActive = tunnel == TunnelState.Running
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
            streamRequest?.cancel()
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
        if (refresh == 0 && shelves.any { !it.publicChart } && library.isFresh()) return@LaunchedEffect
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
                                library.saveShelves(shelves)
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
                    backup.cancel()
                    shelves = loaded
                    library.saveShelves(loaded)
                } else {
                    backup.join()
                    feedFailed = shelves.isEmpty()
                }
            }
        } finally {
            feedBusy = false
        }
    }

    LaunchedEffect(accountName, selectedChip, refresh, vpnActive) {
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
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            personalizedError = accountName != null || selectedChip != null
        }
    }

    LaunchedEffect(accountName, refresh, vpnActive) {
        if (accountName == null) return@LaunchedEffect
        playlistError = false
        try {
            cloudPlaylists = loadAccountPlaylists()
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
        if (resolving != null) return
        resolving = song.id
        onlineError = null
        failedSong = null
        streamRequest = scope.launch {
            try {
                val started = withTimeoutOrNull(48_000) {
                    player.candidateStreams(song.id).firstOrNull { stream -> player.tryStream(song, stream) } != null
                } ?: false
                if (!started) {
                    failedSong = song
                    onlineError = "Не удалось запустить аудио YouTube Music."
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                failedSong = song
                onlineError = when ((failure as? MusicStreamFailure)?.reason) {
                    YoutubeiFailureKind.NETWORK, YoutubeiFailureKind.TIMEOUT -> "Не удалось подключиться к серверу аудио YouTube Music."
                    YoutubeiFailureKind.LOGIN_REQUIRED -> "YouTube Music запросил вход для этого трека."
                    YoutubeiFailureKind.NO_FORMAT, YoutubeiFailureKind.UNAVAILABLE ->
                        "YouTube Music не предоставил аудиодорожку для этого трека."
                    else -> "Не удалось запустить аудио YouTube Music."
                }
            } finally {
                resolving = null
            }
        }
    }

    fun like(song: SongItem) { liked = library.toggleLiked(song) }

    PullToRefreshBox(isRefreshing = feedBusy, onRefresh = { refresh++ }, modifier = Modifier.fillMaxSize()
        .background(Brush.verticalGradient(0f to Lime.copy(alpha = .08f), .6f to Ink))) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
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
        IconButton(onClick = { if (accountName == null) showLogin = true else showAccount = true }) {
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
    player.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (player.duration > 0) {
        DetailRow(
            player.title,
            listOf(player.source, "${trackTime(player.position)} / ${trackTime(player.duration)}")
                .filter(String::isNotBlank).joinToString(" · "),
            Icons.Rounded.Headphones, Lime,
            trailing = {
                FilledIconButton(onClick = player::toggle) {
                    Icon(
                        if (player.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        if (player.playing) "Пауза" else "Воспроизвести",
                    )
                }
            },
        )
        Slider(
            value = player.position.coerceAtMost(player.duration).toFloat(),
            onValueChange = { player.seek(it.toInt()) },
            valueRange = 0f..player.duration.toFloat(),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
        )
    }
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    onlineError?.let { Text(it, color = Muted) }
    (failedSong ?: player.failedStream)?.let { song ->
        TextButton(onClick = { play(song) }, enabled = resolving == null) { Text("Повторить трек") }
    }
    if (searched) {
        for (song in tracks) {
            LibrarySongRow(song, resolving, liked.any { it.id == song.id }, ::play, ::like)
        }
    } else if (showLibrary) {
        if (accountName == null) {
            DetailRow("Войти в Google", "Плейлисты из YouTube Music", Icons.Rounded.AccountCircle, Lime,
                onClick = { showLogin = true })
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
        for (song in liked) LibrarySongRow(song, resolving, true, ::play, ::like)
        if (played.isNotEmpty()) {
            Text("Недавно слушали", style = MaterialTheme.typography.titleLarge)
            for (song in played.take(8)) LibrarySongRow(song, resolving, liked.any { it.id == song.id }, ::play, ::like)
        }
        Text("С устройства", style = MaterialTheme.typography.titleLarge)
        DetailRow("Выбрать аудио", "Открыть файл", Icons.Rounded.LibraryMusic, Lime,
            trailing = { Icon(Icons.Rounded.Add, null) }, onClick = { pick.launch(arrayOf("audio/*")) })
        recent.forEach { audio ->
            DetailRow(audio.name, "", Icons.Rounded.History, Lime, onClick = {
                streamRequest?.cancel()
                player.open(audio.uri)
                recent = library.addRecent(audio)
            })
        }
    } else {
        if (homeChips.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(homeChips) { chip ->
                FilterChip(selected = selectedChip == chip, onClick = {
                    selectedChip = if (selectedChip == chip) null else chip
                }, label = { Text(chip.title) })
            }
        }
        val visibleShelves = personalShelves.ifEmpty { if (selectedChip == null) shelves else emptyList() }
        val quickPicks = (personalShelves.flatMap { it.songs } + played + visibleShelves.flatMap { it.songs } + liked)
            .distinctBy { it.id }.take(12)
        if (quickPicks.isNotEmpty() && selectedChip == null) {
            Text("Быстрый выбор", style = MaterialTheme.typography.headlineSmall)
            if (personalShelves.isEmpty() && played.isEmpty() && shelves.isNotEmpty() && shelves.all { it.publicChart }) {
                Text(shelves.first().title, color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            MusicQuickPicks(quickPicks, resolving, liked.map { it.id }.toSet(), ::play, ::like)
        }
        if (selectedChip == null) {
            if (liked.isNotEmpty()) MusicShelfRow(MusicShelf("Быстрый доступ", liked.take(8)), resolving, ::play) {}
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
            MusicShelfRow(MusicShelf("Продолжить слушать", played.take(8)), resolving, ::play) {}
        }
        val favorites = liked.filter { song -> played.take(5).none { it.id == song.id } }
        if (favorites.isNotEmpty() && selectedChip == null) {
            MusicShelfRow(MusicShelf("Забытое избранное", favorites.take(12)), resolving, ::play) {}
        }
        if (accountName != null && personalShelves.isNotEmpty()) {
            Text("Для тебя в YouTube Music", style = MaterialTheme.typography.headlineSmall)
        }
        if (personalizedError) TextButton(onClick = { refresh++ }) {
            Text("Загрузить рекомендации ещё раз")
        }
        visibleShelves.filterNot { it.publicChart }.forEach { MusicShelfRow(it, resolving, ::play) { collection = it } }
        if (feedFailed) Text("Подборки сейчас недоступны.", color = Muted)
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
                        collection = null
                        play(it)
                    }, ::like)
                }
            }
        }
    }
}

@Composable
private fun LibrarySongRow(song: SongItem, resolving: String?, liked: Boolean, play: (SongItem) -> Unit, like: (SongItem) -> Unit) {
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
        }
    }
}

internal fun trackTime(ms: Int): String {
    val seconds = ms / 1_000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
