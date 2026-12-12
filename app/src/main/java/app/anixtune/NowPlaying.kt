package app.anixtune

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import moe.rukamori.archivetune.innertube.YouTube
import moe.rukamori.archivetune.innertube.models.WatchEndpoint

private enum class PlayerSheet { Queue, Lyrics }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NowPlaying(player: LocalPlayer, close: () -> Unit) {
    val song = player.song
    var sheet by remember { mutableStateOf<PlayerSheet?>(null) }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
      CompositionLocalProvider(LocalContentColor provides White) {
        BoxWithConstraints(
            Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF353C2B), Ink, Ink)))
                .safeDrawingPadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            val coverSize = minOf(maxWidth - 40.dp, maxHeight * .42f, 340.dp).coerceAtLeast(92.dp)
            Column(
                Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = close) { Icon(Icons.Rounded.ExpandMore, "Свернуть плеер") }
                    Text("Сейчас играет", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    if (song != null) {
                        val liked = player.liked.any { it.id == song.id }
                        IconToggleButton(liked, { player.toggleLiked(song) }) {
                            Icon(if (liked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                if (liked) "Убрать из понравившихся" else "В понравившиеся",
                                tint = if (liked) Lime else White)
                        }
                    }
                }
                CatalogArtwork(song?.thumbnail.orEmpty(), Icons.Rounded.MusicNote, Lime,
                    Modifier.align(Alignment.CenterHorizontally).size(coverSize).clip(RoundedCornerShape(34.dp)),
                    placeholderSize = 68.dp, large = true)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(player.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2,
                        overflow = TextOverflow.Ellipsis)
                    if (player.source.isNotBlank()) Text(player.source, color = Muted, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                }
                TrackProgress(player)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly) {
                    IconToggleButton(player.shuffle, { player.toggleShuffle() }, enabled = player.queue.size > 1) {
                        Icon(Icons.Rounded.Shuffle, "Перемешать очередь", tint = if (player.shuffle) Lime else Muted)
                    }
                    IconButton(onClick = player::previous, enabled = player.queueIndex > 0 || player.position > 0) {
                        Icon(Icons.Rounded.SkipPrevious, "Предыдущий трек", Modifier.size(32.dp))
                    }
                    FilledIconButton(
                        onClick = { if (player.error != null && song != null) player.playAt(player.queueIndex) else player.toggle() },
                        enabled = player.ready || player.error != null && song != null,
                        modifier = Modifier.size(width = 84.dp, height = 60.dp),
                        shape = RoundedCornerShape(if (player.playing) 20.dp else 30.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = Lime, contentColor = Ink),
                    ) {
                        when {
                            player.resolving != null || !player.ready && player.error == null ->
                                CircularProgressIndicator(Modifier.size(24.dp), color = Lime, strokeWidth = 2.dp)
                            player.error != null -> Icon(Icons.Rounded.Refresh, "Повторить трек")
                            player.playing -> Icon(Icons.Rounded.Pause, "Пауза", Modifier.size(34.dp))
                            else -> Icon(Icons.Rounded.PlayArrow, "Воспроизвести", Modifier.size(36.dp))
                        }
                    }
                    IconButton(onClick = player::next, enabled = player.canNext) {
                        Icon(Icons.Rounded.SkipNext, "Следующий трек", Modifier.size(32.dp))
                    }
                    IconButton(onClick = player::cycleRepeat) {
                        val repeat = player.repeat
                        val label = when (repeat) {
                            TrackRepeat.Off -> "Повтор выключен"
                            TrackRepeat.All -> "Повтор очереди"
                            TrackRepeat.One -> "Повтор трека"
                        }
                        Icon(if (repeat == TrackRepeat.One) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                            label, tint = if (repeat == TrackRepeat.Off) Muted else Lime)
                    }
                }
                player.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ sheet = PlayerSheet.Queue }, Modifier.weight(1f), enabled = player.queue.isNotEmpty()) {
                        Icon(Icons.AutoMirrored.Rounded.QueueMusic, null)
                        Spacer(Modifier.width(6.dp))
                        Text("Очередь")
                    }
                    FilledTonalButton({ sheet = PlayerSheet.Lyrics }, Modifier.weight(1f), enabled = song != null) {
                        Icon(Icons.Rounded.Lyrics, null)
                        Spacer(Modifier.width(6.dp))
                        Text("Текст")
                    }
                }
                PlaybackOptions(player)
            }
        }
        sheet?.let { active ->
            ModalBottomSheet(onDismissRequest = { sheet = null }, containerColor = Panel) {
                when (active) {
                    PlayerSheet.Queue -> TrackQueue(player)
                    PlayerSheet.Lyrics -> TrackLyrics(player)
                }
            }
        }
      }
    }
}

@Composable
private fun PlaybackOptions(player: LocalPlayer) {
    var speedMenu by remember { mutableStateOf(false) }
    var timerMenu by remember { mutableStateOf(false) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box {
            AssistChip(onClick = { speedMenu = true }, label = { Text("×${player.speed}") },
                leadingIcon = { Icon(Icons.Rounded.Speed, "Скорость") })
            DropdownMenu(expanded = speedMenu, onDismissRequest = { speedMenu = false }) {
                for (speed in listOf(.75f, 1f, 1.25f, 1.5f, 2f)) {
                    DropdownMenuItem(text = { Text("×$speed") }, onClick = {
                        player.changeSpeed(speed)
                        speedMenu = false
                    })
                }
            }
        }
        Box {
            AssistChip(onClick = { timerMenu = true },
                label = { Text(if (player.sleepMinutes > 0) "Сон · ${player.sleepMinutes} мин" else "Таймер сна") },
                leadingIcon = { Icon(Icons.Rounded.Bedtime, null) })
            DropdownMenu(expanded = timerMenu, onDismissRequest = { timerMenu = false }) {
                for (minutes in listOf(15, 30, 45, 60, 0)) {
                    DropdownMenuItem(text = { Text(if (minutes == 0) "Выключить" else "$minutes мин") }, onClick = {
                        player.sleepAfter(minutes)
                        timerMenu = false
                    })
                }
            }
        }
    }
}

@Composable
private fun TrackProgress(player: LocalPlayer) {
    var target by remember(player.song?.id, player.duration) { mutableStateOf<Int?>(null) }
    val position = target ?: player.position
    val duration = player.duration
    Column {
        Slider(
            modifier = Modifier.fillMaxWidth(),
            value = position.coerceIn(0, duration).toFloat(),
            valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
            enabled = duration > 0,
            onValueChange = { target = it.toInt() },
            onValueChangeFinished = { target?.let(player::seek); target = null },
            colors = SliderDefaults.colors(thumbColor = Lime, activeTrackColor = Lime),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(trackTime(position), color = Muted, style = MaterialTheme.typography.labelMedium)
            Text(trackTime(duration), color = Muted, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun TrackQueue(player: LocalPlayer) {
    val state = rememberLazyListState(initialFirstVisibleItemIndex = player.queueIndex.coerceAtLeast(0))
    Text("Очередь · ${player.queue.size}", style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp))
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp), state = state, contentPadding = PaddingValues(bottom = 20.dp)) {
        itemsIndexed(player.queue, key = { _, song -> song.id }) { index, song ->
            val selected = index == player.queueIndex
            ListItem(
                modifier = Modifier.clickable { player.playAt(index) },
                headlineContent = { Text(song.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                supportingContent = { Text(song.artists.joinToString { it.name }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingContent = { CatalogArtwork(song.thumbnail, Icons.Rounded.MusicNote, Lime, Modifier.size(42.dp)) },
                trailingContent = { if (selected) Icon(Icons.Rounded.GraphicEq, "Текущий трек", tint = Lime) },
                colors = ListItemDefaults.colors(containerColor = if (selected) Lime.copy(alpha = .12f) else Panel),
            )
        }
    }
}

private data class Lyric(val time: Int?, val text: String)
private val lyricTime = Regex("^\\[(\\d{1,4}):(\\d{2})[.:](\\d{1,3})]\\s*(.*)$")

@Composable
private fun TrackLyrics(player: LocalPlayer) {
    val id = player.song?.id
    var lyrics by remember(id) { mutableStateOf<List<Lyric>?>(null) }
    LaunchedEffect(id) {
        if (id == null) return@LaunchedEffect
        val text = withTimeoutOrNull(12_000) {
            try {
                val endpoint = YouTube.next(WatchEndpoint(videoId = id), followAutomixPreview = false)
                    .getOrThrow().lyricsEndpoint ?: return@withTimeoutOrNull null
                YouTube.lyrics(endpoint).getOrThrow()
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                null
            }
        }
        lyrics = text.orEmpty().lineSequence().filter(String::isNotBlank).map { line ->
            val parts = lyricTime.matchEntire(line)?.groupValues
            if (parts == null) Lyric(null, line)
            else Lyric(parts[1].toInt() * 60_000 + parts[2].toInt() * 1_000 +
                parts[3].padEnd(3, '0').toInt(), parts[4])
        }.toList()
    }
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Текст песни", style = MaterialTheme.typography.titleLarge)
        val lines = lyrics
        when {
            lines == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            lines.isEmpty() -> Text("Текст для этого трека недоступен.", color = Muted)
            else -> {
                val list = rememberLazyListState()
                val active = lines.indexOfLast { it.time != null && it.time <= player.position }
                LaunchedEffect(active) { if (active >= 0) list.animateScrollToItem((active - 1).coerceAtLeast(0)) }
                LazyColumn(Modifier.heightIn(max = 380.dp), state = list,
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    itemsIndexed(lines) { index, line ->
                        Text(line.text, style = MaterialTheme.typography.titleMedium,
                            color = if (index == active) Lime else White)
                    }
                }
            }
        }
    }
}
