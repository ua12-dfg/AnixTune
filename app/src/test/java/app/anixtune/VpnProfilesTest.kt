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
    fun explainsUnsupportedClashSubscription() {
        val failure = assertThrows(VpnImportFailure::class.java) {
            parseVpnProfile("proxies:\n  - name: Example", allowSubscription = true)
        }
        assertTrue(failure.message.orEmpty().contains("Clash YAML"))
    }
}
