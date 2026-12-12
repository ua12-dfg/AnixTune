package app.anixtune

import org.json.JSONArray
import org.json.JSONObject
import org.yaml.snakeyaml.LoaderOptions
import org.yaml.snakeyaml.Yaml
import org.yaml.snakeyaml.constructor.SafeConstructor
import org.yaml.snakeyaml.error.YAMLException

internal val clashSubscriptionKey = Regex("(?m)^(?:proxies|proxy-providers)\\s*:")

internal fun importClashSubscription(raw: String): ImportedVpn {
    val options = LoaderOptions().apply {
        isAllowDuplicateKeys = false
        maxAliasesForCollections = 32
        nestingDepthLimit = 30
        codePointLimit = 2_000_000
    }
    val profile = try {
        Yaml(SafeConstructor(options)).load<Any?>(raw) as? Map<*, *>
    } catch (_: YAMLException) {
        throw VpnImportFailure("Ответ сервера содержит некорректный Clash YAML.")
    }
    val proxies = profile?.get("proxies") as? List<*> ?: emptyList<Any?>()
    if (proxies.isEmpty() && profile?.containsKey("proxy-providers") == true) {
        throw VpnImportFailure("Clash-профиль ссылается на отдельный список серверов. Вставь прямую ссылку на этот список.")
    }
    val nodes = proxies.mapNotNull { entry ->
        val proxy = entry as? Map<*, *> ?: return@mapNotNull null
        runCatching { clashOutbound(proxy) }.getOrNull()
    }
    return generatedProfile(nodes, proxies.size - nodes.size)
}

private fun clashOutbound(proxy: Map<*, *>): JSONObject {
    val type = when (val kind = proxy.text("type").lowercase()) {
        "ss" -> "shadowsocks"
        "socks5" -> "socks"
        "hy2" -> "hysteria2"
        else -> kind
    }
    require(proxy.text("dialer-proxy").isBlank())
    val node = remoteNode(type, proxy.text("server"), proxy.text("port").toInt())
    proxy.text("name").takeIf(String::isNotBlank)?.let { node.put("tag", it) }
    when (type) {
        "vless", "vmess", "tuic" -> {
            node.put("uuid", proxy.required("uuid"))
            if (type == "vmess") {
                node.put("security", proxy.text("cipher").ifBlank { "auto" })
                node.put("alter_id", proxy.text("alterId").toIntOrNull() ?: 0)
            }
            if (type == "vless") {
                require(proxy.text("encryption") in listOf("", "none"))
                proxy.text("flow").takeIf(String::isNotBlank)?.let { node.put("flow", it) }
            }
            if (type == "tuic") {
                node.put("password", proxy.required("password"))
                proxy.text("congestion-controller").takeIf(String::isNotBlank)?.let {
                    node.put("congestion_control", it)
                }
            }
        }
        "trojan", "hysteria2", "anytls" -> {
            node.put("password", proxy.required("password"))
            if (type == "hysteria2" && proxy.text("obfs").isNotBlank()) {
                require(proxy.text("obfs") == "salamander")
                node.put("obfs", JSONObject().put("type", "salamander")
                    .put("password", proxy.required("obfs-password")))
            }
        }
        "shadowsocks" -> {
            require(proxy.text("plugin").isBlank())
            node.put("method", proxy.required("cipher")).put("password", proxy.required("password"))
        }
        "http", "socks" -> {
            proxy.text("username").takeIf(String::isNotBlank)?.let { node.put("username", it) }
            proxy.text("password").takeIf(String::isNotBlank)?.let { node.put("password", it) }
        }
        else -> error("Unsupported Clash proxy")
    }

    val reality = proxy["reality-opts"] as? Map<*, *>
    if (reality != null || proxy["tls"] == true || type in setOf("trojan", "hysteria2", "tuic", "anytls")) {
        require(proxy["skip-cert-verify"] != true)
        val options = tls(proxy.text("servername").ifBlank { proxy.text("sni") })
        if (reality != null) options.put("reality", JSONObject().put("enabled", true)
            .put("public_key", reality.required("public-key")).put("short_id", reality.text("short-id")))
        val fingerprint = proxy.text("client-fingerprint").ifBlank { if (reality != null) "chrome" else "" }
        if (fingerprint.isNotBlank() && fingerprint != "none") {
            options.put("utls", JSONObject().put("enabled", true).put("fingerprint", fingerprint))
        }
        (proxy["alpn"] as? List<*>)?.let { values -> options.put("alpn", JSONArray(values.filterIsInstance<String>())) }
        node.put("tls", options)
    }

    if (type in setOf("vless", "vmess", "trojan")) {
        val network = proxy.text("network")
        val pathSettings = proxy["$network-opts"] as? Map<*, *> ?: emptyMap<String, Any>()
        val headers = pathSettings["headers"] as? Map<*, *>
        val host = when (val value = pathSettings["host"] ?: headers?.get("Host")) {
            is List<*> -> value.filterIsInstance<String>().joinToString(",")
            is String -> value
            else -> ""
        }
        val path = when (val value = pathSettings["path"]) {
            is List<*> -> value.firstOrNull() as? String ?: ""
            is String -> value
            else -> pathSettings.text("grpc-service-name")
        }
        transport(node, network, path, host)
    }
    return node
}

private fun Map<*, *>.text(key: String): String = this[key]?.toString().orEmpty()

private fun Map<*, *>.required(key: String): String = text(key).also { require(it.isNotBlank()) }
