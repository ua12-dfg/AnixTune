package app.anixtune

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import moe.rukamori.archivetune.innertube.NetworkGatekeeperControl
import moe.rukamori.archivetune.innertube.YouTube

internal val Ink = Color(0xFF15131D)
internal val Panel = Color(0xFF23202F)
internal val Muted = Color(0xFFC9C0D4)
internal val Lavender = Color(0xFFD8C5FF)
internal val Lime = Color(0xFFE0F3A6)
internal val Peach = Color(0xFFFFCFBD)
internal val White = Color(0xFFF9F2FF)

private enum class Section(val label: String, val icon: ImageVector, val tone: Color) {
    Vpn("VPN", Icons.Rounded.Shield, Lavender),
    Music("Музыка", Icons.Rounded.GraphicEq, Lime),
    Anime("Аниме", Icons.Rounded.Movie, Peach),
}

class MainActivity : ComponentActivity() {
    private lateinit var playback: LocalPlayer

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NetworkGatekeeperControl.allowConnections()
        YouTube.dns = musicDns
        val transparent = android.graphics.Color.TRANSPARENT
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(transparent),
            navigationBarStyle = SystemBarStyle.dark(transparent),
        )
        playback = LocalPlayer(applicationContext)
        setContent { AnixTune(playback) }
    }

    override fun onDestroy() {
        playback.close()
        super.onDestroy()
    }
}

@Composable
private fun AnixTune(playback: LocalPlayer) {
    var section by rememberSaveable { mutableStateOf(Section.Music) }
    val sectionState = rememberSaveableStateHolder()
    val accent by animateColorAsState(section.tone, label = "Акцент раздела")
    LaunchedEffect(playback.playing) {
        while (playback.playing) {
            playback.refresh()
            delay(300)
        }
    }
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = accent, onPrimary = Ink, background = Ink, onBackground = White,
            surface = Panel, onSurface = White, onSurfaceVariant = Muted,
            surfaceContainer = Panel, outline = Color(0xFF81768C),
        ),
    ) {
        Surface(color = Ink, modifier = Modifier.fillMaxSize()) {
          Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier.widthIn(max = 680.dp).fillMaxSize(),
            ) {
                if (section == Section.Vpn) Row(
                    Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(36.dp).background(accent, RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, null, tint = Ink, modifier = Modifier.size(21.dp))
                    }
                    Spacer(Modifier.width(10.dp))
                    Text("anix", color = White, fontSize = 25.sp, fontWeight = FontWeight.Black)
                    Text("tune", color = accent, fontSize = 25.sp, fontWeight = FontWeight.Black)
                    Spacer(Modifier.weight(1f))
                    DeveloperMenu()
                }
                AnimatedContent(
                    section, modifier = Modifier.weight(1f).fillMaxWidth(), label = "Раздел",
                ) { active ->
                    sectionState.SaveableStateProvider(active.name) {
                        if (active == Section.Anime) {
                            AnimeScreen()
                        } else if (active == Section.Music) {
                            MusicScreen(playback)
                        } else Column(
                            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                                .padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            VpnScreen()
                        }
                    }
                }
                if (playback.ready) {
                    MiniPlayer(playback, Modifier.padding(horizontal = 24.dp)) {
                        section = Section.Music
                    }
                }
                Dock(section) { section = it }
            }
          }
        }
    }
}

@Composable
private fun Dock(current: Section, select: (Section) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp)
            .background(Panel, RoundedCornerShape(36.dp)).padding(6.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Section.entries.forEach { section ->
            val selected = section == current
            val fill by animateColorAsState(if (selected) section.tone else Panel, label = section.label)
            val radius by animateDpAsState(if (selected) 30.dp else 15.dp, label = "Форма вкладки")
            Row(
                Modifier.weight(1f).heightIn(min = 54.dp)
                    .clip(RoundedCornerShape(radius)).background(fill)
                    .selectable(selected, role = Role.Tab) { select(section) },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
            ) {
                val color = if (selected) Ink else Muted
                Icon(section.icon, null, Modifier.size(19.dp), tint = color)
                Text(section.label, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
internal fun PageTitle(title: String, subtitle: String) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(title, fontSize = 47.sp, lineHeight = 49.sp, letterSpacing = (-2.5).sp,
            fontWeight = FontWeight.Black)
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Muted)
    }
}

@Composable
internal fun Hero(
    tone: Color,
    art: ImageVector,
    title: String,
    description: String,
    action: @Composable ColumnScope.() -> Unit,
) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(36.dp, 36.dp, 36.dp, 14.dp))
            .background(tone),
    ) {
        Box(
            Modifier.align(Alignment.TopEnd).padding(top = 18.dp, end = 16.dp).size(109.dp),
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val petals = Path()
                for (i in 0 until 96) {
                    val theta = 2 * Math.PI * i / 96
                    val r = size.minDimension * (0.405 + 0.075 * kotlin.math.cos(theta * 8))
                    val x = center.x + (r * kotlin.math.cos(theta)).toFloat()
                    val y = center.y + (r * kotlin.math.sin(theta)).toFloat()
                    if (i == 0) petals.moveTo(x, y) else petals.lineTo(x, y)
                }
                petals.close()
                drawPath(petals, Ink)
                rotate(-24f) {
                    drawOval(
                        tone.copy(alpha = 0.55f),
                        topLeft = Offset(size.width * .03f, size.height * .28f),
                        size = Size(size.width * .94f, size.height * .44f),
                        style = Stroke(width = 1.1.dp.toPx()),
                    )
                }
            }
            Icon(art, null, Modifier.size(35.dp), tint = tone)
        }
        Column(
            Modifier.fillMaxWidth().padding(23.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Spacer(Modifier.height(87.dp))
            Text(title, color = Ink, fontSize = 33.sp, lineHeight = 35.sp,
                letterSpacing = (-1.25).sp, fontWeight = FontWeight.Black)
            Text(description, color = Ink.copy(alpha = .8f), style = MaterialTheme.typography.bodyMedium)
            action()
        }
    }
}

@Composable
internal fun HeroButton(text: String, icon: ImageVector, tone: Color, enabled: Boolean = true, action: () -> Unit) {
    Button(
        onClick = action, enabled = enabled, modifier = Modifier.heightIn(min = 52.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Ink, contentColor = tone,
            disabledContainerColor = Ink.copy(alpha = .16f), disabledContentColor = Ink,
        ),
    ) {
        Icon(icon, null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun DetailRow(
    title: String, detail: String, icon: ImageVector, tone: Color,
    leading: (@Composable () -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(23.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(Panel)
            .then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(13.dp),
    ) {
        if (leading == null) {
            Box(Modifier.size(44.dp).background(tone.copy(alpha = .13f), CircleShape),
                contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = tone, modifier = Modifier.size(22.dp))
            }
        } else {
            leading()
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            if (detail.isNotEmpty()) Text(detail, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        trailing()
    }
}
