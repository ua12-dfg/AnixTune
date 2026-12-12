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
                if (body.startsWith('<')) {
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

internal data class VpnServer(val name: String, val protocol: String, val tag: String = "",
    val host: String = "", val port: Int = 0) {
    val canProbe get() = host.isNotBlank() && port in 1..65535 &&
        protocol !in setOf("hysteria", "hysteria2", "tuic", "wireguard")
}

internal data class ImportedVpn(val json: String, val skipped: Int = 0, val generated: Boolean = false) {
    val serverList: List<VpnServer> = vpnServers(JSONObject(json))
    val servers: Int get() = serverList.size
}

internal fun parseVpnProfile(content: String, allowSubscription: Boolean): ImportedVpn {
    val raw = content.trim().removePrefix("\uFEFF").trimStart()
    if (allowSubscription && !raw.startsWith('{') && !raw.startsWith('[') &&
        !clashSubscriptionKey.containsMatchIn(raw) && !raw.contains("://")
    ) {
        val decoded = try {
            decodeBase64(raw).trim().removePrefix("\uFEFF").trimStart()
        } catch (_: IllegalArgumentException) {
            throw VpnImportFailure("Формат подписки не распознан. Используй sing-box, Clash YAML или список ссылок.")
        }
        return parseSubscriptionBody(decoded, allowSubscription = true)
    }
    return parseSubscriptionBody(raw, allowSubscription)
}

private fun parseSubscriptionBody(raw: String, allowSubscription: Boolean): ImportedVpn {
    if (raw.startsWith('{')) {
        val profile = JSONObject(raw)
        val inbounds = profile.optJSONArray("inbounds")
        if (inbounds.objects().any { it.optString("type") == "tun" }) return ImportedVpn(raw)
        if (allowSubscription && (profile.has("proxies") || profile.has("proxy-providers"))) {
            return importClashSubscription(raw)
        }
        val outbounds = profile.optJSONArray("outbounds")
        if (allowSubscription && outbounds != null) {
            return importOutbounds(outbounds)
        }
        throw VpnImportFailure("JSON-профилю sing-box нужен вход TUN.")
    }
    if (!allowSubscription) throw VpnImportFailure("Выбери JSON-профиль sing-box с входом TUN.")
    if (raw.startsWith('[')) {
        val entries = JSONArray(raw)
        val configs = entries.objects()
        if (configs.size == 1 && configs.single().has("outbounds")) {
            return parseSubscriptionBody(configs.single().toString(), allowSubscription = true)
        }
        return importOutbounds(entries)
    }
    if (clashSubscriptionKey.containsMatchIn(raw)) return importClashSubscription(raw)
    val entries = raw.lineSequence().map(String::trim).filter { "://" in it }.toList()
    val nodes = entries.mapNotNull { link ->
        runCatching {
            shareLink(link).apply {
                if (optString("tag").isBlank()) {
                    link.substringAfter('#', "").takeIf(String::isNotBlank)?.let {
                        put("tag", runCatching { decode(it) }.getOrDefault(it))
                    }
                }
            }
        }.getOrNull()
    }
    return generatedProfile(nodes, entries.size - nodes.size)
}

private val supportedTypes = setOf(
    "vless", "vmess", "trojan", "shadowsocks", "hysteria", "hysteria2", "tuic", "anytls",
    "http", "socks", "ssh", "shadowtls", "naive", "tor",
)

private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)

internal fun vpnServers(profile: JSONObject): List<VpnServer> {
    val outbounds = profile.optJSONArray("outbounds").objects().filter {
        it.optString("server").isNotBlank() && it.optString("type").isNotBlank()
    }
    val endpoints = profile.optJSONArray("endpoints").objects()
    return (outbounds + endpoints).mapIndexed { index, entry ->
        val name = entry.optString("tag").ifBlank { entry.optString("server") }.ifBlank { "Сервер ${index + 1}" }
        VpnServer(name, entry.optString("type"), entry.optString("tag"), entry.optString("server"),
            entry.optInt("server_port"))
    }
}

internal fun vpnConfigWithPreferredServer(raw: String, tag: String?): String {
    if (tag.isNullOrBlank()) return raw
    val profile = JSONObject(raw)
    if (vpnServers(profile).none { it.tag == tag }) return raw
    val route = profile.optJSONObject("route") ?: JSONObject().also { profile.put("route", it) }
    val current = profile.optJSONArray("outbounds").objects().firstOrNull {
        it.optString("tag") == route.optString("final") &&
            it.optString("type") in setOf("selector", "urltest") &&
            it.optJSONArray("outbounds")?.let { members -> (0 until members.length()).any { i ->
                members.optString(i) == tag
            } } == true
    }
    if (current != null) {
        if (current.optString("type") == "urltest") {
            current.put("type", "selector")
            for (field in listOf("url", "interval", "tolerance", "idle_timeout")) current.remove(field)
        }
        current.put("default", tag).put("outbounds", JSONArray(listOf(tag)))
    } else {
        route.put("final", tag)
    }
    return profile.toString()
}

private fun importOutbounds(outbounds: JSONArray): ImportedVpn {
    val nodes = outbounds.objects().filter {
        it.optString("type") in supportedTypes && it.optString("server").isNotBlank() &&
            it.optInt("server_port") in 1..65535
    }
    return generatedProfile(nodes, outbounds.length() - nodes.size)
}

internal fun generatedProfile(nodes: List<JSONObject>, skipped: Int): ImportedVpn {
    if (nodes.isEmpty()) throw VpnImportFailure("В подписке нет поддерживаемых серверов.")
    val used = mutableSetOf("fastest", "tun", "bootstrap", "tunnel-dns")
    val tags = nodes.mapIndexed { index, node ->
        val base = node.optString("tag").ifBlank { "server-${index + 1}" }
        var name = base
        var suffix = 2
        while (!used.add(name)) name = "$base (${suffix++})"
        name.also { node.put("tag", it) }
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
    return ImportedVpn(profile.toString(), skipped, generated = true)
}

private fun shareLink(line: String): JSONObject {
    val scheme = line.substringBefore("://").lowercase()
    val payload = line.substringAfter("://")
    if (scheme == "vmess") {
        val value = JSONObject(decodeBase64(payload.substringBefore('#')))
        val node = remoteNode("vmess", value.string("add"), value.string("port").toInt())
            .put("uuid", value.getString("id")).put("alter_id", value.optInt("aid"))
            .put("security", value.string("scy").ifEmpty { "auto" })
        value.string("ps").takeIf(String::isNotBlank)?.let { node.put("tag", it) }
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

internal fun remoteNode(type: String, host: String?, port: Int): JSONObject {
    require(!host.isNullOrBlank() && port in 1..65535)
    return JSONObject().put("type", type).put("server", host.removeSurrounding("[", "]")).put("server_port", port)
}

internal fun tls(serverName: String) = JSONObject().put("enabled", true).apply {
    if (serverName.isNotBlank()) put("server_name", serverName)
}

internal fun transport(node: JSONObject, network: String, path: String, host: String) {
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

internal fun validateVpnProfile(imported: ImportedVpn, check: (String) -> Unit): ImportedVpn {
    try {
        check(imported.json)
        return imported
    } catch (failure: Exception) {
        if (!imported.generated) throw failure
    }

    val nodes = JSONObject(imported.json).optJSONArray("outbounds").objects()
        .filter { it.optString("server").isNotBlank() }
    fun supported(group: List<JSONObject>): List<JSONObject> {
        val candidate = generatedProfile(group, skipped = 0)
        if (runCatching { check(candidate.json) }.isSuccess) return group
        if (group.size == 1) return emptyList()
        val middle = group.size / 2
        return supported(group.subList(0, middle)) + supported(group.subList(middle, group.size))
    }

    val valid = supported(nodes)
    val result = generatedProfile(valid, imported.skipped + nodes.size - valid.size)
    check(result.json)
    return result
}

internal fun saveVpnProfile(context: Context, imported: ImportedVpn): ImportedVpn {
    initializeLibbox(context)
    val valid = validateVpnProfile(imported, Libbox::checkConfig)
    val file = AtomicFile(File(context.filesDir, TunnelService.CONFIG))
    val output = file.startWrite()
    try {
        output.write(valid.json.toByteArray(Charsets.UTF_8))
        file.finishWrite(output)
    } catch (failure: Exception) {
        file.failWrite(output)
        throw failure
    }
    return valid
}
