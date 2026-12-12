package app.anixtune

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetSocketAddress
import java.net.Socket
import android.os.SystemClock
import javax.net.ssl.SSLException

@Composable
internal fun VpnScreen() {
    val context = LocalContext.current
    val state by TunnelService.state.collectAsState()
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("vpn", 0) }
    val config = remember { File(context.filesDir, TunnelService.CONFIG) }
    var fileName by remember { mutableStateOf(prefs.getString("profile", "").orEmpty()) }
    var remote by remember { mutableStateOf(prefs.getString("subscription", "").orEmpty()) }
    var coverage by remember {
        mutableStateOf(VpnCoverage.entries.firstOrNull { it.name == prefs.getString("coverage", "") } ?: VpnCoverage.Device)
    }
    var importing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var servers by remember { mutableStateOf<List<VpnServer>?>(null) }
    var showServers by remember { mutableStateOf(false) }
    var preferred by remember { mutableStateOf(prefs.getString("preferredServer", null)) }
    var reconnect by remember { mutableStateOf(prefs.getBoolean("reconnectOnNetworkChange", true)) }
    var favorites by remember { mutableStateOf(prefs.getStringSet("favoriteServers", emptySet()).orEmpty().toSet()) }
    val latency = remember { mutableStateMapOf<String, String>() }
    var probe by remember { mutableStateOf<String?>(null) }
    var showSubscription by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    val start = {
        ContextCompat.startForegroundService(context, Intent(context, TunnelService::class.java)
            .setAction(TunnelService.START).putExtra(TunnelService.COVERAGE, coverage.name))
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) start()
    }
    LaunchedEffect(config) {
        val saved = withContext(Dispatchers.IO) {
            runCatching { vpnServers(JSONObject(config.bufferedReader().use { it.readProfileText() })) }.getOrNull()
        }
        if (servers == null) servers = saved
    }

    fun importProfile(url: String?, read: () -> Pair<String, String>) {
        if (importing) return
        importing = true
        error = null
        status = null
        scope.launch {
            try {
                val (name, parsed) = withContext(Dispatchers.IO) {
                    val (raw, displayName) = read()
                    val imported = parseVpnProfile(raw, allowSubscription = url != null)
                    ensureActive()
                    val saved = try {
                        saveVpnProfile(context, imported)
                    } catch (failure: VpnImportFailure) {
                        throw failure
                    } catch (_: Exception) {
                        throw VpnImportFailure("sing-box не смог сохранить профиль. Проверь параметры конфигурации.")
                    }
                    prefs.edit().putString("profile", displayName).putString("subscription", url.orEmpty()).apply()
                    displayName to saved
                }
                fileName = name
                if (remote != url.orEmpty() || parsed.serverList.none { it.tag == preferred }) {
                    preferred = null
                    prefs.edit().remove("preferredServer").apply()
                }
                remote = url.orEmpty()
                latency.clear()
                servers = parsed.serverList
                status = if (parsed.skipped > 0) "Пропущено несовместимых записей: ${parsed.skipped}" else null
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                error = when (failure) {
                    is VpnImportFailure -> failure.message
                    is InterruptedIOException -> "Сервер подписки не ответил вовремя."
                    is SSLException -> "Не удалось установить защищённое соединение с сервером подписки."
                    is IOException -> "Не удалось соединиться с сервером подписки. Проверь сеть и ссылку."
                    else -> if (url == null) "Выбери рабочий JSON sing-box с входом TUN."
                        else "Ответ сервера содержит некорректный профиль подписки."
                }
                if (url != null && draft == url) showSubscription = true
            } finally {
                importing = false
            }
        }
    }

    fun importSubscription(url: String) {
        val valid = runCatching { subscriptionUri(url) }.getOrNull()
        if (valid == null) {
            error = "Нужна HTTPS-ссылка на подписку."
            return
        }
        draft = valid.toString()
        showSubscription = false
        importProfile(valid.toString()) { downloadVpnSubscription(valid.toString()) to valid.host }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importProfile(null) {
                val content = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readProfileText() }
                    ?: error("Профиль недоступен")
                val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME),
                    null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "sing-box.json"
                content to name
            }
        }
    }
    val connected = state == TunnelState.Running
    val busy = state == TunnelState.Starting || state == TunnelState.Stopping
    val canEdit = !connected && !busy && !importing
    val title = when (state) {
        TunnelState.Running -> "VPN подключён"
        TunnelState.Starting -> "Подключаемся…"
        TunnelState.Stopping -> "Отключаемся…"
        TunnelState.Stopped, TunnelState.Failed -> "VPN выключен"
    }
    PageTitle("VPN", "sing-box")
    Hero(
        Lavender, if (connected) Icons.Rounded.VerifiedUser else Icons.Rounded.Shield,
        title, if (config.isFile) "${fileName.ifEmpty { "sing-box.json" }} · ${coverage.label}"
        else "Добавь подписку или файл конфигурации.",
    ) {
        HeroButton(
            when {
                connected -> "Отключить"
                !config.isFile -> "Добавить подписку"
                else -> "Подключить"
            },
            if (config.isFile) Icons.Rounded.PowerSettingsNew else Icons.Rounded.Link,
            Lavender, enabled = !busy && !importing,
        ) {
            when {
                connected -> context.startService(Intent(context, TunnelService::class.java).setAction(TunnelService.STOP))
                !config.isFile -> { draft = remote; showSubscription = true }
                else -> {
                    val consent = VpnService.prepare(context)
                    if (consent == null) start() else permission.launch(consent)
                }
            }
        }
    }
    Text("Охват VPN", style = MaterialTheme.typography.titleMedium)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        VpnCoverage.entries.forEach { option ->
            FilterChip(selected = coverage == option, enabled = canEdit,
                onClick = {
                    coverage = option
                    prefs.edit().putString("coverage", option.name).apply()
                }, label = { Text(option.label) })
        }
    }
    DetailRow("Переподключение", "При смене Wi-Fi или мобильной сети", Icons.Rounded.Sync, Lavender,
        trailing = {
            Switch(checked = reconnect, onCheckedChange = {
                reconnect = it
                prefs.edit().putBoolean("reconnectOnNetworkChange", it).apply()
            })
        })
    DetailRow("HTTPS-подписка", if (remote.isBlank()) "Вставить ссылку" else fileName, Icons.Rounded.Link, Lavender,
        trailing = {
            if (remote.isNotBlank()) {
                IconButton(enabled = canEdit, onClick = { importSubscription(remote) }) {
                    Icon(Icons.Rounded.Refresh, "Обновить подписку")
                }
            }
        },
        onClick = if (canEdit) ({ draft = remote; showSubscription = true }) else null)
    DetailRow("Импорт JSON", "Файл конфигурации sing-box", Icons.Rounded.Description, Lavender,
        onClick = if (canEdit) ({ picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }) else null)
    servers?.let { available ->
        if (available.isEmpty()) {
            Text("Профиль сохранён без удалённых серверов.", color = Muted)
        } else {
            DetailRow("Серверов: ${available.size}",
                available.firstOrNull { it.tag == preferred }?.name ?: "По настройкам профиля",
                Icons.Rounded.Dns, Lavender,
                onClick = { showServers = true })
        }
    }
    if (importing) LinearProgressIndicator(Modifier.fillMaxWidth())
    status?.let { Text(it, color = Muted) }
    val message = error ?: if (state == TunnelState.Failed) {
        "Не удалось запустить VPN. Проверь профиль и доступность сети."
    } else null
    message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (showServers) AlertDialog(
        onDismissRequest = { showServers = false },
        title = { Text("Серверы VPN") },
        text = {
            var filter by remember { mutableStateOf("") }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(filter, { filter = it }, label = { Text("Найти сервер") }, singleLine = true)
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 370.dp)) {
                    if (filter.isBlank()) item {
                        ListItem(
                            modifier = Modifier.clickable(enabled = canEdit) {
                                preferred = null
                                prefs.edit().remove("preferredServer").apply()
                            },
                            headlineContent = { Text("По настройкам профиля") },
                            leadingContent = { Icon(if (preferred == null) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null) },
                        )
                    }
                    items(servers.orEmpty().filter { it.name.contains(filter, ignoreCase = true) }
                        .sortedByDescending { it.favoriteKey in favorites }) { server ->
                        val key = server.favoriteKey
                        val starred = key in favorites
                        ListItem(
                            modifier = Modifier.clickable(enabled = canEdit && server.tag.isNotBlank()) {
                                preferred = server.tag
                                prefs.edit().putString("preferredServer", server.tag).apply()
                            },
                            headlineContent = { Text(server.name) },
                            supportingContent = { Text(listOfNotNull(server.protocol, latency[key]).joinToString(" · ")) },
                            leadingContent = {
                                Icon(if (server.tag == preferred) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null)
                            },
                            trailingContent = {
                                Row {
                                    if (server.canProbe) IconButton(enabled = canEdit && probe == null, onClick = {
                                        probe = key
                                        latency[key] = "Проверка TCP…"
                                        scope.launch {
                                            try {
                                                latency[key] = withContext(Dispatchers.IO) {
                                                    runCatching {
                                                        val address = InetSocketAddress(server.host, server.port)
                                                        val start = SystemClock.elapsedRealtime()
                                                        Socket().use { it.connect(address, 2500) }
                                                        "TCP ${SystemClock.elapsedRealtime() - start} мс"
                                                    }.getOrDefault("TCP недоступен")
                                                }
                                            } finally { probe = null }
                                        }
                                    }) { Icon(Icons.Rounded.Speed, "Проверить задержку TCP") }
                                    IconButton(onClick = {
                                        favorites = if (starred) favorites - key else favorites + key
                                        prefs.edit().putStringSet("favoriteServers", favorites).apply()
                                    }) {
                                        Icon(if (starred) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                            if (starred) "Убрать сервер из избранного" else "Сервер в избранное")
                                    }
                                }
                            },
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showServers = false }) { Text("Закрыть") } },
    )
    if (showSubscription) {
        AlertDialog(
            onDismissRequest = { showSubscription = false },
            title = { Text("HTTPS-подписка") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(draft, { draft = it }, label = { Text("Ссылка") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = { importSubscription(draft) }, enabled = draft.isNotBlank() && !importing) {
                    Text("Загрузить")
                }
            },
            dismissButton = { TextButton(onClick = { showSubscription = false }) { Text("Отмена") } },
        )
    }
}

private val VpnServer.favoriteKey get() = "$protocol|$host|$port|$name"
