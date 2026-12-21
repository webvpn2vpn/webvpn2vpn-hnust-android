package com.v2ray.ang.handler

import android.util.Base64
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.dto.entities.SubscriptionItem
import com.v2ray.ang.enums.EConfigType
import com.v2ray.ang.util.LogUtil
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Thrown when the WebVPN portal login or config generation fails. */
class WebVpnException(message: String) : Exception(message)

/**
 * HNUST WebVPN (wengine) -> intranet VPN client helpers.
 *
 * - Each intranet device is stored as metadata (`pref_webvpn_devices_v3`) and mirrored as a
 *   native CUSTOM [ProfileItem], so the native profile list shows it like any other config.
 * - Local device groups use native [SubscriptionItem] with an empty URL.
 * - Login sessions are kept in memory only; passwords and tickets are never persisted or logged.
 * - Sharing uses the app-specific `webvpn2vpn://device` and `webvpn2vpn://group` formats.
 */
object WebVpnManager {

    /** Built-in assumption: the school's WebVPN portal domain (editable per device). */
    const val DEFAULT_PORTAL_HOST = "webvpn.hnust.edu.cn"
    const val ROUTE_SPLIT = "split"
    const val ROUTE_GLOBAL = "global"
    const val DEFAULT_GROUP_NAME = "默认分组"
    const val SHARED_GROUP_NAME = "分享分组"
    const val ALL_DEVICES_GROUP_NAME = "全部设备"
    const val SCHEME = "webvpn2vpn"
    const val HOST_DEVICE = "device"
    const val HOST_GROUP = "group"
    val DEFAULT_SPLIT_CIDRS: List<String> = listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16")

    /** wengine ticket cookie name is mechanically derived: prefix + portal host with dots replaced by underscores. */
    fun ticketCookieName(portalHost: String): String = "wengine_vpn_ticket" + portalHost.trim().lowercase().replace('.', '_')
    private const val FAKE_FP = "0123456789abcdef0123456789abcdef"
    private const val TOKEN_KEY = "wrdvpnisthebest!"
    const val LEGACY_FIXED_GUID = "e5b1a9f4-7c2d-4e1a-9a1e-9d6e2b8a7c01"
    private const val UA =
        "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36"

    private const val KEY_DEVICES = "pref_webvpn_devices_v3"
    private const val KEY_LEGACY_PROFILES = "pref_webvpn_profiles_v2"
    private const val KEY_LEGACY_ACTIVE_ID = "pref_webvpn_active_id_v2"
    private const val KEY_USERNAME = "pref_webvpn_username"
    private const val KEY_ROUTE_MODE = "pref_webvpn_route_mode_v1"
    private const val KEY_SPLIT_CIDRS = "pref_webvpn_split_cidrs_v1"

    /** One intranet VLESS device reachable through the WebVPN portal. */
    data class WebVpnDevice(
        var id: String = "",
        var name: String = "",
        var portalHost: String = DEFAULT_PORTAL_HOST,
        var targetHost: String = "",
        var wsPort: Int = 0,
        var wsPath: String = "",
        var uuid: String = ""
    )

    data class GroupPayload(
        val name: String,
        val devices: List<WebVpnDevice>
    )

    sealed interface SharePayload {
        data class Device(val device: WebVpnDevice) : SharePayload
        data class Group(val name: String, val devices: List<WebVpnDevice>) : SharePayload
    }

    data class ImportOutcome(
        val added: Int,
        val updated: Int,
        val groupName: String,
        val groupCreated: Boolean
    )

    data class Session(
        val portalHost: String,
        val username: String,
        val ticket: String
    )

    @Volatile
    private var session: Session? = null

    // ---------------------------------------------------------------------------------------------
    // Device model helpers (pure)
    // ---------------------------------------------------------------------------------------------

    private fun stripHttpScheme(value: String): String {
        val v = value.trim()
        val lower = v.lowercase()
        return when {
            lower.startsWith("https://") -> v.substring(8)
            lower.startsWith("http://") -> v.substring(7)
            else -> v
        }
    }

    internal fun normalizePortalHost(value: String): String {
        val portal = stripHttpScheme(value).trimEnd('/').lowercase()
            .ifEmpty { DEFAULT_PORTAL_HOST }
        if (!Regex("^[a-z0-9.-]+(:\\d+)?$").matches(portal)) {
            throw WebVpnException("门户域名格式无效")
        }
        return portal
    }

    /**
     * Validates and normalizes a device. Missing deployment details are errors, never filled from
     * compiled-in constants. Only the school portal domain falls back to the built-in default.
     */
    fun normalizeDevice(device: WebVpnDevice): WebVpnDevice {
        val portal = normalizePortalHost(device.portalHost)
        val host = stripHttpScheme(device.targetHost).trimEnd('/').trim()
        if (host.isEmpty()) throw WebVpnException("请填写内网主机（IP 或域名）")
        if (!Regex("^[A-Za-z0-9.:\\-]+$").matches(host)) {
            throw WebVpnException("内网主机格式无效（只填 IP/域名）")
        }
        if (device.wsPort !in 1..65535) throw WebVpnException("WS 端口无效（1–65535）")
        var path = device.wsPath.trim()
        if (path.isEmpty()) throw WebVpnException("请填写 WS 路径")
        if (!path.startsWith("/")) path = "/$path"
        if (!Regex("^/[A-Za-z0-9_\\-./]{1,63}$").matches(path)) {
            throw WebVpnException("WS 路径格式无效（以 / 开头，≤64 字符）")
        }
        val uuid = device.uuid.trim()
        if (!Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$").matches(uuid)) {
            throw WebVpnException("VLESS UUID 格式无效")
        }
        val name = device.name.trim().ifEmpty { host }
        val id = device.id.trim().ifEmpty { UUID.randomUUID().toString() }
        return device.copy(
            id = id,
            name = name,
            portalHost = portal,
            targetHost = host,
            wsPath = path,
            uuid = uuid
        )
    }

    private fun sameServer(a: WebVpnDevice, b: WebVpnDevice): Boolean =
        a.portalHost.equals(b.portalHost, true) && a.targetHost == b.targetHost &&
            a.wsPort == b.wsPort && a.wsPath == b.wsPath && a.uuid == b.uuid

    // ---------------------------------------------------------------------------------------------
    // Device metadata persistence
    // ---------------------------------------------------------------------------------------------

    internal fun deviceToJson(device: WebVpnDevice, includeId: Boolean): JsonObject {
        val o = JsonObject()
        if (includeId) o.addProperty("id", device.id)
        o.addProperty("name", device.name)
        o.addProperty("portal", device.portalHost)
        o.addProperty("host", device.targetHost)
        o.addProperty("port", device.wsPort)
        o.addProperty("path", device.wsPath)
        o.addProperty("uuid", device.uuid)
        return o
    }

    private fun strField(o: JsonObject, key: String): String =
        if (o.has(key) && !o.get(key).isJsonNull) try {
            o.get(key).asString.trim()
        } catch (_: Exception) {
            ""
        } else ""

    private fun intField(o: JsonObject, key: String): Int =
        if (o.has(key) && !o.get(key).isJsonNull) try {
            o.get(key).asInt
        } catch (_: Exception) {
            try {
                o.get(key).asString.trim().toInt()
            } catch (_: Exception) {
                0
            }
        } else 0

    internal fun deviceFromJson(o: JsonObject): WebVpnDevice = WebVpnDevice(
        id = strField(o, "id"),
        name = strField(o, "name"),
        portalHost = strField(o, "portal").ifEmpty { DEFAULT_PORTAL_HOST },
        targetHost = strField(o, "host"),
        wsPort = intField(o, "port"),
        wsPath = strField(o, "path"),
        uuid = strField(o, "uuid")
    )

    internal fun deviceFromShareJson(o: JsonObject, id: String = ""): WebVpnDevice = WebVpnDevice(
        id = id,
        name = strField(o, "name"),
        portalHost = strField(o, "portal").ifEmpty { DEFAULT_PORTAL_HOST },
        targetHost = strField(o, "host"),
        wsPort = intField(o, "port"),
        wsPath = strField(o, "path"),
        uuid = strField(o, "uuid")
    )

    internal fun devicesToJson(list: List<WebVpnDevice>): String {
        val arr = JsonArray()
        list.forEach { arr.add(deviceToJson(it, includeId = true)) }
        return arr.toString()
    }

    internal fun devicesFromJson(raw: String): List<WebVpnDevice> {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JsonParser.parseString(raw).asJsonArray
            arr.mapNotNull { el ->
                try {
                    deviceFromJson(el.asJsonObject)
                } catch (_: Exception) {
                    null
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Parses the legacy `pref_webvpn_profiles_v2` payload; mode/cidrs are ignored. */
    fun legacyDevicesFromJson(raw: String): List<WebVpnDevice> {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JsonParser.parseString(raw).asJsonArray
            arr.mapNotNull { el ->
                try {
                    val o = el.asJsonObject
                    normalizeDevice(deviceFromJson(o))
                } catch (_: Exception) {
                    null
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun loadDevices(): List<WebVpnDevice> {
        val raw = MmkvManager.decodeSettingsString(KEY_DEVICES)?.trim().orEmpty()
        return devicesFromJson(raw)
    }

    private fun saveDevices(list: List<WebVpnDevice>) {
        MmkvManager.encodeSettings(KEY_DEVICES, devicesToJson(list))
    }

    fun findDevice(id: String): WebVpnDevice? {
        if (id.isBlank()) return null
        return loadDevices().firstOrNull { it.id == id }
    }

    fun devicesInGroup(groupId: String): List<WebVpnDevice> {
        if (groupId.isBlank()) return emptyList()
        return loadDevices().filter { device ->
            MmkvManager.decodeServerConfig(device.id)?.subscriptionId == groupId
        }
    }

    fun deviceCountInGroup(groupId: String): Int = devicesInGroup(groupId).size

    /** Removes metadata for devices whose native profile no longer exists. */
    fun pruneMissingDevices(existingGuids: Set<String>) {
        val devices = loadDevices()
        val kept = devices.filter { it.id in existingGuids }
        if (kept.size != devices.size) {
            saveDevices(kept)
        }
    }

    fun toProfileItem(
        device: WebVpnDevice,
        subscriptionId: String,
        existing: ProfileItem? = null
    ): ProfileItem {
        val item = existing?.copy() ?: ProfileItem.create(EConfigType.CUSTOM)
        return item.copy(
            configType = EConfigType.CUSTOM,
            remarks = device.name,
            server = device.portalHost,
            serverPort = "443",
            description = "${device.targetHost}:${device.wsPort}",
            subscriptionId = subscriptionId
        )
    }

    private fun validGroupId(groupId: String?): String? =
        groupId?.takeIf { it.isNotBlank() && MmkvManager.decodeSubscription(it) != null }

    /**
     * Saves device metadata and its native CUSTOM profile. When [subscriptionId] is null the
     * existing group (or the default group for a new device) is kept.
     */
    fun saveDevice(device: WebVpnDevice, subscriptionId: String? = null): WebVpnDevice {
        val norm = normalizeDevice(device)
        val devices = loadDevices().toMutableList()
        val idx = devices.indexOfFirst { it.id == norm.id }
        val existing = if (idx >= 0) devices[idx] else null
        val existingProfile = MmkvManager.decodeServerConfig(norm.id)
        val existingGroup = existingProfile?.subscriptionId
        val targetGroup = when {
            subscriptionId != null -> validGroupId(subscriptionId) ?: ensureDefaultGroup()
            !existingGroup.isNullOrBlank() -> validGroupId(existingGroup) ?: ensureDefaultGroup()
            else -> ensureDefaultGroup()
        }
        val oldGroup = existingProfile?.subscriptionId.orEmpty()
        if (oldGroup.isNotBlank() && oldGroup != targetGroup && existingProfile != null) {
            val oldList = MmkvManager.decodeServerList(oldGroup)
            if (oldList.remove(norm.id)) {
                MmkvManager.encodeServerList(oldList, oldGroup)
            }
        }
        if (idx >= 0) devices[idx] = norm else devices.add(norm)
        saveDevices(devices)
        val item = toProfileItem(norm, targetGroup, existingProfile)
        MmkvManager.encodeServerConfig(norm.id, item)
        refreshRawIfLoggedIn(norm)
        LogUtil.w(AppConfig.TAG, "WebVpnManager: device saved (id=${norm.id})")
        return norm
    }

    fun deleteDevice(id: String) {
        if (id.isBlank()) return
        val devices = loadDevices()
        val kept = devices.filter { it.id != id }
        if (kept.size != devices.size) saveDevices(kept)
        if (MmkvManager.decodeServerConfig(id) != null) {
            MmkvManager.removeServer(id)
        }
    }

    private fun refreshRawIfLoggedIn(device: WebVpnDevice) {
        if (!isLoggedIn(device.portalHost)) return
        runCatching {
            prepareDeviceRaw(device)
        }.onFailure {
            LogUtil.e(AppConfig.TAG, "WebVpnManager: failed to refresh config for device ${device.id}", it)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Local groups (native SubscriptionItem with an empty URL)
    // ---------------------------------------------------------------------------------------------

    internal fun isPlaceholderDefaultGroupName(remarks: String): Boolean {
        val trimmed = remarks.trim()
        return trimmed.isEmpty() || trimmed.equals("Default", ignoreCase = true)
    }

    fun ensureDefaultGroup(): String {
        val subscriptions = MmkvManager.decodeSubscriptions()
        if (subscriptions.isNotEmpty()) {
            val existingDefault = subscriptions.firstOrNull {
                it.subscription.url.isBlank() &&
                    it.subscription.remarks.trim() == DEFAULT_GROUP_NAME
            }
            if (existingDefault != null) return existingDefault.guid
            val placeholder = subscriptions.firstOrNull {
                it.subscription.url.isBlank() &&
                    isPlaceholderDefaultGroupName(it.subscription.remarks)
            }
            if (placeholder != null) {
                MmkvManager.encodeSubscription(
                    placeholder.guid,
                    placeholder.subscription.copy(remarks = DEFAULT_GROUP_NAME)
                )
                return placeholder.guid
            }
            val local = subscriptions.firstOrNull { it.subscription.url.isBlank() }
            return (local ?: subscriptions.first()).guid
        }
        val guid = UUID.randomUUID().toString()
        MmkvManager.encodeSubscription(guid, SubscriptionItem(remarks = DEFAULT_GROUP_NAME, url = ""))
        return guid
    }

    fun ensureGroup(name: String): String {
        val clean = name.trim().ifEmpty { SHARED_GROUP_NAME }
        MmkvManager.decodeSubscriptions().firstOrNull {
            it.subscription.url.isBlank() && it.subscription.remarks.trim() == clean
        }?.let { return it.guid }
        val guid = UUID.randomUUID().toString()
        MmkvManager.encodeSubscription(
            guid,
            SubscriptionItem(remarks = clean, url = "")
        )
        return guid
    }

    fun groupName(groupId: String): String {
        if (groupId.isBlank()) return SHARED_GROUP_NAME
        return MmkvManager.decodeSubscription(groupId)?.remarks?.trim().orEmpty()
            .ifEmpty { SHARED_GROUP_NAME }
    }

    // ---------------------------------------------------------------------------------------------
    // Global routing settings
    // ---------------------------------------------------------------------------------------------

    private val CIDR_REGEX = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})/(\\d{1,2})$")

    /** Validates one IPv4 CIDR; returns the trimmed value or throws [WebVpnException]. */
    fun validateCidr(cidr: String): String {
        val clean = cidr.trim()
        val m = CIDR_REGEX.matchEntire(clean)
            ?: throw WebVpnException("内网网段格式无效：$clean（示例 10.0.0.0/8）")
        val octetsOk = (1..4).all { m.groupValues[it].toInt() in 0..255 }
        val prefixOk = m.groupValues[5].toInt() in 0..32
        if (!octetsOk || !prefixOk) {
            throw WebVpnException("内网网段超出范围：$clean（IPv4 每段 0–255，前缀 0–32）")
        }
        return clean
    }

    /** Validates a split-tunnel CIDR list: deduplicated, at least one entry. */
    fun validateSplitCidrs(cidrs: List<String>): List<String> {
        val result = mutableListOf<String>()
        cidrs.map { it.trim() }.filter { it.isNotEmpty() }.forEach { cidr ->
            val valid = validateCidr(cidr)
            if (result.any { it == valid }) throw WebVpnException("内网网段重复：$valid")
            result.add(valid)
        }
        if (result.isEmpty()) throw WebVpnException("仅内网模式至少需要一条内网网段")
        return result
    }

    fun normalizeRouteMode(mode: String): String = when (mode.trim().lowercase()) {
        "", ROUTE_SPLIT -> ROUTE_SPLIT
        ROUTE_GLOBAL -> ROUTE_GLOBAL
        else -> throw WebVpnException("路由模式无效（仅支持 split/global）")
    }

    fun routeModeFromRaw(raw: String?): String = try {
        normalizeRouteMode(raw.orEmpty())
    } catch (_: Exception) {
        ROUTE_SPLIT
    }

    fun splitCidrsToJson(cidrs: List<String>): String {
        val arr = JsonArray()
        cidrs.forEach { arr.add(it) }
        return arr.toString()
    }

    fun splitCidrsFromRaw(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return DEFAULT_SPLIT_CIDRS
        return try {
            val parsed = JsonParser.parseString(raw).asJsonArray
                .map { it.asString.trim() }
                .filter { it.isNotEmpty() }
            if (parsed.isEmpty()) DEFAULT_SPLIT_CIDRS else parsed
        } catch (_: Exception) {
            DEFAULT_SPLIT_CIDRS
        }
    }

    fun getRouteMode(): String {
        val raw = MmkvManager.decodeSettingsString(KEY_ROUTE_MODE)
        val mode = routeModeFromRaw(raw)
        if (raw != mode) {
            MmkvManager.encodeSettings(KEY_ROUTE_MODE, mode)
        }
        return mode
    }

    fun setRouteMode(mode: String) {
        val normalized = normalizeRouteMode(mode)
        MmkvManager.encodeSettings(KEY_ROUTE_MODE, normalized)
    }

    fun getSplitCidrs(): List<String> {
        val raw = MmkvManager.decodeSettingsString(KEY_SPLIT_CIDRS)
        val cidrs = try {
            validateSplitCidrs(splitCidrsFromRaw(raw))
        } catch (_: Exception) {
            DEFAULT_SPLIT_CIDRS
        }
        if (raw.isNullOrBlank()) {
            MmkvManager.encodeSettings(KEY_SPLIT_CIDRS, splitCidrsToJson(cidrs))
        }
        return cidrs
    }

    fun setSplitCidrs(cidrs: List<String>) {
        val valid = validateSplitCidrs(cidrs)
        MmkvManager.encodeSettings(KEY_SPLIT_CIDRS, splitCidrsToJson(valid))
    }

    // ---------------------------------------------------------------------------------------------
    // Login session (memory only)
    // ---------------------------------------------------------------------------------------------

    fun loadUsername(): String =
        MmkvManager.decodeSettingsString(KEY_USERNAME)?.trim().orEmpty()

    fun saveUsername(username: String) {
        MmkvManager.encodeSettings(KEY_USERNAME, username.trim())
    }

    fun currentSession(): Session? = session

    fun isLoggedIn(portalHost: String): Boolean {
        val s = session ?: return false
        val portal = try {
            normalizePortalHost(portalHost)
        } catch (_: Exception) {
            return false
        }
        return s.portalHost == portal && s.ticket.isNotBlank()
    }

    fun setSession(portalHost: String, username: String, ticket: String) {
        session = Session(normalizePortalHost(portalHost), username.trim(), ticket)
    }

    fun clearSession() {
        session = null
        LogUtil.w(AppConfig.TAG, "WebVpnManager: logout")
    }

    /**
     * Logs in to the portal, remembers the student ID and keeps the session ticket in memory.
     * Blocking call - run it off the main thread. Never logs the password or the ticket.
     */
    fun loginForPortal(username: String, password: String, portalHost: String): String {
        val portal = normalizePortalHost(portalHost)
        val user = username.trim()
        return try {
            val ticket = login(user, password, portal)
            saveUsername(user)
            setSession(portal, user, ticket)
            LogUtil.w(AppConfig.TAG, "WebVpnManager: login ok (portal=$portal)")
            ticket
        } catch (e: Exception) {
            LogUtil.e(AppConfig.TAG, "WebVpnManager: login fail (portal=$portal)")
            throw e
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Share format (SR-01@r2)
    // ---------------------------------------------------------------------------------------------

    private fun isUnreserved(b: Int): Boolean =
        (b in 'A'.code..'Z'.code) || (b in 'a'.code..'z'.code) || (b in '0'.code..'9'.code) ||
            b == '-'.code || b == '_'.code || b == '.'.code || b == '~'.code

    fun percentEncode(value: String): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder(bytes.size)
        for (raw in bytes) {
            val b = raw.toInt() and 0xFF
            if (isUnreserved(b)) {
                sb.append(b.toChar())
            } else {
                sb.append('%')
                sb.append("0123456789ABCDEF"[b ushr 4])
                sb.append("0123456789ABCDEF"[b and 0x0F])
            }
        }
        return sb.toString()
    }

    private fun hexValue(c: Char): Int = when (c) {
        in '0'..'9' -> c - '0'
        in 'a'..'f' -> c - 'a' + 10
        in 'A'..'F' -> c - 'A' + 10
        else -> -1
    }

    fun percentDecode(value: String): String {
        val out = ByteArrayOutputStream()
        val plain = StringBuilder()
        fun flushPlain() {
            if (plain.isNotEmpty()) {
                out.write(plain.toString().toByteArray(Charsets.UTF_8))
                plain.clear()
            }
        }
        var i = 0
        while (i < value.length) {
            val c = value[i]
            when {
                c == '+' -> {
                    flushPlain()
                    out.write(' '.code)
                    i++
                }

                c == '%' -> {
                    if (i + 2 >= value.length) throw WebVpnException("分享链接编码无效")
                    val hi = hexValue(value[i + 1])
                    val lo = hexValue(value[i + 2])
                    if (hi < 0 || lo < 0) throw WebVpnException("分享链接编码无效")
                    flushPlain()
                    out.write((hi shl 4) or lo)
                    i += 3
                }

                else -> {
                    plain.append(c)
                    i++
                }
            }
        }
        flushPlain()
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private const val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    fun b64UrlEncode(text: String): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder((bytes.size + 2) / 3 * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val b1 = if (i + 1 < bytes.size) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < bytes.size) bytes[i + 2].toInt() and 0xFF else 0
            val n = (b0 shl 16) or (b1 shl 8) or b2
            sb.append(B64_ALPHABET[(n ushr 18) and 63])
            sb.append(B64_ALPHABET[(n ushr 12) and 63])
            if (i + 1 < bytes.size) sb.append(B64_ALPHABET[(n ushr 6) and 63])
            if (i + 2 < bytes.size) sb.append(B64_ALPHABET[n and 63])
            i += 3
        }
        return sb.toString()
    }

    fun b64UrlDecode(text: String): String? {
        val s = text.trim().trimEnd('=')
        if (s.isEmpty()) return null
        val out = ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (c in s) {
            val idx = B64_ALPHABET.indexOf(c)
            val value = when {
                idx >= 0 -> idx
                c == '+' -> 62
                c == '/' -> 63
                else -> return null
            }
            buffer = (buffer shl 6) or value
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buffer ushr bits) and 0xFF)
            }
        }
        return try {
            String(out.toByteArray(), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun buildDeviceLink(device: WebVpnDevice): String {
        val norm = normalizeDevice(device)
        return buildString {
            append(SCHEME).append("://").append(HOST_DEVICE).append("?v=1")
            append("&name=").append(percentEncode(norm.name))
            append("&portal=").append(percentEncode(norm.portalHost))
            append("&host=").append(percentEncode(norm.targetHost))
            append("&port=").append(norm.wsPort)
            append("&path=").append(percentEncode(norm.wsPath))
            append("&uuid=").append(percentEncode(norm.uuid))
        }
    }

    fun buildGroupLink(name: String, devices: List<WebVpnDevice>): String {
        if (devices.isEmpty()) throw WebVpnException("分组内没有设备，无法分享")
        val normalized = devices.map { normalizeDevice(it) }
        val array = JsonArray()
        normalized.forEach { array.add(deviceToJson(it, includeId = false)) }
        val encodedDevices = b64UrlEncode(array.toString())
        val groupName = name.trim().ifEmpty { SHARED_GROUP_NAME }
        return "$SCHEME://$HOST_GROUP?v=1&name=${percentEncode(groupName)}&devices=$encodedDevices"
    }

    private fun splitLink(text: String): Pair<String, String> {
        val trimmed = text.trim()
        val schemeIdx = trimmed.indexOf("://")
        if (schemeIdx <= 0) throw WebVpnException("不是有效的 WebVPN 分享链接")
        val scheme = trimmed.substring(0, schemeIdx).lowercase()
        if (scheme != SCHEME) {
            throw WebVpnException("不是有效的 WebVPN 分享链接（仅支持 webvpn2vpn://device 或 group）")
        }
        val rest = trimmed.substring(schemeIdx + 3)
        val authority = rest.substringBefore('?').substringBefore('#').lowercase()
        if (authority == "import") throw WebVpnException("旧版分享链接已失效，请重新获取")
        return authority to rest
    }

    private fun parseQuery(rest: String): Map<String, String> {
        val queryIdx = rest.indexOf('?')
        if (queryIdx < 0) return emptyMap()
        val query = rest.substring(queryIdx + 1).substringBefore('#')
        val map = linkedMapOf<String, String>()
        query.split('&').forEach { part ->
            if (part.isEmpty()) return@forEach
            val key = part.substringBefore('=')
            val value = if (part.contains('=')) part.substringAfter('=') else ""
            map[percentDecode(key)] = percentDecode(value)
        }
        return map
    }

    private fun requireVersion(map: Map<String, String>) {
        val v = map["v"] ?: throw WebVpnException("分享链接缺少版本参数")
        if (v != "1") throw WebVpnException("不支持的分享链接版本：$v")
    }

    private fun deviceFromQuery(map: Map<String, String>): WebVpnDevice {
        requireVersion(map)
        val host = map["host"].orEmpty().trim()
        if (host.isEmpty()) throw WebVpnException("分享链接缺少 host")
        val portRaw = map["port"].orEmpty().trim()
        if (portRaw.isEmpty()) throw WebVpnException("分享链接缺少 port")
        val port = portRaw.toIntOrNull() ?: throw WebVpnException("WS 端口无效（1–65535）")
        val path = map["path"].orEmpty().trim()
        if (path.isEmpty()) throw WebVpnException("分享链接缺少 path")
        val uuid = map["uuid"].orEmpty().trim()
        if (uuid.isEmpty()) throw WebVpnException("分享链接缺少 uuid")
        val device = WebVpnDevice(
            id = "",
            name = map["name"].orEmpty(),
            portalHost = map["portal"].orEmpty().ifBlank { DEFAULT_PORTAL_HOST },
            targetHost = host,
            wsPort = port,
            wsPath = path,
            uuid = uuid
        )
        return normalizeDevice(device)
    }

    fun parseDeviceLink(text: String): WebVpnDevice {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) throw WebVpnException("不是有效的 WebVPN 分享链接")
        val (authority, rest) = splitLink(trimmed)
        if (authority == HOST_GROUP) {
            throw WebVpnException("不是有效的设备分享链接")
        }
        if (authority != HOST_DEVICE) throw WebVpnException("不是有效的 WebVPN 分享链接")
        return deviceFromQuery(parseQuery(rest))
    }

    fun parseGroupLink(text: String): GroupPayload {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) throw WebVpnException("不是有效的 WebVPN 分享链接")
        val (authority, rest) = splitLink(trimmed)
        if (authority != HOST_GROUP) throw WebVpnException("不是有效的分组分享链接")
        val map = parseQuery(rest)
        requireVersion(map)
        val rawDevices = map["devices"].orEmpty()
        if (rawDevices.isBlank()) throw WebVpnException("分组链接缺少 devices 参数")
        val json = b64UrlDecode(rawDevices) ?: throw WebVpnException("分组链接编码无效")
        val array = try {
            JsonParser.parseString(json).asJsonArray
        } catch (_: Exception) {
            throw WebVpnException("分组链接内容无效")
        }
        if (array.size() == 0) throw WebVpnException("分组链接中没有设备")
        val devices = array.mapIndexed { _, el ->
            val obj = try {
                el.asJsonObject
            } catch (_: Exception) {
                throw WebVpnException("分组链接中的设备格式无效")
            }
            val host = strField(obj, "host")
            if (host.isEmpty()) throw WebVpnException("分组链接中的设备缺少 host")
            if (!obj.has("port") || obj.get("port").isJsonNull) {
                throw WebVpnException("分组链接中的设备缺少 port")
            }
            val path = strField(obj, "path")
            if (path.isEmpty()) throw WebVpnException("分组链接中的设备缺少 path")
            val uuid = strField(obj, "uuid")
            if (uuid.isEmpty()) throw WebVpnException("分组链接中的设备缺少 uuid")
            val port = try {
                obj.get("port").asInt
            } catch (_: Exception) {
                throw WebVpnException("分组链接中的设备端口无效")
            }
            val device = WebVpnDevice(
                id = "",
                name = strField(obj, "name"),
                portalHost = strField(obj, "portal").ifEmpty { DEFAULT_PORTAL_HOST },
                targetHost = host,
                wsPort = port,
                wsPath = path,
                uuid = uuid
            )
            normalizeDevice(device)
        }
        val name = map["name"].orEmpty().trim().ifEmpty { SHARED_GROUP_NAME }
        return GroupPayload(name, devices)
    }

    fun parseSharePayload(text: String): SharePayload {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) throw WebVpnException("不是有效的 WebVPN 分享链接")
        val (authority, rest) = splitLink(trimmed)
        return when (authority) {
            HOST_DEVICE -> SharePayload.Device(deviceFromQuery(parseQuery(rest)))
            HOST_GROUP -> {
                val group = parseGroupLink(trimmed)
                SharePayload.Group(group.name, group.devices)
            }

            else -> throw WebVpnException("不是有效的 WebVPN 分享链接")
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Import & migration
    // ---------------------------------------------------------------------------------------------

    /**
     * Imports a device or group link. Single devices go to [selectedGroupId] when it is a valid
     * group, otherwise to the default group. Same-server devices are updated instead of duplicated.
     */
    fun importPayload(text: String, selectedGroupId: String): ImportOutcome {
        return when (val payload = parseSharePayload(text)) {
            is SharePayload.Device -> {
                val existingList = loadDevices()
                val existing = existingList.firstOrNull { sameServer(it, payload.device) }
                val targetGroup = if (selectedGroupId.isNotBlank() &&
                    MmkvManager.decodeSubscription(selectedGroupId) != null
                ) selectedGroupId else ensureDefaultGroup()
                val toSave = payload.device.copy(id = existing?.id ?: "")
                val saved = saveDevice(toSave, targetGroup)
                val added = if (existing == null) 1 else 0
                val updated = if (existing == null) 0 else 1
                LogUtil.w(AppConfig.TAG, "WebVpnManager: device import added=$added updated=$updated")
                ImportOutcome(added = added, updated = updated, groupName = "", groupCreated = false)
            }

            is SharePayload.Group -> {
                val groupName = payload.name.trim().ifEmpty { SHARED_GROUP_NAME }
                val existingGroup = MmkvManager.decodeSubscriptions().firstOrNull {
                    it.subscription.url.isBlank() && it.subscription.remarks.trim() == groupName
                }
                val groupId = existingGroup?.guid ?: ensureGroup(groupName)
                var added = 0
                var updated = 0
                payload.devices.forEach { incoming ->
                    val existingList = loadDevices()
                    val existing = existingList.firstOrNull { sameServer(it, incoming) }
                    val toSave = incoming.copy(id = existing?.id ?: "")
                    saveDevice(toSave, groupId)
                    if (existing != null) updated++ else added++
                }
                LogUtil.w(
                    AppConfig.TAG,
                    "WebVpnManager: group import groupCreated=${existingGroup == null} added=$added updated=$updated"
                )
                ImportOutcome(
                    added = added,
                    updated = updated,
                    groupName = groupName,
                    groupCreated = existingGroup == null
                )
            }
        }
    }

    /** One-time migration from `pref_webvpn_profiles_v2` and the old fixed profile GUID. */
    fun migrateLegacyIfNeeded() {
        val legacyRaw = MmkvManager.decodeSettingsString(KEY_LEGACY_PROFILES)?.trim().orEmpty()
        if (legacyRaw.isNotEmpty()) {
            val legacy = legacyDevicesFromJson(legacyRaw)
            val groupId = ensureDefaultGroup()
            legacy.forEach { device ->
                val existing = loadDevices().firstOrNull { it.id == device.id || sameServer(it, device) }
                if (existing == null) {
                    runCatching { saveDevice(device, groupId) }
                        .onFailure { LogUtil.e(AppConfig.TAG, "WebVpnManager: legacy device migration failed", it) }
                }
            }
            LogUtil.w(AppConfig.TAG, "WebVpnManager: migrated ${legacy.size} legacy device(s)")
        }
        MmkvManager.encodeSettings(KEY_LEGACY_PROFILES, "")
        MmkvManager.encodeSettings(KEY_LEGACY_ACTIVE_ID, "")
        if (MmkvManager.decodeServerConfig(LEGACY_FIXED_GUID) != null &&
            loadDevices().none { it.id == LEGACY_FIXED_GUID }
        ) {
            MmkvManager.removeServer(LEGACY_FIXED_GUID)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Login
    // ---------------------------------------------------------------------------------------------

    private class MemoryCookieJar : CookieJar {
        private val store = ConcurrentHashMap<String, Cookie>()

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            cookies.forEach { store[it.name] = it }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            store.values.filter { it.matches(url) }

        fun valueOf(name: String): String? = store[name]?.value
    }

    /**
     * Logs in to the WebVPN portal with the student CAS account and returns the authenticated ticket.
     * Blocking call - run it off the main thread.
     */
    fun login(username: String, password: String, portalHost: String = DEFAULT_PORTAL_HOST): String {
        val portal = "https://" + portalHost.trim().removePrefix("https://").removePrefix("http://").trimEnd('/')
        val jar = MemoryCookieJar()
        val client = OkHttpClient.Builder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .cookieJar(jar)
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
        val noRedirect = client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        try {
            client.newCall(getRequest("$portal/")).execute().use { it.body.string() }

            var loc = noRedirect.newCall(getRequest("$portal/login?cas_login=true")).execute().use {
                it.header("Location").orEmpty()
            }
            if (loc.contains("fingerprint")) {
                val fpUrl = if (loc.startsWith("http")) loc else portal + loc
                client.newCall(getRequest(fpUrl)).execute().use { it.body.string() }
                noRedirect.newCall(getRequest("$portal/set-fingerprint?cas_login=true&fingerprint=$FAKE_FP"))
                    .execute().use { it.close() }
                loc = noRedirect.newCall(getRequest("$portal/login?cas_login=true")).execute().use {
                    it.header("Location").orEmpty()
                }
            }
            if (!loc.contains("/cas/login")) {
                throw WebVpnException("WebVPN 登录引导失败（未跳转到统一身份认证）")
            }
            val casUrl = if (loc.startsWith("http")) loc else portal + loc

            val page = client.newCall(getRequest(casUrl)).execute().use { it.body.string() }
            val fields = parseFormInputs(page, "fm1")
            val execution = fields["execution"].orEmpty()
            if (execution.isEmpty()) {
                LogUtil.e(
                    AppConfig.TAG,
                    "WebVpnManager: CAS page parse failed, len=${page.length}, " +
                        "hasFormId=${page.contains("fm1")}, head=${page.take(100).replace("\n", " ")}"
                )
                throw WebVpnException("统一身份认证页面解析失败（未找到登录表单）")
            }

            val casBase = casUrl.substringBefore("/cas/") + "/cas"
            val publicKey = client.newCall(getRequest("$casBase/jwt/publicKey")).execute().use { it.body.string() }
            val encPassword = "__RSA__" + rsaEncrypt(publicKey, password)

            var mfaState = ""
            val mfaBody = FormBody.Builder()
                .add("username", username)
                .add("password", encPassword)
                .add("fpVisitorId", FAKE_FP)
                .build()
            client.newCall(postRequest("$casBase/mfa/detect", mfaBody)).execute().use { resp ->
                val txt = resp.body.string()
                try {
                    val j = JsonParser.parseString(txt).asJsonObject
                    if (intField(j, "code") == 0 && j.has("data") && j.get("data").isJsonObject) {
                        val data = j.getAsJsonObject("data")
                        if (strField(data, "need").equals("true", ignoreCase = true)) {
                            throw WebVpnException("该账号需要二次验证，暂不支持自动登录")
                        }
                        mfaState = strField(data, "state")
                    }
                } catch (e: WebVpnException) {
                    throw e
                } catch (_: Exception) {
                    // mfa detection is optional
                }
            }

            val form = FormBody.Builder()
                .add("username", username)
                .add("password", encPassword)
                .add("execution", execution)
                .add("_eventId", fields["_eventId"] ?: "submit")
                .add("geolocation", fields["geolocation"].orEmpty())
                .add("fpVisitorId", FAKE_FP)
                .add("captcha", "")
                .add("currentMenu", "1")
                .add("failN", "-1")
                .add("mfaState", mfaState)
                .add("submit1", "Login1")
                .build()
            val resp = noRedirect.newCall(postRequest(casUrl.substringBefore("?"), form)).execute()
            val code = resp.code
            val next = resp.header("Location").orEmpty()
            resp.close()
            if (code != 301 && code != 302) {
                throw WebVpnException("登录失败：账号或密码错误，或需要验证码（HTTP $code）")
            }
            val nextUrl = if (next.startsWith("http")) next else portal + next
            client.newCall(getRequest(nextUrl)).execute().use { it.body.string() }

            val ticket = jar.valueOf(ticketCookieName(portalHost))
                ?: throw WebVpnException("登录成功但未取得 WebVPN 会话票据")
            return ticket
        } catch (e: WebVpnException) {
            throw e
        } catch (e: Exception) {
            throw WebVpnException("WebVPN 登录网络错误：${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Generates the wengine host token: hex(key) + hex(AES-128-CFB(host, key=iv)). */
    fun hostToken(host: String): String {
        val key = TOKEN_KEY.toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/CFB/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(key))
        val encrypted = cipher.doFinal(host.toByteArray(Charsets.UTF_8))
        return hex(key) + hex(encrypted)
    }

    // ---------------------------------------------------------------------------------------------
    // Xray custom config
    // ---------------------------------------------------------------------------------------------

    /** Builds the Xray custom config JSON for one authenticated WebVPN session. */
    fun buildVlessConfig(
        ticket: String,
        socksPort: Int,
        device: WebVpnDevice,
        routeMode: String,
        cidrs: List<String>
    ): String {
        val norm = normalizeDevice(device)
        val mode = normalizeRouteMode(routeMode)
        val frontHost = norm.portalHost.trim()
        val path = "/ws-${norm.wsPort}/${hostToken(norm.targetHost.trim())}${normalizePath(norm.wsPath)}"
        val globalMode = mode == ROUTE_GLOBAL
        val splitCidrs = if (globalMode) emptyList() else validateSplitCidrs(cidrs)

        val inbound = JsonObject().apply {
            addProperty("tag", "socks")
            addProperty("listen", "127.0.0.1")
            addProperty("port", socksPort)
            addProperty("protocol", "socks")
            add("settings", JsonObject().apply {
                addProperty("auth", "noauth")
                addProperty("udp", true)
                addProperty("userLevel", 8)
            })
            add("sniffing", JsonObject().apply {
                addProperty("enabled", true)
                add("destOverride", JsonArray().apply {
                    add("http")
                    add("tls")
                    add("quic")
                })
            })
        }

        val vnext = JsonObject().apply {
            addProperty("address", frontHost)
            addProperty("port", 443)
            add("users", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("id", norm.uuid)
                    addProperty("encryption", "none")
                })
            })
        }
        val streamSettings = JsonObject().apply {
            addProperty("network", "ws")
            addProperty("security", "tls")
            add("tlsSettings", JsonObject().apply {
                addProperty("serverName", frontHost)
                add("alpn", JsonArray().apply { add("http/1.1") })
                addProperty("allowInsecure", false)
            })
            add("wsSettings", JsonObject().apply {
                addProperty("path", path)
                add("headers", JsonObject().apply {
                    addProperty("Cookie", "${ticketCookieName(frontHost)}=$ticket")
                })
            })
        }

        val proxy = JsonObject().apply {
            addProperty("tag", AppConfig.TAG_PROXY)
            addProperty("protocol", "vless")
            add("settings", JsonObject().apply {
                add("vnext", JsonArray().apply { add(vnext) })
            })
            add("streamSettings", streamSettings)
        }
        val direct = JsonObject().apply {
            addProperty("tag", AppConfig.TAG_DIRECT)
            addProperty("protocol", "freedom")
        }

        val outbounds = JsonArray()
        val config = JsonObject().apply {
            addProperty("remarks", norm.name)
            add("log", JsonObject().apply { addProperty("loglevel", "warning") })
            add("inbounds", JsonArray().apply { add(inbound) })
        }

        if (globalMode) {
            // Everything goes through the tunnel.
            outbounds.add(proxy)
            outbounds.add(direct)
            config.add("outbounds", outbounds)
        } else {
            // Intranet VPN: only the configured CIDRs go through the tunnel; the rest stays direct.
            // Xray uses the first outbound as the default, so "direct" must come first here.
            outbounds.add(direct)
            outbounds.add(proxy)
            val rule = JsonObject().apply {
                addProperty("type", "field")
                add("ip", JsonArray().apply { splitCidrs.forEach { add(it) } })
                addProperty("outboundTag", AppConfig.TAG_PROXY)
            }
            val routing = JsonObject().apply {
                addProperty("domainStrategy", "AsIs")
                add("rules", JsonArray().apply { add(rule) })
            }
            config.add("routing", routing)
            config.add("outbounds", outbounds)
        }
        return config.toString()
    }

    /**
     * Builds the raw Xray config for [device] using the in-memory session and global routing
     * settings, then stores it as the device's native raw config. Blocking call.
     */
    fun prepareDeviceRaw(device: WebVpnDevice): String {
        val norm = normalizeDevice(device)
        if (!isLoggedIn(norm.portalHost)) throw WebVpnException("请先登录 WebVPN")
        val ticket = session?.ticket?.takeIf { it.isNotBlank() }
            ?: throw WebVpnException("请先登录 WebVPN")
        if (!SettingsManager.isVpnMode()) {
            MmkvManager.encodeSettings(AppConfig.PREF_MODE, AppConfig.VPN)
        }
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_DYNAMIC_SOCKS_PORT)) {
            // A random port would not match the socks inbound written into the custom config.
            MmkvManager.encodeSettings(AppConfig.PREF_DYNAMIC_SOCKS_PORT, false)
        }
        // Both the intranet ranges and (in split mode) nothing else depend on the tunnel: the
        // default LAN bypass would route private ranges outside the VPN and break access.
        MmkvManager.encodeSettings(AppConfig.PREF_VPN_BYPASS_LAN, "2")
        val configJson = buildVlessConfig(
            ticket,
            SettingsManager.getSocksPort(),
            norm,
            getRouteMode(),
            getSplitCidrs()
        )
        MmkvManager.encodeServerRaw(norm.id, configJson)
        LogUtil.w(AppConfig.TAG, "WebVpnManager: prepared raw config (id=${norm.id})")
        return configJson
    }

    private fun normalizePath(path: String): String {
        val p = path.trim()
        if (p.isEmpty()) return "/tunnel"
        return if (p.startsWith("/")) p else "/$p"
    }

    private fun getRequest(url: String): Request =
        Request.Builder().url(url).header("User-Agent", UA).build()

    private fun postRequest(url: String, body: FormBody): Request =
        Request.Builder().url(url).header("User-Agent", UA).post(body).build()

    private fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append(String.format("%02x", b))
        return sb.toString()
    }

    private fun rsaEncrypt(publicKeyPem: String, plaintext: String): String {
        val b64 = publicKeyPem
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace(Regex("\\s"), "")
        val keyBytes = Base64.decode(b64, Base64.DEFAULT)
        val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes))
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, publicKey)
        return Base64.encodeToString(cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    internal fun parseFormInputs(html: String, formId: String): Map<String, String> {
        // The CAS page is rendered from <form> on desktop but <el-form> on mobile user agents,
        // so locate the form by id and read inputs until the matching close tag.
        val idMatch = Regex("id\\s*=\\s*[\"']$formId[\"']", RegexOption.IGNORE_CASE).find(html)
            ?: return emptyMap()
        val rest = html.substring(idMatch.range.first)
        val endIdx = Regex("</(?:el-)?form\\s*>", RegexOption.IGNORE_CASE).find(rest)?.range?.first
            ?: rest.length
        val form = rest.substring(0, endIdx)
        val result = linkedMapOf<String, String>()
        val nameRegex = Regex("name\\s*=\\s*[\"']([^\"']*)[\"']")
        val valueRegex = Regex("value\\s*=\\s*[\"']([^\"']*)[\"']")
        Regex("<input\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(form).forEach { m ->
            val tag = m.value
            val name = nameRegex.find(tag)?.groupValues?.get(1) ?: return@forEach
            result[name] = valueRegex.find(tag)?.groupValues?.get(1).orEmpty()
        }
        return result
    }
}
