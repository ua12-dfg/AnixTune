package app.anixtune

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal data class EpisodeOption(
    val id: Long, val name: String, val detail: String = "", val url: String? = null,
    val iframe: Boolean = false, val icon: String = "",
)

@Composable
internal fun EpisodeSelectors(
    voice: EpisodeOption?, source: EpisodeOption?, sourcesLoading: Boolean,
    openVoice: () -> Unit, openSource: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Selector("Озвучка", voice?.name ?: "Выбрать", Icons.Rounded.RecordVoiceOver,
            Modifier.weight(1f), openVoice)
        Selector("Плеер", source?.name ?: if (sourcesLoading) "Загрузка…" else "Выбрать",
            Icons.Rounded.OndemandVideo, Modifier.weight(1f), openSource)
    }
}

@Composable
private fun Selector(label: String, value: String, icon: ImageVector, modifier: Modifier, select: () -> Unit) {
    Surface(onClick = select, modifier = modifier, color = Panel, shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(horizontal = 11.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Icon(icon, null, Modifier.size(16.dp), tint = Peach)
                Text(label, color = Muted, style = MaterialTheme.typography.labelMedium)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(value, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp), tint = Peach)
            }
        }
    }
}

@Composable
internal fun EpisodeChoices(
    heading: String, options: List<EpisodeOption>?, selected: EpisodeOption?,
    failed: Boolean, icon: ImageVector, retry: () -> Unit, close: () -> Unit, pick: (EpisodeOption) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val visible = options.orEmpty().filter { it.name.contains(query.trim(), ignoreCase = true) }
    AlertDialog(
        onDismissRequest = close, title = { Text(heading) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (options.orEmpty().size > 7) {
                    OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text("Название") }, leadingIcon = { Icon(Icons.Rounded.Search, null) })
                }
                when {
                    failed -> TextButton(onClick = retry) { Text("Повторить загрузку") }
                    options == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    visible.isEmpty() -> Text("Доступных вариантов нет.", color = Muted)
                    else -> LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        items(visible, key = { it.id }) { option ->
                            val active = option.id == selected?.id
                            Surface(onClick = { pick(option) }, shape = RoundedCornerShape(16.dp),
                                color = if (active) Peach.copy(alpha = .17f) else Ink) {
                                Row(Modifier.fillMaxWidth().padding(10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    CatalogArtwork(option.icon, icon, Peach, Modifier.size(34.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(option.name, style = MaterialTheme.typography.titleSmall)
                                        if (option.detail.isNotBlank()) Text(option.detail, color = Muted,
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                    if (active) Icon(Icons.Rounded.Check, "Выбрано", tint = Peach)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Закрыть") } },
    )
}

@Composable
internal fun EpisodeGrid(
    episodes: List<EpisodeOption>?, current: Long?, status: String?, retry: (() -> Unit)?,
    modifier: Modifier = Modifier, open: (EpisodeOption) -> Unit,
) {
    var number by remember { mutableStateOf("") }
    val keyboard = LocalSoftwareKeyboardController.current
    val shown = episodes.orEmpty().filter { number.isBlank() || it.id.toString().startsWith(number) }
    LazyVerticalGrid(GridCells.Adaptive(61.dp), modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!episodes.isNullOrEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text("Доступно: ${episodes.size}", Modifier.padding(top = 3.dp), color = Muted,
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (status != null || episodes == null || episodes.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    when {
                        status != null -> Text(status, color = Muted)
                        episodes == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        else -> Text("Для этого плеера пока нет серий.", color = Muted)
                    }
                    if (retry != null) TextButton(onClick = retry) { Text("Повторить") }
                }
            }
        }
        if (episodes.orEmpty().size >= 20) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                OutlinedTextField(number, { number = it.filter(Char::isDigit) }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Номер серии") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = RoundedCornerShape(20.dp),
                    trailingIcon = if (number.isEmpty()) null else {
                        { IconButton(onClick = { number = "" }) { Icon(Icons.Rounded.Close, "Очистить номер") } }
                    })
            }
        }
        if (episodes.orEmpty().isNotEmpty() && shown.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) { Text("Серии с таким номером нет.", color = Muted) }
        }
        items(shown, key = { it.id }) { episode ->
            val active = current == episode.id
            Surface(onClick = { keyboard?.hide(); open(episode) }, shape = RoundedCornerShape(17.dp),
                modifier = Modifier.heightIn(min = 51.dp).semantics { contentDescription = episode.name },
                color = if (active) Peach else Panel, contentColor = if (active) Ink else White) {
                Box(Modifier.padding(5.dp), contentAlignment = Alignment.Center) {
                    Text(if (episode.id > 0) episode.id.toString() else episode.name,
                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
