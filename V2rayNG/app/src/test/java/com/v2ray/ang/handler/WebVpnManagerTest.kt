package com.v2ray.ang.handler

import com.google.gson.JsonParser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WebVpnManagerTest {

    private val canonicalDevice = WebVpnManager.WebVpnDevice(
        id = "",
        name = "盒子",
        portalHost = "webvpn.hnust.edu.cn",
        targetHost = "10.0.0.1",
        wsPort = 12333,
        wsPath = "/tunnel",
        uuid = "11111111-1111-4111-8111-111111111111"
    )

    private val canonicalDeviceLink =
        "webvpn2vpn://device?v=1&name=%E7%9B%92%E5%AD%90&portal=webvpn.hnust.edu.cn&host=10.0.0.1&port=12333&path=%2Ftunnel&uuid=11111111-1111-4111-8111-111111111111"

    private val secondDevice = WebVpnManager.WebVpnDevice(
        id = "",
        name = "实验室",
        portalHost = "webvpn.hnust.edu.cn",
        targetHost = "192.168.42.1",
        wsPort = 12345,
        wsPath = "/lab",
        uuid = "22222222-2222-4222-8222-222222222222"
    )

    private val canonicalGroupLink =
        "webvpn2vpn://group?v=1&name=%E7%9B%92%E5%AD%90%E5%88%86%E7%BB%84&devices=W3sibmFtZSI6IuebkuWtkCIsInBvcnRhbCI6IndlYnZwbi5obnVzdC5lZHUuY24iLCJob3N0IjoiMTAuMC4wLjEiLCJwb3J0IjoxMjMzMywicGF0aCI6Ii90dW5uZWwiLCJ1dWlkIjoiMTExMTExMTEtMTExMS00MTExLTgxMTEtMTExMTExMTExMTExIn0seyJuYW1lIjoi5a6e6aqM5a6kIiwicG9ydGFsIjoid2VidnBuLmhudXN0LmVkdS5jbiIsImhvc3QiOiIxOTIuMTY4LjQyLjEiLCJwb3J0IjoxMjM0NSwicGF0aCI6Ii9sYWIiLCJ1dWlkIjoiMjIyMjIyMjItMjIyMi00MjIyLTgyMjItMjIyMjIyMjIyMjIyIn1d"

    private val canonicalCidrs = listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")

    // ---------------------------------------------------------------------------------------------
    // Portal login helpers (preserved)
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `host token matches wengine token for the intranet vless host`() {
        assertEquals(
            "77726476706e69737468656265737421a1a70fcc69602601",
            WebVpnManager.hostToken("10.0.0.1")
        )
    }

    @Test
    fun `parses hidden fields from the cas fm1 form`() {
        val html = "<div>head</div>\n<form method=\"post\" id=\"fm1\" action=\"login\" style=\"display: none;\">" +
            "<input type=\"hidden\" id=\"username\" name=\"username\" value=\"\"/>" +
            "<input type=\"hidden\" name=\"execution\" value=\"abc-123_Xy\"/>" +
            "<input type=\"hidden\" name=\"failN\" value=\"-1\"/></form>"
        val fields = WebVpnManager.parseFormInputs(html, "fm1")
        assertEquals("abc-123_Xy", fields["execution"])
        assertEquals("-1", fields["failN"])
        assertEquals("", fields["username"])
    }

    @Test
    fun `parses hidden fields from the mobile el-form cas page`() {
        val html = "<div>noise fm0</div>\n<el-form style=\"width:0\" method=\"post\" id=\"fm1\" action=\"login\">\n" +
            "<input type=\"hidden\" id=\"username\" name=\"username\" value=\"\" autocomplete=\"new-username\"/>" +
            "<input type=\"hidden\" name=\"failN\" value=\"-1\"/>" +
            "<input type=\"hidden\" name=\"execution\" value=\"exec-1_AbC\"/>" +
            "</el-form><input type=\"hidden\" name=\"after\" value=\"x\"/>"
        val fields = WebVpnManager.parseFormInputs(html, "fm1")
        assertEquals("exec-1_AbC", fields["execution"])
        assertEquals("-1", fields["failN"])
        assertEquals(null, fields["after"])
    }

    // ---------------------------------------------------------------------------------------------
    // SR-01@r2 percent encoding and base64url
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `percent encoding keeps unreserved characters and encodes utf8`() {
        assertEquals("AZaz09-_.~", WebVpnManager.percentEncode("AZaz09-_.~"))
        assertEquals("a%20b", WebVpnManager.percentEncode("a b"))
        assertEquals("%E7%9B%92%E5%AD%90", WebVpnManager.percentEncode("盒子"))
        assertEquals("%2Ftunnel%3Fa%3D1%26b%3D2", WebVpnManager.percentEncode("/tunnel?a=1&b=2"))
        assertFalse(WebVpnManager.percentEncode("a b").contains('+'))
    }

    @Test
    fun `percent decoding handles utf8 spaces plus signs and special characters`() {
        val original = "盒子 实验室 &/+=?%"
        assertEquals(original, WebVpnManager.percentDecode(WebVpnManager.percentEncode(original)))
        assertEquals("a b", WebVpnManager.percentDecode("a+b"))
        assertEquals("盒子 租", WebVpnManager.percentDecode("%E7%9B%92%E5%AD%90+%E7%A7%9F"))
        assertEquals("", WebVpnManager.percentDecode(""))
        assertThrows(WebVpnException::class.java) { WebVpnManager.percentDecode("%ZZ") }
        assertThrows(WebVpnException::class.java) { WebVpnManager.percentDecode("%E") }
    }

    @Test
    fun `base64url codec emits canonical unpadded text and decodes url-safe variants`() {
        val encoded = WebVpnManager.b64UrlEncode("hello 世界")
        assertFalse(encoded.contains('='))
        assertEquals("hello 世界", WebVpnManager.b64UrlDecode(encoded))
        assertEquals("hello 世界", WebVpnManager.b64UrlDecode(encoded + "=="))
        assertEquals("hello 世界", WebVpnManager.b64UrlDecode(encoded.replace('-', '+').replace('_', '/')))
    }

    // ---------------------------------------------------------------------------------------------
    // SR-01@r2 single device link
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `SR-01 r2 canonical device link is built character for character`() {
        assertEquals(canonicalDeviceLink, WebVpnManager.buildDeviceLink(canonicalDevice))
    }

    @Test
    fun `SR-01 r2 canonical device link parses to expected fields`() {
        val parsed = WebVpnManager.parseDeviceLink(canonicalDeviceLink)
        assertEquals("盒子", parsed.name)
        assertEquals("webvpn.hnust.edu.cn", parsed.portalHost)
        assertEquals("10.0.0.1", parsed.targetHost)
        assertEquals(12333, parsed.wsPort)
        assertEquals("/tunnel", parsed.wsPath)
        assertEquals("11111111-1111-4111-8111-111111111111", parsed.uuid)
        assertNotNull(parsed.id)
        assertTrue(parsed.id.isNotBlank())

        val payload = WebVpnManager.parseSharePayload(canonicalDeviceLink)
        assertTrue(payload is WebVpnManager.SharePayload.Device)
        assertEquals("盒子", (payload as WebVpnManager.SharePayload.Device).device.name)
    }

    @Test
    fun `device link round trips utf8 spaces and special characters in name`() {
        val device = canonicalDevice.copy(name = "我的 盒子 & A/B+测试")
        val link = WebVpnManager.buildDeviceLink(device)
        assertTrue(link.contains("name=%E6%88%91%E7%9A%84%20%E7%9B%92%E5%AD%90%20%26%20A%2FB%2B%E6%B5%8B%E8%AF%95"))
        val parsed = WebVpnManager.parseDeviceLink(link)
        assertEquals("我的 盒子 & A/B+测试", parsed.name)
        assertEquals(device.targetHost, parsed.targetHost)
        assertEquals(device.wsPort, parsed.wsPort)
        assertEquals(device.wsPath, parsed.wsPath)
        assertEquals(device.uuid, parsed.uuid)
        assertEquals(link, WebVpnManager.buildDeviceLink(parsed))
    }

    @Test
    fun `device link parser accepts plus as space and defaults portal and name`() {
        val noPortal = "webvpn2vpn://device?v=1&name=A+B&host=10.0.0.2&port=12333&path=%2Ftunnel&uuid=11111111-1111-4111-8111-111111111111"
        val parsed = WebVpnManager.parseDeviceLink(noPortal)
        assertEquals("A B", parsed.name)
        assertEquals(WebVpnManager.DEFAULT_PORTAL_HOST, parsed.portalHost)

        val noName = "webvpn2vpn://device?v=1&host=10.0.0.2&port=12333&path=%2Ftunnel&uuid=11111111-1111-4111-8111-111111111111"
        assertEquals("10.0.0.2", WebVpnManager.parseDeviceLink(noName).name)
    }

    @Test
    fun `device link parser rejects bad scheme host version fields and generic links`() {
        val bad = listOf(
            "",
            "not a link",
            "vmess://eyJhZGQiOiIxMC4wLjAuMSJ9",
            "vless://11111111-1111-4111-8111-111111111111@10.0.0.1:443?encryption=none",
            "https://example.com/sub",
            "webvpn2vpn://import?d=abc",
            "webvpn2vpn://import",
            "webvpn2vpn://other?v=1&host=10.0.0.1&port=1&path=%2Ftunnel&uuid=11111111-1111-4111-8111-111111111111",
            "webvpn2vpn://device?v=2&name=x&host=10.0.0.1&port=1&path=%2Ftunnel&uuid=11111111-1111-4111-8111-111111111111",
            "webvpn2vpn://device?name=x&host=10.0.0.1&port=1&path=%2Ftunnel&uuid=11111111-1111-4111-8111-111111111111",
            "webvpn2vpn://device?v=1&name=x&port=1&path=%2Ftunnel&uuid=11111111-1111-4111-8111-111111111111",
            "webvpn2vpn://device?v=1&name=x&host=10.0.0.1&path=%2Ftunnel&uuid=11111111-1111-4111-8111-111111111111",
            "webvpn2vpn://device?v=1&name=x&host=10.0.0.1&port=1&uuid=11111111-1111-4111-8111-111111111111",
            "webvpn2vpn://device?v=1&name=x&host=10.0.0.1&port=1&path=%2Ftunnel",
            "webvpn2vpn://device?v=1&name=x&host=10.0.0.1&port=0&path=%2Ftunnel&uuid=11111111-1111-4111-8111-111111111111",
            "webvpn2vpn://device?v=1&name=x&host=10.0.0.1&port=70000&path=%2Ftunnel&uuid=11111111-1111-4111-8111-111111111111",
            "webvpn2vpn://device?v=1&name=x&host=10.0.0.1&port=abc&path=%2Ftunnel&uuid=11111111-1111-4111-8111-111111111111",
            "webvpn2vpn://device?v=1&name=x&host=10.0.0.1&port=1&path=%2Ftunnel&uuid=not-a-uuid",
            "webvpn2vpn://device?v=1&name=x&host=10.0.0.1&port=1&path=%2Ftunnel&uuid=11111111-1111-4111-8111-111111111111&x=%ZZ",
            "webvpn2vpn://group?v=1&name=x&devices=W10"
        )
        bad.forEach { input ->
            val ex = assertThrows(WebVpnException::class.java, { WebVpnManager.parseDeviceLink(input) }, input)
            assertTrue(ex.message?.isNotBlank() == true, "expected readable message for: $input")
        }
    }

    // ---------------------------------------------------------------------------------------------
    // SR-02 normalizeDevice
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `normalizeDevice normalizes valid input`() {
        val normalized = WebVpnManager.normalizeDevice(
            WebVpnManager.WebVpnDevice(
                id = "  ",
                name = "  ",
                portalHost = " HTTPS://WebVPN.HNUST.EDU.CN/ ",
                targetHost = " HTTP://10.0.0.1/ ",
                wsPort = 12333,
                wsPath = "tunnel",
                uuid = "11111111-1111-4111-8111-111111111111"
            )
        )
        assertEquals("webvpn.hnust.edu.cn", normalized.portalHost)
        assertEquals("10.0.0.1", normalized.name)
        assertEquals("10.0.0.1", normalized.targetHost)
        assertEquals(12333, normalized.wsPort)
        assertEquals("/tunnel", normalized.wsPath)
        assertEquals("11111111-1111-4111-8111-111111111111", normalized.uuid)
        assertTrue(
            Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$").matches(normalized.id)
        )
    }

    @Test
    fun `normalizeDevice keeps provided id and name and defaults portal`() {
        val normalized = WebVpnManager.normalizeDevice(
            canonicalDevice.copy(id = "fixed-id", name = " 盒子 ", portalHost = "", wsPath = "/tunnel")
        )
        assertEquals("fixed-id", normalized.id)
        assertEquals("盒子", normalized.name)
        assertEquals(WebVpnManager.DEFAULT_PORTAL_HOST, normalized.portalHost)
        assertEquals("/tunnel", normalized.wsPath)
    }

    @Test
    fun `normalizeDevice rejects invalid fields`() {
        val invalid = listOf(
            canonicalDevice.copy(targetHost = ""),
            canonicalDevice.copy(targetHost = "bad host!"),
            canonicalDevice.copy(portalHost = "bad host!"),
            canonicalDevice.copy(wsPort = 0),
            canonicalDevice.copy(wsPort = 65536),
            canonicalDevice.copy(wsPath = ""),
            canonicalDevice.copy(wsPath = "/bad path"),
            canonicalDevice.copy(wsPath = "/" + "a".repeat(64)),
            canonicalDevice.copy(uuid = "11111111-1111-4111-8111-11111111111"),
            canonicalDevice.copy(uuid = "zz26b12c-79fc-4e82-ad0d-efa00fb93071")
        )
        invalid.forEach { device ->
            val ex = assertThrows(WebVpnException::class.java) {
                WebVpnManager.normalizeDevice(device)
            }
            assertTrue(ex.message?.isNotBlank() == true)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Routing settings (pure)
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `cidr validation accepts valid boundaries and rejects malformed ranges`() {
        listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "0.0.0.0/0", "255.255.255.255/32", "10.1.2.3/24")
            .forEach { assertEquals(it, WebVpnManager.validateCidr(it)) }

        val invalid = listOf(
            "",
            "10.0.0.0",
            "10.0.0/8",
            "10.0.0.256/8",
            "256.0.0.0/8",
            "10.0.0.0/33",
            "-1.0.0.0/8",
            "10.0.0.0/-1",
            "10.0.0.0/ 8",
            "10.0.0.0/8/1"
        )
        invalid.forEach { cidr ->
            val ex = assertThrows(WebVpnException::class.java, { WebVpnManager.validateCidr(cidr) }, cidr)
            assertTrue(ex.message?.isNotBlank() == true)
        }
    }

    @Test
    fun `split cidr validation trims deduplicates and requires at least one`() {
        assertEquals(
            listOf("10.0.0.0/8", "172.16.0.0/12"),
            WebVpnManager.validateSplitCidrs(listOf(" 10.0.0.0/8 ", "", "172.16.0.0/12"))
        )
        val duplicate = assertThrows(WebVpnException::class.java) {
            WebVpnManager.validateSplitCidrs(listOf("10.0.0.0/8", "10.0.0.0/8"))
        }
        assertTrue(duplicate.message?.isNotBlank() == true)
        val empty = assertThrows(WebVpnException::class.java) {
            WebVpnManager.validateSplitCidrs(emptyList())
        }
        assertTrue(empty.message?.contains("至少") == true)
        assertEquals(empty.message, assertThrows(WebVpnException::class.java) {
            WebVpnManager.validateSplitCidrs(listOf("  ", ""))
        }.message)
    }

    @Test
    fun `route mode and cidr json helpers round trip and fall back to defaults`() {
        assertEquals("split", WebVpnManager.routeModeFromRaw(null))
        assertEquals("split", WebVpnManager.routeModeFromRaw(""))
        assertEquals("split", WebVpnManager.routeModeFromRaw(" split "))
        assertEquals("split", WebVpnManager.routeModeFromRaw("bogus"))
        assertEquals("global", WebVpnManager.routeModeFromRaw(" GLOBAL "))
        assertEquals("global", WebVpnManager.normalizeRouteMode("global"))
        assertThrows(WebVpnException::class.java) { WebVpnManager.normalizeRouteMode("proxy") }

        assertEquals(canonicalCidrs, WebVpnManager.DEFAULT_SPLIT_CIDRS)
        assertEquals(canonicalCidrs, WebVpnManager.splitCidrsFromRaw(null))
        assertEquals(canonicalCidrs, WebVpnManager.splitCidrsFromRaw(""))
        assertEquals(canonicalCidrs, WebVpnManager.splitCidrsFromRaw("not json"))
        assertEquals(canonicalCidrs, WebVpnManager.splitCidrsFromRaw("{}"))
        assertEquals(canonicalCidrs, WebVpnManager.splitCidrsFromRaw("[]"))
        assertEquals(canonicalCidrs, WebVpnManager.splitCidrsFromRaw("[\"  \", \"\"]"))

        val custom = listOf("10.0.0.0/8", "192.168.1.0/24")
        val json = WebVpnManager.splitCidrsToJson(custom)
        assertEquals("[\"10.0.0.0/8\",\"192.168.1.0/24\"]", json)
        assertEquals(custom, WebVpnManager.splitCidrsFromRaw(json))
    }

    // ---------------------------------------------------------------------------------------------
    // SR-03 buildVlessConfig
    // ---------------------------------------------------------------------------------------------

    private fun parseObject(json: String) = JsonParser.parseString(json).asJsonObject

    @Test
    fun `buildVlessConfig split mode routes cidrs through proxy and keeps direct default`() {
        val cfg = parseObject(
            WebVpnManager.buildVlessConfig("TICKET-abc-123", 10808, canonicalDevice, WebVpnManager.ROUTE_SPLIT, canonicalCidrs)
        )

        assertEquals("盒子", cfg.get("remarks").asString)

        val inbound = cfg.getAsJsonArray("inbounds")[0].asJsonObject
        assertEquals("socks", inbound.get("tag").asString)
        assertEquals("127.0.0.1", inbound.get("listen").asString)
        assertEquals(10808, inbound.get("port").asInt)
        assertEquals("socks", inbound.get("protocol").asString)
        val inSettings = inbound.getAsJsonObject("settings")
        assertEquals("noauth", inSettings.get("auth").asString)
        assertTrue(inSettings.get("udp").asBoolean)
        val sniffing = inbound.getAsJsonObject("sniffing")
        assertTrue(sniffing.get("enabled").asBoolean)
        assertEquals(
            listOf("http", "tls", "quic"),
            sniffing.getAsJsonArray("destOverride").map { it.asString }
        )

        val outbounds = cfg.getAsJsonArray("outbounds")
        assertEquals(2, outbounds.size())
        val direct = outbounds[0].asJsonObject
        val proxy = outbounds[1].asJsonObject
        assertEquals("direct", direct.get("tag").asString)
        assertEquals("freedom", direct.get("protocol").asString)
        assertEquals("proxy", proxy.get("tag").asString)
        assertEquals("vless", proxy.get("protocol").asString)

        val vnext = proxy.getAsJsonObject("settings").getAsJsonArray("vnext")[0].asJsonObject
        assertEquals("webvpn.hnust.edu.cn", vnext.get("address").asString)
        assertEquals(443, vnext.get("port").asInt)
        val user = vnext.getAsJsonArray("users")[0].asJsonObject
        assertEquals("11111111-1111-4111-8111-111111111111", user.get("id").asString)
        assertEquals("none", user.get("encryption").asString)

        val stream = proxy.getAsJsonObject("streamSettings")
        assertEquals("ws", stream.get("network").asString)
        assertEquals("tls", stream.get("security").asString)
        val tls = stream.getAsJsonObject("tlsSettings")
        assertEquals("webvpn.hnust.edu.cn", tls.get("serverName").asString)
        assertEquals(listOf("http/1.1"), tls.getAsJsonArray("alpn").map { it.asString })
        assertFalse(tls.get("allowInsecure").asBoolean)
        val ws = stream.getAsJsonObject("wsSettings")
        assertEquals(
            "/ws-12333/${WebVpnManager.hostToken("10.0.0.1")}/tunnel",
            ws.get("path").asString
        )
        assertEquals(
            "wengine_vpn_ticketwebvpn_hnust_edu_cn=TICKET-abc-123",
            ws.getAsJsonObject("headers").get("Cookie").asString
        )

        val routing = cfg.getAsJsonObject("routing")
        assertEquals("AsIs", routing.get("domainStrategy").asString)
        val rules = routing.getAsJsonArray("rules")
        assertEquals(1, rules.size())
        val rule = rules[0].asJsonObject
        assertEquals("field", rule.get("type").asString)
        assertEquals("proxy", rule.get("outboundTag").asString)
        assertEquals(canonicalCidrs, rule.getAsJsonArray("ip").map { it.asString })
    }

    @Test
    fun `buildVlessConfig global mode uses proxy by default and has no routing`() {
        val cfg = parseObject(
            WebVpnManager.buildVlessConfig("TICKET-xyz", 10808, canonicalDevice, WebVpnManager.ROUTE_GLOBAL, emptyList())
        )

        val outbounds = cfg.getAsJsonArray("outbounds")
        assertEquals(2, outbounds.size())
        assertEquals("proxy", outbounds[0].asJsonObject.get("tag").asString)
        assertEquals("direct", outbounds[1].asJsonObject.get("tag").asString)
        assertFalse(cfg.has("routing"))

        val ws = outbounds[0].asJsonObject
            .getAsJsonObject("streamSettings")
            .getAsJsonObject("wsSettings")
        assertEquals(
            "/ws-12333/${WebVpnManager.hostToken("10.0.0.1")}/tunnel",
            ws.get("path").asString
        )
        assertEquals(
            "wengine_vpn_ticketwebvpn_hnust_edu_cn=TICKET-xyz",
            ws.getAsJsonObject("headers").get("Cookie").asString
        )
    }

    // ---------------------------------------------------------------------------------------------
    // SR-01@r2 group link
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `SR-01 r2 canonical group link is built character for character`() {
        val link = WebVpnManager.buildGroupLink("盒子分组", listOf(canonicalDevice, secondDevice))
        assertEquals(canonicalGroupLink, link)
    }

    @Test
    fun `SR-01 r2 canonical group link parses name and device order`() {
        val group = WebVpnManager.parseGroupLink(canonicalGroupLink)
        assertEquals("盒子分组", group.name)
        assertEquals(2, group.devices.size)
        assertEquals("盒子", group.devices[0].name)
        assertEquals("webvpn.hnust.edu.cn", group.devices[0].portalHost)
        assertEquals("10.0.0.1", group.devices[0].targetHost)
        assertEquals(12333, group.devices[0].wsPort)
        assertEquals("/tunnel", group.devices[0].wsPath)
        assertEquals("11111111-1111-4111-8111-111111111111", group.devices[0].uuid)
        assertEquals("实验室", group.devices[1].name)
        assertEquals("192.168.42.1", group.devices[1].targetHost)
        assertEquals(12345, group.devices[1].wsPort)
        assertEquals("/lab", group.devices[1].wsPath)
        assertEquals("22222222-2222-4222-8222-222222222222", group.devices[1].uuid)
        assertNotEquals(group.devices[0].id, group.devices[1].id)

        val payload = WebVpnManager.parseSharePayload(canonicalGroupLink)
        assertTrue(payload is WebVpnManager.SharePayload.Group)
        payload as WebVpnManager.SharePayload.Group
        assertEquals("盒子分组", payload.name)
        assertEquals(2, payload.devices.size)

        // Rebuilding the link keeps the canonical bytes (ids are not encoded).
        assertEquals(canonicalGroupLink, WebVpnManager.buildGroupLink(payload.name, payload.devices))
    }

    @Test
    fun `group link defaults empty group name and preserves utf8 device names`() {
        val device = canonicalDevice.copy(name = "盒子 & 机器 1")
        val link = WebVpnManager.buildGroupLink("  ", listOf(device))
        val group = WebVpnManager.parseGroupLink(link)
        assertEquals("分享分组", group.name)
        assertEquals("盒子 & 机器 1", group.devices[0].name)
        assertEquals(link, WebVpnManager.buildGroupLink(group.name, group.devices))
    }

    @Test
    fun `group link builder rejects empty devices`() {
        val ex = assertThrows(WebVpnException::class.java) {
            WebVpnManager.buildGroupLink("空组", emptyList())
        }
        assertTrue(ex.message?.isNotBlank() == true)
    }

    @Test
    fun `parseSharePayload rejects malformed group links and old formats`() {
        val emptyArrayLink = "webvpn2vpn://group?v=1&name=x&devices=" + WebVpnManager.b64UrlEncode("[]")
        val badElement = "webvpn2vpn://group?v=1&name=x&devices=" +
            WebVpnManager.b64UrlEncode("[{\"name\":\"x\",\"portal\":\"webvpn.hnust.edu.cn\",\"host\":\"10.0.0.1\",\"port\":0,\"path\":\"/t\",\"uuid\":\"11111111-1111-4111-8111-11111111111\"}]")
        val notArray = "webvpn2vpn://group?v=1&name=x&devices=" + WebVpnManager.b64UrlEncode("{}")
        val bad = listOf(
            "",
            "vmess://eyJhZGQiOiIxMC4wLjAuMSJ9",
            "https://example.com/sub",
            "webvpn2vpn://import?d=eyJ2IjoxfQ",
            "webvpn2vpn://group?v=1&name=x",
            "webvpn2vpn://group?v=1&name=x&devices=",
            "webvpn2vpn://group?v=1&name=x&devices=***",
            "webvpn2vpn://group?v=2&name=x&devices=" + WebVpnManager.b64UrlEncode("[]"),
            emptyArrayLink,
            badElement,
            notArray,
            "webvpn2vpn://group?v=1&name=x&devices=" + WebVpnManager.b64UrlEncode("not json")
        )
        bad.forEach { input ->
            val ex = assertThrows(WebVpnException::class.java, { WebVpnManager.parseSharePayload(input) }, input)
            assertTrue(ex.message?.isNotBlank() == true, "expected readable message for: $input")
        }
        val old = assertThrows(WebVpnException::class.java) {
            WebVpnManager.parseSharePayload("webvpn2vpn://import?d=eyJ2IjoxfQ")
        }
        assertTrue(old.message?.contains("旧版") == true)
        val vmess = assertThrows(WebVpnException::class.java) {
            WebVpnManager.parseSharePayload("vmess://eyJhZGQiOiIxMC4wLjAuMSJ9")
        }
        assertTrue(vmess.message?.contains("不是有效的 WebVPN 分享链接") == true)
    }

    // ---------------------------------------------------------------------------------------------
    // Legacy migration parsing (pure)
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `legacy profile json parses devices and ignores routing fields`() {
        val legacy = """
            [
              {"id":"legacy-1","name":"盒子","portal":"webvpn.hnust.edu.cn","host":"10.0.0.1","port":12333,"path":"/tunnel","uuid":"11111111-1111-4111-8111-111111111111","mode":"global","cidrs":["10.0.0.0/8"]},
              {"id":"legacy-2","name":"","portal":"","host":"192.168.42.1","port":12345,"path":"lab","uuid":"11111111-1111-4111-8111-111111111111","mode":"split","cidrs":[]},
              {"id":"bad","name":"坏","portal":"webvpn.hnust.edu.cn","host":"10.0.0.9","port":12333,"path":"/tunnel","uuid":"not-a-uuid"}
            ]
        """.trimIndent()
        val devices = WebVpnManager.legacyDevicesFromJson(legacy)
        assertEquals(2, devices.size)
        assertEquals("legacy-1", devices[0].id)
        assertEquals("盒子", devices[0].name)
        assertEquals("10.0.0.1", devices[0].targetHost)
        assertEquals(12333, devices[0].wsPort)
        assertEquals("/tunnel", devices[0].wsPath)
        assertEquals("11111111-1111-4111-8111-111111111111", devices[0].uuid)
        assertEquals("legacy-2", devices[1].id)
        assertEquals("192.168.42.1", devices[1].name)
        assertEquals(WebVpnManager.DEFAULT_PORTAL_HOST, devices[1].portalHost)
        assertEquals("/lab", devices[1].wsPath)

        assertTrue(WebVpnManager.legacyDevicesFromJson("").isEmpty())
        assertTrue(WebVpnManager.legacyDevicesFromJson("not json").isEmpty())
        assertTrue(WebVpnManager.legacyDevicesFromJson("{}").isEmpty())
    }

    // ---------------------------------------------------------------------------------------------
    // Default local group naming
    // ---------------------------------------------------------------------------------------------

    @Test
    fun `placeholder default group names are detected without touching user group names`() {
        assertTrue(WebVpnManager.isPlaceholderDefaultGroupName("Default"))
        assertTrue(WebVpnManager.isPlaceholderDefaultGroupName("default"))
        assertTrue(WebVpnManager.isPlaceholderDefaultGroupName("  Default  "))
        assertTrue(WebVpnManager.isPlaceholderDefaultGroupName(""))
        assertTrue(WebVpnManager.isPlaceholderDefaultGroupName("   "))
        assertFalse(WebVpnManager.isPlaceholderDefaultGroupName("默认分组"))
        assertFalse(WebVpnManager.isPlaceholderDefaultGroupName("盒子分组"))
        assertFalse(WebVpnManager.isPlaceholderDefaultGroupName("My Default"))
    }
}
