package app.anixtune

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun AnimeDetailHeader(
    release: AnimeRelease, facts: List<String>, progress: WatchProgress?,
    watch: () -> Unit, resume: () -> Unit,
) {
    Surface(shape = RoundedCornerShape(29.dp), color = Panel) {
        Box(Modifier.fillMaxWidth().heightIn(min = 228.dp)) {
            Box(Modifier.matchParentSize(), contentAlignment = Alignment.CenterEnd) {
                CatalogArtwork(release.poster, Icons.Rounded.Movie, Peach, Modifier.fillMaxWidth(.47f).fillMaxHeight())
            }
            Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                0f to Panel, .5f to Panel, .72f to Panel.copy(alpha = .3f), 1f to Panel.copy(alpha = .10f),
            )))
            Column(Modifier.align(Alignment.CenterStart).fillMaxWidth(.72f).padding(horizontal = 16.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Text(release.title, style = MaterialTheme.typography.headlineSmall, maxLines = 5,
                    overflow = TextOverflow.Ellipsis)
                if (release.subtitle.isNotBlank()) Text(release.subtitle, style = MaterialTheme.typography.bodyMedium,
                    color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (release.episodes > 0) Text(
                    if (release.totalEpisodes > 0) "Серий: ${release.episodes} из ${release.totalEpisodes}"
                    else "Серий: ${release.episodes}", color = Peach, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
    if (facts.isNotEmpty()) Text(facts.joinToString(" · "), color = Muted, style = MaterialTheme.typography.bodyMedium)
    if (progress == null) {
        Button(onClick = watch, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
            Icon(Icons.Rounded.PlayArrow, null)
            Spacer(Modifier.width(7.dp))
            Text("Выбрать серию")
        }
    } else {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = resume, modifier = Modifier.weight(1f).heightIn(min = 50.dp)) {
                Icon(Icons.Rounded.PlayArrow, null)
                Spacer(Modifier.width(5.dp))
                Text("Продолжить", maxLines = 1)
            }
            FilledTonalButton(onClick = watch, modifier = Modifier.weight(1f).heightIn(min = 50.dp)) {
                Text("Серии", maxLines = 1)
            }
        }
        Text(listOf(progress.episodeName, progress.voiceName, progress.sourceName,
            trackTime(progress.positionMs).takeIf { progress.positionMs > 0 }.orEmpty())
            .filter(String::isNotBlank).joinToString(" · "), color = Muted,
            style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

