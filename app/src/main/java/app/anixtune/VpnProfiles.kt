package app.anixtune

import android.content.Context
import android.util.AtomicFile
import go.Seq
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.SetupOptions
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.Reader
import java.net.URI
import java.net.URLDecoder
import java.util.Base64
import java.util.concurrent.TimeUnit

internal enum class VpnCoverage(val label: String) {
    Device("Весь телефон"), App("Только AnixTune");
}

internal fun initializeLibbox(context: Context) {
    Seq.setContext(context.applicationContext)
    Libbox.setup(SetupOptions().apply {
        basePath = context.filesDir.absolutePath
        workingPath = File(context.filesDir, "sing-box").apply { mkdirs() }.absolutePath
        tempPath = context.cacheDir.absolutePath
        fixAndroidStack = true
        logMaxLines = 100
    })
}

internal fun Reader.readProfileText(): String {
    val text = StringBuilder()
    val buffer = CharArray(8192)
    while (true) {
        val count = read(buffer)
        if (count < 0) break
        if (text.length + count > 2_000_000) throw VpnImportFailure("Профиль слишком большой.")
        text.append(buffer, 0, count)
    }
    return text.toString().removePrefix("\uFEFF").trim()
}

internal fun subscriptionUri(input: String): URI {
    val url = URI(input.trim())
    require(url.scheme.equals("https", true) && !url.host.isNullOrBlank() &&
        url.userInfo == null && url.fragment == null) { "Нужна HTTPS-ссылка на подписку." }
    return url
}

internal class VpnImportFailure(message: String) : IOException(message)

private val subscriptionClient = OkHttpClient.Builder()
    .followRedirects(false)
    .connectTimeout(8, TimeUnit.SECONDS)
    .readTimeout(10, TimeUnit.SECONDS)
    .callTimeout(26, TimeUnit.SECONDS)
    .build()

internal fun downloadVpnSubscription(input: String): String {
    var url = subscriptionUri(input)
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(26)
    repeat(6) {
        if (System.nanoTime() >= deadline) throw VpnImportFailure("Сервер подписки не ответил вовремя.")
        val request = Request.Builder().url(url.toASCIIString())
            .header("Accept", "application/json, text/plain, */*")
            .header("User-Agent", "sing-box/1.14.0 AnixTune")
            .build()
        val call = subscriptionClient.newCall(request)
        call.timeout().deadlineNanoTime(deadline)
        call.execute().use { response ->
            if (response.isSuccessful) {
                val body = response.body.charStream().use { it.readProfileText() }
                if (body.isEmpty()) throw VpnImportFailure("Сервер вернул пустую подписку.")
                if (body.startsWith('<') || response.body.contentType()?.subtype == "html") {
                    throw VpnImportFailure("Сервер вернул веб-страницу. Используй прямую ссылку на подписку.")
                }
                return body
            }
            if (response.code !in setOf(301, 302, 303, 307, 308)) {
                throw VpnImportFailure("Сервер подписки ответил HTTP ${response.code}.")
            }
            url = runCatching { subscriptionUri(url.resolve(requireNotNull(response.header("Location"))).toString()) }
                .getOrElse { throw VpnImportFailure("Сервер перенаправил на недопустимую ссылку.") }
        }
    }
    throw VpnImportFailure("Слишком много перенаправлений подписки.")
}

internal data class ImportedVpn(val json: String, val skipped: Int = 0, val servers: Int = 0)

internal fun parseVpnProfile(content: String, allowSubscription: Boolean): ImportedVpn {
    val raw = content.trim().removePrefix("\uFEFF").trimStart()
    if (raw.startsWith('{')) {
        val profile = JSONObject(raw)
        val inbounds = profile.optJSONArray("inbounds")
        if (inbounds != null && (0 until inbounds.length()).any {
                inbounds.optJSONObject(it)?.optString("type") == "tun"
            }) return ImportedVpn(raw)
        val outbounds = profile.optJSONArray("outbounds")
        if (allowSubscription && (inbounds == null || inbounds.length() == 0) && outbounds != null) {
            return importOutbounds(outbounds)
        }
        throw VpnImportFailure("JSON-профилю sing-box нужен вход TUN.")
    }
    if (!allowSubscription) throw VpnImportFailure("Выбери JSON-профиль sing-box с входом TUN.")
    if (raw.startsWith('[')) return importOutbounds(JSONArray(raw))
    if (raw.lineSequence().take(12).any { it.trim() == "proxies:" || it.startsWith("proxy-groups:") }) {
        throw VpnImportFailure("Это Clash YAML. Выбери у провайдера формат sing-box или список ссылок.")
    }
    val decoded = if (raw.contains("://")) raw else try {
        decodeBase64(raw)
    } catch (_: IllegalArgumentException) {
        throw VpnImportFailure("Формат подписки не распознан. Выбери sing-box или список ссылок.")
    }
    val entries = decoded.trimStart('\uFEFF').lineSequence().map(String::trim).filter(String::isNotEmpty).take(256).toList()
    val nodes = entries.mapNotNull { runCatching { shareLink(it) }.getOrNull() }
    return generatedProfile(nodes, entries.size - nodes.size)
}

private val supportedTypes = setOf("vless", "vmess", "trojan", "shadowsocks", "hysteria2")

private fun importOutbounds(outbounds: JSONArray): ImportedVpn {
    val nodes = (0 until outbounds.length()).mapNotNull { outbounds.optJSONObject(it) }
        .filter { it.optString("type") in supportedTypes }
    return generatedProfile(nodes, outbounds.length() - nodes.size)
}

private fun generatedProfile(nodes: List<JSONObject>, skipped: Int): ImportedVpn {
    if (nodes.isEmpty()) throw VpnImportFailure("В подписке нет поддерживаемых серверов.")
    val tags = nodes.mapIndexed { index, node ->
        "server-${index + 1}".also { node.put("tag", it) }
    }
    val outbounds = JSONArray(nodes)
    val selected = if (tags.size == 1) tags.single() else {
        outbounds.put(JSONObject().put("type", "urltest").put("tag", "fastest")
            .put("outbounds", JSONArray(tags)).put("interval", "10m"))
        "fastest"
    }
    val profile = JSONObject().put("inbounds", JSONArray().put(JSONObject()
        .put("type", "tun").put("tag", "tun").put("address", JSONArray(listOf("172.19.0.1/30", "fdfe:dcba:9876::1/126")))
        .put("auto_route", true).put("stack", "mixed")))
        .put("outbounds", outbounds)
        .put("dns", JSONObject().put("servers", JSONArray()
            .put(JSONObject().put("type", "local").put("tag", "bootstrap"))
            .put(JSONObject().put("type", "https").put("server", "1.1.1.1")
                .put("tag", "tunnel-dns").put("detour", selected)))
            .put("final", "tunnel-dns"))
        .put("route", JSONObject().put("auto_detect_interface", true).put("final", selected)
            .put("default_domain_resolver", "bootstrap")
            .put("rules", JSONArray().put(JSONObject().put("action", "sniff"))
                .put(JSONObject().put("protocol", "dns").put("action", "hijack-dns"))))
    return ImportedVpn(profile.toString(), skipped, nodes.size)
}

private fun shareLink(line: String): JSONObject {
    val scheme = line.substringBefore("://").lowercase()
    val payload = line.substringAfter("://")
    if (scheme == "vmess") {
        val value = JSONObject(decodeBase64(payload.substringBefore('#')))
        val node = remoteNode("vmess", value.string("add"), value.string("port").toInt())
            .put("uuid", value.getString("id")).put("alter_id", value.optInt("aid"))
            .put("security", value.string("scy").ifEmpty { "auto" })
        if (value.string("tls") == "tls") node.put("tls", tls(value.string("sni").ifEmpty { value.string("host").substringBefore(',') }))
        transport(node, value.string("net"), value.string("path"), value.string("host"))
        return node
    }
    if (scheme == "ss") {
        val clean = payload.substringBefore('#')
        val authority = if ('@' in clean) clean else decodeBase64(clean.substringBefore('?'))
        val server = URI("ss://${authority.substringAfterLast('@')}")
        require(server.rawQuery.isNullOrEmpty())
        val secret = decode(authority.substringBeforeLast('@')).let { if (':' in it) it else decodeBase64(it) }
        require(':' in secret)
        return remoteNode("shadowsocks", server.host, server.port)
            .put("method", secret.substringBefore(':')).put("password", secret.substringAfter(':'))
    }
    val type = if (scheme == "hy2") "hysteria2" else scheme
    require(type in setOf("vless", "trojan", "hysteria2"))
    val uri = URI(line.substringBefore('#'))
    val query = uri.rawQuery.orEmpty().split('&').associate { it.substringBefore('=') to decode(it.substringAfter('=', "")) }
    val credential = requireNotNull(uri.rawUserInfo).let(::decode)
    require(credential.isNotBlank())
    val node = remoteNode(type, uri.host, uri.port.takeIf { it > 0 } ?: 443)
        .put(if (type == "vless") "uuid" else "password", credential)
    if (type == "vless") {
        query["flow"]?.takeIf(String::isNotBlank)?.let { node.put("flow", it) }
        require(query["encryption"].isNullOrEmpty() || query["encryption"] == "none")
        require(query["security"].isNullOrEmpty() || query["security"] in setOf("none", "tls", "reality"))
    }
    if (query["security"] in listOf("tls", "reality") || type != "vless") {
        val options = tls(query["sni"].orEmpty())
        if (query["security"] == "reality") {
            options.put("reality", JSONObject().put("enabled", true).put("public_key", query.getValue("pbk"))
                .put("short_id", query["sid"].orEmpty()))
        }
        (query["fp"] ?: "chrome".takeIf { query["security"] == "reality" })
            ?.takeIf { it.isNotBlank() && it != "none" }?.let {
            options.put("utls", JSONObject().put("enabled", true).put("fingerprint", it))
        }
        node.put("tls", options)
    }
    if (type == "hysteria2" && !query["obfs"].isNullOrBlank()) {
        require(query["obfs"] == "salamander")
        node.put("obfs", JSONObject().put("type", "salamander").put("password", query.getValue("obfs-password")))
    }
    if (type != "hysteria2") transport(node, query["type"].orEmpty(),
        query[if (query["type"] == "grpc") "serviceName" else "path"].orEmpty(), query["host"].orEmpty())
    return node
}

private fun remoteNode(type: String, host: String?, port: Int): JSONObject {
    require(!host.isNullOrBlank() && port in 1..65535)
    return JSONObject().put("type", type).put("server", host.removeSurrounding("[", "]")).put("server_port", port)
}

private fun tls(serverName: String) = JSONObject().put("enabled", true).apply {
    if (serverName.isNotBlank()) put("server_name", serverName)
}

private fun transport(node: JSONObject, network: String, path: String, host: String) {
    if (network in setOf("", "tcp", "raw")) return
    val type = if (network == "h2") "http" else network
    require(type in setOf("ws", "grpc", "http", "httpupgrade", "quic"))
    val details = JSONObject().put("type", type)
    if (type == "grpc") details.put("service_name", path)
    if (type in setOf("ws", "http", "httpupgrade")) details.put("path", path.ifEmpty { "/" })
    if (host.isNotBlank()) when (type) {
        "ws" -> details.put("headers", JSONObject().put("Host", host))
        "http" -> details.put("host", JSONArray(host.split(',')))
        "httpupgrade" -> details.put("host", host)
    }
    node.put("transport", details)
}

private fun decodeBase64(text: String): String = Base64.getDecoder()
    .decode(text.filterNot(Char::isWhitespace).replace('-', '+').replace('_', '/')).toString(Charsets.UTF_8)

private fun decode(text: String): String = URLDecoder.decode(text.replace("+", "%2B"), "UTF-8")

internal fun saveVpnProfile(context: Context, imported: ImportedVpn) {
    initializeLibbox(context)
    Libbox.checkConfig(imported.json)
    val file = AtomicFile(File(context.filesDir, TunnelService.CONFIG))
    val output = file.startWrite()
    try {
        output.write(imported.json.toByteArray(Charsets.UTF_8))
        file.finishWrite(output)
    } catch (failure: Exception) {
        file.failWrite(output)
        throw failure
    }
}
