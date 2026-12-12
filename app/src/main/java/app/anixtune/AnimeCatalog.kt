package app.anixtune

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun AnimeSearchToolbar(
    query: String, change: (String) -> Unit, saved: Boolean, loading: Boolean,
    search: () -> Unit, back: () -> Unit, openSaved: () -> Unit, openCalendar: () -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val submit = { keyboard?.hide(); search() }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (saved) {
            IconButton(onClick = back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "К ленте") }
            Text("Мой список", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
        } else {
            TextField(
                value = query, onValueChange = change, modifier = Modifier.weight(1f),
                singleLine = true, shape = RoundedCornerShape(28.dp),
                placeholder = { Text("Поиск аниме") },
                leadingIcon = {
                    IconButton(onClick = submit, enabled = !loading && query.isNotBlank()) {
                        Icon(Icons.Rounded.Search, "Поиск", tint = if (loading) Muted else Peach)
                    }
                },
                trailingIcon = if (query.isEmpty()) null else {
                    { IconButton(onClick = { change("") }) { Icon(Icons.Rounded.Close, "Очистить поиск") } }
                },
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Panel, unfocusedContainerColor = Panel,
                    focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    if (!loading && query.isNotBlank()) submit()
                }),
            )
            IconButton(onClick = openSaved) { Icon(Icons.Rounded.BookmarkBorder, "Мой список") }
        }
        IconButton(onClick = openCalendar) { Icon(Icons.Rounded.CalendarMonth, "Календарь серий") }
        DeveloperMenu()
    }
}

@Composable
internal fun AnimeFeedTabs(
    order: RecommendationOrder, discussing: Boolean, selectOrder: (RecommendationOrder) -> Unit, discuss: () -> Unit,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(RecommendationOrder.entries) { mode ->
            AnimeFilter(mode.label, !discussing && mode == order) { selectOrder(mode) }
        }
        item { AnimeFilter("Обсуждают", discussing, discuss) }
    }
}

@Composable
private fun AnimeFilter(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(selected = selected, onClick = onClick, shape = RoundedCornerShape(50),
        color = if (selected) Peach else Panel, contentColor = if (selected) Ink else Muted) {
        Text(label, Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

@Composable
internal fun AnimeShortcuts(openCollections: () -> Unit, random: () -> Unit, busy: Boolean) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AnimeShortcut("Подборки", Icons.Rounded.Collections, Modifier.weight(1f), onClick = openCollections)
        AnimeShortcut(if (busy) "Ищем…" else "Случайное", Icons.Rounded.Casino, Modifier.weight(1f), !busy, random)
    }
}

@Composable
private fun AnimeShortcut(label: String, icon: ImageVector, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Surface(onClick = onClick, enabled = enabled, modifier = modifier, shape = RoundedCornerShape(18.dp), color = Panel) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(icon, null, tint = Peach, modifier = Modifier.size(20.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun AnimeFeature(item: AnimeRecommendation, open: () -> Unit) {
    val release = item.release
    Surface(onClick = open, shape = RoundedCornerShape(28.dp), color = Panel) {
        Box(Modifier.fillMaxWidth().height(176.dp)) {
            CatalogArtwork(release.poster, Icons.Rounded.Movie, Peach,
                Modifier.align(Alignment.CenterEnd).fillMaxWidth(.48f).fillMaxHeight())
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                0f to Panel, .54f to Panel, .75f to Panel.copy(alpha = .2f),
                1f to Panel.copy(alpha = .10f),
            )))
            Column(Modifier.align(Alignment.CenterStart).fillMaxWidth(.68f).padding(start = 16.dp, end = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(item.reason, color = Peach, style = MaterialTheme.typography.labelMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(release.title, style = MaterialTheme.typography.titleLarge, maxLines = 3,
                    overflow = TextOverflow.Ellipsis)
                Text(listOf(release.year, release.genres.firstOrNull().orEmpty()).filter(String::isNotBlank).joinToString(" · "),
                    color = Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Подробнее", style = MaterialTheme.typography.labelLarge, color = Peach)
                    Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, Modifier.size(16.dp), tint = Peach)
                }
            }
        }
    }
}

@Composable
internal fun AnimePosterCard(item: AnimeRecommendation, open: () -> Unit) {
    val release = item.release
    Surface(onClick = open, color = Panel, shape = RoundedCornerShape(19.dp), modifier = Modifier.fillMaxWidth()) {
        Column {
            CatalogArtwork(release.poster, Icons.Rounded.Movie, Peach, Modifier.fillMaxWidth().aspectRatio(.76f))
            Column(Modifier.padding(start = 9.dp, end = 9.dp, top = 8.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(release.title, style = MaterialTheme.typography.labelLarge, maxLines = 2, minLines = 2,
                    overflow = TextOverflow.Ellipsis)
                val subtitle = item.reason.takeIf { it.startsWith("Премьера") }?.removePrefix("Премьера · ")
                    ?: listOf(release.year, release.genres.firstOrNull().orEmpty())
                        .filter(String::isNotBlank).joinToString(" · ")
                Text(subtitle, color = if (item.reason.startsWith("Премьера")) Peach else Muted,
                    style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun AnimeResumeCard(last: WatchProgress, poster: String, onClick: () -> Unit) {
    Surface(onClick = onClick, color = Peach, contentColor = Ink, shape = RoundedCornerShape(23.dp)) {
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp)) {
            if (poster.isNotBlank()) CatalogArtwork(poster, Icons.Rounded.Movie, Ink, Modifier.size(46.dp, 62.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("Продолжить просмотр", style = MaterialTheme.typography.labelMedium)
                Text(last.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(last.episodeName, last.voiceName, trackTime(last.positionMs).takeIf { last.positionMs > 0 })
                    .filter(String::isNotBlank).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Rounded.PlayCircleFilled, null, Modifier.size(38.dp))
        }
    }
}
