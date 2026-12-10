package app.anixtune

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun AnimePlayerControls(
    positionMs: Int, durationMs: Int, playing: Boolean, enabled: Boolean,
    toggle: () -> Unit, seek: (Int) -> Unit, expanded: Boolean, toggleExpanded: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var pendingSeek by remember { mutableStateOf<Float?>(null) }
    val duration = durationMs.coerceAtLeast(1)
    val displayed = pendingSeek?.let { (it * duration).toInt() } ?: positionMs
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Slider(
            value = pendingSeek ?: (positionMs.toFloat() / duration).coerceIn(0f, 1f),
            onValueChange = { pendingSeek = it },
            onValueChangeFinished = {
                pendingSeek?.let { seek((it * duration).toInt()) }
                pendingSeek = null
            },
            enabled = enabled && durationMs > 0,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Позиция видео" },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(trackTime(displayed), style = MaterialTheme.typography.labelMedium, color = Muted)
            Text(if (durationMs > 0) trackTime(durationMs) else "—", style = MaterialTheme.typography.labelMedium,
                color = Muted)
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalIconButton(onClick = { seek((positionMs - 10_000).coerceAtLeast(0)) }, enabled = enabled) {
                Icon(Icons.Rounded.Replay10, "Назад на 10 секунд")
            }
            FilledIconButton(onClick = toggle, modifier = Modifier.size(58.dp), enabled = enabled) {
                Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    if (playing) "Пауза видео" else "Воспроизвести видео")
            }
            FilledTonalIconButton(
                onClick = { seek((positionMs + 10_000).coerceAtMost(duration)) },
                enabled = enabled && durationMs > 0,
            ) {
                Icon(Icons.Rounded.Forward10, "Вперёд на 10 секунд")
            }
            IconButton(onClick = toggleExpanded) {
                Icon(if (expanded) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen,
                    if (expanded) "Выйти из полноэкранного режима" else "На весь экран")
            }
        }
    }
}
