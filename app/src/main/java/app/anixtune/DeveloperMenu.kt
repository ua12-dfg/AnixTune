package app.anixtune

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private const val PROFILE = "https://github.com/ua12-dfg"
private const val AVATAR = "https://avatars.githubusercontent.com/u/192869633?v=4&s=96"

@Composable
internal fun DeveloperMenu() {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var about by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Меню") }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("О разработчиках") }, onClick = { menu = false; about = true },
                leadingIcon = { Icon(Icons.Rounded.Info, null) })
        }
    }
    if (about) AlertDialog(
        onDismissRequest = { about = false },
        title = { Text("О разработчиках") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                DetailRow("astrum", "@ua12-dfg · GitHub", Icons.Rounded.Person, Lavender,
                    onClick = { context.openWeb(PROFILE) },
                    leading = {
                        CatalogArtwork(AVATAR, Icons.Rounded.Person, Lavender, Modifier.size(44.dp).clip(CircleShape))
                    },
                    trailing = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Открыть GitHub astrum") })
                DetailRow("Codex", "Помощь в разработке", Icons.Rounded.Code, Lavender)
            }
        },
        confirmButton = { TextButton(onClick = { about = false }) { Text("Закрыть") } },
    )
}
