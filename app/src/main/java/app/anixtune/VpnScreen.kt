package app.anixtune

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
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
import java.io.IOException
import java.io.InterruptedIOException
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
    var showSubscription by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    val start = {
        ContextCompat.startForegroundService(context, Intent(context, TunnelService::class.java)
            .setAction(TunnelService.START).putExtra(TunnelService.COVERAGE, coverage.name))
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) start()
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
                    try {
                        saveVpnProfile(context, imported)
                    } catch (_: Exception) {
                        throw VpnImportFailure("sing-box не смог сохранить профиль. Проверь параметры конфигурации.")
                    }
                    prefs.edit().putString("profile", displayName).putString("subscription", url.orEmpty()).apply()
                    displayName to imported
                }
                fileName = name
                remote = url.orEmpty()
                status = if (parsed.servers > 0) {
                    "Серверов: ${parsed.servers}" + if (parsed.skipped > 0) " · пропущено: ${parsed.skipped}" else ""
                } else "Профиль обновлён."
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
    if (importing) LinearProgressIndicator(Modifier.fillMaxWidth())
    status?.let { Text(it, color = Muted) }
    val message = error ?: if (state == TunnelState.Failed) {
        "Не удалось запустить VPN. Проверь профиль и доступность сети."
    } else null
    message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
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
