package app.anixtune

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class VpnProfilesTest {
    @Test
    fun convertsPlainAndBase64SubscriptionsIntoTheSameTunConfig() {
        val links = listOf(
            "vless://c4e44b6d-d9fd-4980-a8a8-07e61ddf6538@proxy.example:443?security=tls&sni=proxy.example&type=ws&path=%2Fws",
            "hy2://password@proxy2.example:443?sni=proxy2.example",
            "unsupported://proxy.example",
        ).joinToString("\n")
        val plain = parseVpnProfile(links, allowSubscription = true)
        val encoded = parseVpnProfile(Base64.getEncoder().encodeToString(links.toByteArray()), allowSubscription = true)
        assertEquals(plain, encoded)
        assertEquals(2, plain.servers)
        assertEquals(1, plain.skipped)
        val config = JSONObject(plain.json)
        assertEquals("tun", config.getJSONArray("inbounds").getJSONObject(0).getString("type"))
        assertEquals("fastest", config.getJSONObject("route").getString("final"))
        val node = config.getJSONArray("outbounds").getJSONObject(0)
        assertEquals("/ws", node.getJSONObject("transport").getString("path"))
        assertEquals("proxy.example", node.getJSONObject("tls").getString("server_name"))
    }

    @Test
    fun keepsCompleteProfilesAndRejectsInsecureSubscriptionUrls() {
        val profile = """{"inbounds":[{"type":"tun"}],"outbounds":[{"type":"direct"}]}"""
        assertEquals(profile, parseVpnProfile(profile, true).json)
        assertEquals("/config", subscriptionUri("https://example.com/config").path)
        assertThrows(IllegalArgumentException::class.java) { subscriptionUri("http://example.com/config") }
        assertThrows(IllegalArgumentException::class.java) { subscriptionUri("https://other.example@example.com/config") }
    }

    @Test
    fun acceptsShareLinksWithDisplayNamesAndSingBoxOutboundArrays() {
        val link = "vless://c4e44b6d-d9fd-4980-a8a8-07e61ddf6538@proxy.example:443#🇳🇱 Нидерланды 1"
        val list = """[{"type":"trojan","server":"proxy.example","server_port":443,"password":"test"}]"""
        assertEquals(1, parseVpnProfile(link, allowSubscription = true).servers)
        assertEquals(1, parseVpnProfile(list, allowSubscription = true).servers)
        assertEquals(1, parseVpnProfile("""{"inbounds":[],"outbounds":$list}""", allowSubscription = true).servers)
    }

    @Test
    fun explainsClashProfileWithExternalProvider() {
        val failure = assertThrows(VpnImportFailure::class.java) {
            parseVpnProfile("proxy-providers:\n  remote: {type: http, url: 'https://example.com/nodes'}", allowSubscription = true)
        }
        assertTrue(failure.message.orEmpty().contains("отдельный список"))
    }

    @Test
    fun countsConcreteServersInFullSingBoxProfileWithoutChangingRouting() {
        val profile = """{
            "inbounds":[{"type":"tun"}],"outbounds":[
                {"type":"selector","tag":"select","outbounds":["Japan","Germany"]},
                {"type":"vless","tag":"Japan","server":"one.example","server_port":443},
                {"type":"hysteria2","tag":"Germany","server":"two.example","server_port":443},
                {"type":"direct","tag":"direct"}
            ],"route":{"final":"select"}
        }"""
        val result = parseVpnProfile(profile, true)
        assertEquals(profile, result.json)
        assertEquals(listOf("Japan", "Germany"), result.serverList.map(VpnServer::name))
    }

    @Test
    fun importsNamedServersFromClashAndFromBase64EncodedClash() {
        val yaml = """
            mode: rule
            proxies:
              - {name: "Германия", type: trojan, server: one.example, port: 443, password: test}
              - name: "Япония"
                type: vless
                server: two.example
                port: 443
                uuid: 'c4e44b6d-d9fd-4980-a8a8-07e61ddf6538'
                tls: true
                network: ws
                ws-opts: {path: /music, headers: {Host: cdn.example}}
              - {name: Unsupported, type: snell, server: three.example, port: 443}
        """.trimIndent()
        val parsed = parseVpnProfile(yaml, true)
        assertEquals(parsed, parseVpnProfile(Base64.getEncoder().encodeToString(yaml.toByteArray()), true))
        assertEquals(listOf("Германия", "Япония"), parsed.serverList.map(VpnServer::name))
        assertEquals(1, parsed.skipped)
        assertEquals("/music", JSONObject(parsed.json).getJSONArray("outbounds").getJSONObject(1)
            .getJSONObject("transport").getString("path"))
    }

    @Test
    fun retainsCompatibleServersWhenNativeValidationRejectsOne() {
        val links = (1..4).joinToString("\n") { "trojan://test@server$it.example:443#server$it" }
        val result = validateVpnProfile(parseVpnProfile(links, true)) { json ->
            require("server2.example" !in json)
        }
        assertEquals(listOf("server1", "server3", "server4"), result.serverList.map(VpnServer::name))
        assertEquals(1, result.skipped)
    }

    @Test
    fun setsPreferredServerWithoutBreakingReferencesToAutomaticGroup() {
        val links = "trojan://pass@one.example:443#One\ntrojan://pass@two.example:443#Two"
        val auto = parseVpnProfile(links, true).json
        val manual = JSONObject(vpnConfigWithPreferredServer(auto, "Two"))
        val group = manual.getJSONArray("outbounds").getJSONObject(2)
        assertEquals("selector", group.getString("type"))
        assertEquals("Two", group.getString("default"))
        assertEquals("fastest", manual.getJSONObject("route").getString("final"))
        assertEquals("fastest", manual.getJSONObject("dns").getJSONArray("servers").getJSONObject(1).getString("detour"))
        assertEquals(auto, vpnConfigWithPreferredServer(auto, "Removed"))
    }
}
