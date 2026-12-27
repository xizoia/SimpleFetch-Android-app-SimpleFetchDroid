package cn.b4qaq.simplefetchdroid.misync

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.TreeMap

/**
 * 小米账号云同步：与 OronBox 相同的账号 SDK 协议（accountsdk-18.8.15）。
 * 登录 → 拉取账号下绑定设备列表（含 authKey）→ 按 MAC 匹配写入本地保存的设备。
 *
 * 链路：serviceLogin（取 _sign）→ serviceLoginAuth2（MD5 大写密码）→ STS location 换
 * serviceToken → 加密服务调用（nonce / signedNonce=SHA-256(ssec+nonce) / RC4 drop-1024 /
 * 签名=SHA-1(method&path&k=v&...&signedNonce)）。
 */
object MiAccountSync {
    private const val SDK_VERSION = "accountsdk-18.8.15"
    private const val HEALTH_SID = "miothealth"
    const val DEFAULT_UA =
        "Mozilla/5.0 (Linux; Android 13; OronBox) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    // ============ 区域 ============

    enum class Region(val tag: String, val hostPrefix: String, val label: String) {
        CN("cn", "", "中国大陆 (CN)"),
        DE("de", "de.", "欧洲 (DE)"),
        RU("ru", "ru.", "俄罗斯 (RU)"),
        SG("sg", "sg.", "全球 / 新加坡 (SG)"),
        US("us", "us.", "美洲 (US)"),
        IN("in", "in.", "印度 (IN)");

        companion object {
            fun fromTag(t: String?): Region =
                values().firstOrNull { it.tag == t?.lowercase()?.trim() } ?: CN
        }
    }

    // ============ 数据模型 ============

    data class Token(
        val userId: String,
        val deviceId: String,
        val ssecurity: String,
        val serviceToken: String,
        val cUserId: String,
        val passToken: String,
        val region: Region,
    ) {
        val isValid: Boolean get() = ssecurity.isNotEmpty() && serviceToken.isNotEmpty()

        fun toJson(): String = JSONObject().apply {
            put("user_id", userId)
            put("device_id", deviceId)
            put("ssecurity", ssecurity)
            put("service_token", serviceToken)
            put("c_user_id", cUserId)
            put("pass_token", passToken)
            put("region", region.tag)
        }.toString()

        companion object {
            fun fromJson(raw: String): Token? = try {
                val o = JSONObject(raw)
                Token(
                    o.optString("user_id"), o.optString("device_id"),
                    o.optString("ssecurity"), o.optString("service_token"),
                    o.optString("c_user_id"), o.optString("pass_token"),
                    Region.fromTag(o.optString("region")),
                ).takeIf { it.isValid }
            } catch (_: Exception) { null }
        }
    }

    /** 云端设备记录：MAC 可能被小米打码（仅尾段），authKey 为 32 位 hex。 */
    data class CloudDevice(
        val name: String,
        val model: String,
        val mac: String,
        val authKey: String,
        val firmwareVersion: String,
        val serialNumber: String,
    ) {
        val isCompleteMac: Boolean
            get() = Regex("^[0-9a-fA-F]{2}([:-][0-9a-fA-F]{2}){5}$").matches(mac.trim())
        val hasAuthKey: Boolean get() = authKey.trim().isNotEmpty()
    }

    class MiAccountException(message: String) : Exception(message)

    /** 需要两步验证：[url] 为验证页地址，完成验证后用 cookie 里的 passToken 续登。 */
    class TwoFactorRequired(
        val url: String,
        val deviceId: String = "",
        val region: Region = Region.CN,
    ) : Exception("需要两步验证")

    class SessionExpired : Exception("小米账号会话已过期，请重新登录")

    // ============ 持久化 ============

    private const val SP_NAME = "mi_sync"
    private const val KEY_TOKEN = "token"

    private fun prefs(androidCtx: android.content.Context) =
        androidCtx.getSharedPreferences(SP_NAME, android.content.Context.MODE_PRIVATE)

    fun loadToken(androidCtx: android.content.Context): Token? =
        prefs(androidCtx).getString(KEY_TOKEN, null)?.let { Token.fromJson(it) }

    fun saveToken(androidCtx: android.content.Context, token: Token) {
        prefs(androidCtx).edit().putString(KEY_TOKEN, token.toJson()).apply()
    }

    fun clearToken(androidCtx: android.content.Context) {
        prefs(androidCtx).edit().remove(KEY_TOKEN).apply()
    }

    // ============ 登录 ============

    private fun serviceLoginUrl(r: Region) =
        "https://${r.hostPrefix}account.xiaomi.com/pass/serviceLogin?sid=$HEALTH_SID&_json=true"
    private fun serviceLoginAuthUrl(r: Region) =
        "https://${r.hostPrefix}account.xiaomi.com/pass/serviceLoginAuth2"
    private fun stsCallbackUrl(r: Region) =
        "https://${r.hostPrefix}sts-hlth.io.mi.com/healthapp/sts"
    private fun deviceListUrl(r: Region) =
        "https://${r.hostPrefix}hlth.io.mi.com/app/v1/source/get_source_list"

    /** 账号密码登录；需要两步验证时抛 [TwoFactorRequired]。 */
    fun login(username: String, password: String, region: Region): Token {
        val deviceId = randomDeviceId()
        val jar = CookieJar()
            .apply { set("sdkVersion", SDK_VERSION); set("deviceId", deviceId) }

        val step1 = httpGet(serviceLoginUrl(region), DEFAULT_UA, jar.header())
        jar.mergeSetCookie(step1.second)
        val step1Body = decodeJsonBody(step1.first)
        val sign = step1Body.optString("_sign")
        val authBody = if (sign.isEmpty()) {
            step1Body
        } else {
            val form = mapOf(
                "sid" to HEALTH_SID,
                "hash" to md5Upper(password),
                "callback" to stsCallbackUrl(region),
                "qs" to "%3Fsid%3Dmiothealth%26_json%3Dtrue",
                "user" to username,
                "_sign" to sign,
                "_json" to "true",
            )
            val step2 = httpPost(
                serviceLoginAuthUrl(region), formEncode(form), DEFAULT_UA, jar.header(),
                extraHeaders = emptyMap(),
            )
            jar.mergeSetCookie(step2.second)
            decodeJsonBody(step2.first)
        }

        val notificationUrl = authBody.optString("notificationUrl")
        if (notificationUrl.isNotEmpty()) throw TwoFactorRequired(notificationUrl, deviceId, region)
        val code = authBody.optInt("code", -1)
        val ssecurity = authBody.optString("ssecurity")
        if (code != 0 || ssecurity.isEmpty()) {
            if (code == 70016) throw MiAccountException("小米账号用户名或密码错误")
            throw MiAccountException(
                "小米账号登录失败：code=$code " + authBody.optString("description"),
            )
        }
        val location = authBody.optString("location")
        if (location.isEmpty()) throw MiAccountException("登录响应缺少 STS location")

        val step3 = httpGet(location, DEFAULT_UA, jar.header())
        jar.mergeSetCookie(step3.second)
        val serviceToken = jar.value("serviceToken") ?: ""
        if (serviceToken.isEmpty()) throw MiAccountException("登录未返回 serviceToken")

        val token = Token(
            userId = authBody.optString("userId"),
            deviceId = deviceId,
            ssecurity = ssecurity,
            serviceToken = serviceToken,
            cUserId = jar.value("cUserId") ?: authBody.optString("cUserId"),
            passToken = jar.value("passToken") ?: authBody.optString("passToken"),
            region = region,
        )
        if (!token.isValid) throw MiAccountException("登录会话无效")
        return token
    }

    /**
     * 两步验证完成后的续登：从验证 WebView 的 cookie 中取 passToken / userId / cUserId，
     * 重跑 serviceLogin（此时无需再验证）拿 ssecurity / serviceToken。
     */
    fun loginAfterTwoFactor(
        userId: String,
        passToken: String,
        cUserId: String,
        deviceId: String,
        region: Region,
    ): Token {
        if (passToken.isEmpty()) throw MiAccountException("验证 Cookie 中未找到 passToken，请确认已完成验证")
        val did = deviceId.ifEmpty { randomDeviceId() }
        val jar = CookieJar().apply {
            set("sdkVersion", SDK_VERSION)
            set("deviceId", did)
            if (userId.isNotEmpty()) set("userId", userId)
            if (cUserId.isNotEmpty()) set("cUserId", cUserId)
            set("passToken", passToken)
        }
        val resp = httpGet(serviceLoginUrl(region), DEFAULT_UA, jar.header())
        jar.mergeSetCookie(resp.second)
        val body = decodeJsonBody(resp.first)
        if (body.optInt("code", -1) != 0 ||
            body.optString("_sign").isNotEmpty() ||
            body.optString("notificationUrl").trim().isNotEmpty()) {
            throw MiAccountException("验证结果未被小米服务端接受，请重新完成验证后重试")
        }
        val location = body.optString("location")
        val ssecurity = body.optString("ssecurity")
        if (location.isEmpty() || ssecurity.isEmpty()) {
            throw MiAccountException("验证后续登响应缺少凭证（location/ssecurity）")
        }
        val step3 = httpGet(location, DEFAULT_UA, jar.header())
        jar.mergeSetCookie(step3.second)
        val serviceToken = jar.value("serviceToken") ?: ""
        if (serviceToken.isEmpty()) throw MiAccountException("登录未返回 serviceToken")
        val token = Token(
            userId = body.optString("userId").ifEmpty { userId },
            deviceId = did,
            ssecurity = ssecurity,
            serviceToken = serviceToken,
            cUserId = jar.value("cUserId") ?: cUserId,
            passToken = jar.value("passToken").takeIf { !it.isNullOrEmpty() } ?: passToken,
            region = region,
        )
        if (!token.isValid) throw MiAccountException("登录会话无效")
        return token
    }

    /** 用长效 passToken 重跑 serviceLogin 换新 serviceToken。 */
    fun refreshToken(token: Token): Token {
        if (token.userId.isEmpty() || token.deviceId.isEmpty() || token.passToken.isEmpty()) {
            throw SessionExpired()
        }
        val jar = CookieJar().apply {
            set("sdkVersion", SDK_VERSION)
            set("deviceId", token.deviceId)
            set("userId", token.userId)
            set("passToken", token.passToken)
            if (token.cUserId.isNotEmpty()) set("cUserId", token.cUserId)
        }
        val resp = httpGet(serviceLoginUrl(token.region), DEFAULT_UA, jar.header())
        jar.mergeSetCookie(resp.second)
        val body = decodeJsonBody(resp.first)
        val code = body.optInt("code", -1)
        val needInteractive = body.optString("_sign").isNotEmpty() ||
            body.optString("notificationUrl").trim().isNotEmpty()
        if (code != 0 || needInteractive) throw SessionExpired()
        val location = body.optString("location")
        if (location.isEmpty()) throw SessionExpired()
        val step3 = httpGet(location, DEFAULT_UA, jar.header())
        jar.mergeSetCookie(step3.second)
        val refreshed = token.copy(
            serviceToken = jar.value("serviceToken") ?: "",
            cUserId = jar.value("cUserId") ?: token.cUserId,
            passToken = jar.value("passToken").takeIf { !it.isNullOrEmpty() } ?: token.passToken,
        )
        if (!refreshed.isValid) throw SessionExpired()
        return refreshed
    }

    // ============ 云端设备列表 ============

    /** 拉取账号下绑定设备（含 authKey）。会话失效自动刷新重试一次。 */
    fun fetchBoundDevices(token: Token): List<CloudDevice> {
        val body = try {
            encryptedServiceCall(token, deviceListUrl(token.region), mapOf(
                "data" to "{\"page_size\":50,\"status\":1}",
            ))
        } catch (_: SessionExpired) {
            val refreshed = refreshToken(token)
            encryptedServiceCall(refreshed, deviceListUrl(refreshed.region), mapOf(
                "data" to "{\"page_size\":50,\"status\":1}",
            ), allowRefresh = false)
        }
        val payload = JSONObject(body.trim())
        val code = payload.optInt("code", -1)
        if (code == 401 || code == 403) throw SessionExpired()
        if (code != 0 && code != 200) {
            throw MiAccountException(
                "设备列表请求失败：code=$code ${payload.optString("message").ifEmpty { payload.optString("msg") }}",
            )
        }
        val list = payload.optJSONObject("result")?.optJSONArray("list") ?: return emptyList()
        val out = ArrayList<CloudDevice>()
        for (i in 0 until list.length()) {
            out.add(parseCloudDevice(list.optJSONObject(i) ?: continue))
        }
        return out
    }

    private fun parseCloudDevice(item: JSONObject): CloudDevice {
        fun firstString(vararg v: Any?): String =
            v.firstOrNull { it is String && it.isNotEmpty() && it != "null" }?.toString()
                ?.trim() ?: ""
        val root = item.optJSONObject("deviceInfo") ?: item
        val device = root.optJSONObject("device") ?: root
        val detail = device?.optJSONObject("detail") ?: root.optJSONObject("detail")
        return CloudDevice(
            name = firstString(device?.opt("name"), root.opt("name"),
                device?.optJSONObject("product")?.opt("productName")),
            model = firstString(device?.opt("model"), root.opt("model"),
                device?.optJSONObject("product")?.opt("model")),
            mac = firstString(detail?.opt("mac"), detail?.opt("macAddress"),
                detail?.opt("mac_address"), device?.opt("mac"), device?.opt("macAddress"),
                root.opt("mac"), root.opt("macAddress")),
            authKey = firstString(detail?.opt("encrypt_key"), detail?.opt("encryptKey"),
                detail?.opt("auth_key"), detail?.opt("authKey"), detail?.opt("huamiAuthKey"),
                device?.opt("encryptKey"), device?.opt("authKey"),
                root.opt("encryptKey"), root.opt("authKey")),
            firmwareVersion = firstString(detail?.opt("fw_ver"), detail?.opt("fwVer"),
                device?.opt("firmwareVersion"), root.opt("firmwareVersion")),
            serialNumber = firstString(detail?.opt("sn"), detail?.opt("serialNumber"),
                device?.opt("sn"), root.opt("sn")),
        )
    }

    // ============ 加密服务调用 ============

    private fun encryptedServiceCall(
        token: Token,
        url: String,
        paramsPlain: Map<String, String>,
        allowRefresh: Boolean = true,
    ): String {
        val path = URL(url).path
        val nonce = generateNonce()
        val signedNonce = calcSignedNonce(token.ssecurity, nonce)

        val signed = TreeMap<String, String>(paramsPlain)
        signed["rc4_hash__"] = encSignature(path, "POST", signedNonce, paramsPlain)
        val encrypted = TreeMap<String, String>()
        val cipher = Rc4(Base64.decode(signedNonce, Base64.DEFAULT))
        cipher.drop(1024)
        for ((k, v) in signed) encrypted[k] = Base64.encodeToString(cipher.crypt(v.toByteArray()), Base64.NO_WRAP)
        encrypted["signature"] = encSignature(path, "POST", signedNonce, encrypted)
        encrypted["_nonce"] = nonce

        val cookieParts = buildList {
            add("sdkVersion=$SDK_VERSION")
            add("locale=en_us")
            if (token.deviceId.isNotEmpty()) add("deviceId=${token.deviceId}")
            if (token.userId.isNotEmpty()) add("userId=${token.userId}")
            if (token.cUserId.isNotEmpty()) add("cUserId=${token.cUserId}")
            if (token.passToken.isNotEmpty()) add("passToken=${token.passToken}")
            add("serviceToken=${token.serviceToken}")
        }

        val resp = try {
            httpPost(url, formEncode(encrypted), DEFAULT_UA, cookieParts.joinToString("; "),
                extraHeaders = mapOf("region_tag" to token.region.tag, "HandleParams" to "true"))
        } catch (e: MiHttpException) {
            if (e.status == 401 || e.status == 403) {
                if (!allowRefresh) throw SessionExpired()
                val refreshed = refreshToken(token)
                return encryptedServiceCall(refreshed, url, paramsPlain, allowRefresh = false)
            }
            throw e
        }

        val raw = resp.first.trim()
        if (raw.isEmpty()) return raw
        val encoded = if (raw.startsWith("\"") && raw.endsWith("\"")) {
            raw.substring(1, raw.length - 1)
        } else raw
        val plain = Rc4(Base64.decode(signedNonce, Base64.DEFAULT)).apply { drop(1024) }
            .crypt(Base64.decode(encoded, Base64.DEFAULT))
        val result = String(plain, Charsets.UTF_8)
        val resultCode = try { JSONObject(result.trim()).optInt("code", -1) } catch (_: Exception) { 0 }
        if (resultCode == 401 || resultCode == 403) {
            if (!allowRefresh) throw SessionExpired()
            val refreshed = refreshToken(token)
            return encryptedServiceCall(refreshed, url, paramsPlain, allowRefresh = false)
        }
        return result
    }

    // ============ 协议原语 ============

    private class MiHttpException(val status: Int, msg: String) : Exception(msg)

    private fun generateNonce(): String {
        val rnd = SecureRandom()
        val bytes = ByteArray(12)
        rnd.nextBytes(bytes)
        val minutes = System.currentTimeMillis() / 60000
        bytes[8] = ((minutes shr 24) and 0xff).toInt().toByte()
        bytes[9] = ((minutes shr 16) and 0xff).toInt().toByte()
        bytes[10] = ((minutes shr 8) and 0xff).toInt().toByte()
        bytes[11] = (minutes and 0xff).toInt().toByte()
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private fun calcSignedNonce(ssecurity: String, nonce: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(Base64.decode(ssecurity, Base64.DEFAULT))
        md.update(Base64.decode(nonce, Base64.DEFAULT))
        return Base64.encodeToString(md.digest(), Base64.NO_WRAP)
    }

    private fun encSignature(path: String, method: String, signedNonce: String, params: Map<String, String>): String {
        val sb = StringBuilder()
        sb.append(method.uppercase()).append('&').append(path)
        for ((k, v) in params) sb.append('&').append(k).append('=').append(v)
        sb.append('&').append(signedNonce)
        val md = MessageDigest.getInstance("SHA-1")
        return Base64.encodeToString(md.digest(sb.toString().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun md5Upper(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02X".format(it) }

    private fun randomDeviceId(): String {
        val chars = "abcdefghijklmnopqrstuvwxyz"
        val rnd = SecureRandom()
        return buildString { repeat(6) { append(chars[rnd.nextInt(chars.length)]) } }
    }

    private fun decodeJsonBody(body: String?): JSONObject {
        val text = body?.trim() ?: ""
        val stripped = if (text.startsWith("&&&START&&&")) text.substring("&&&START&&&".length) else text
        return JSONObject(stripped.trim())
    }

    private fun formEncode(params: Map<String, String>): String =
        params.entries.joinToString("&") {
            "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}"
        }

    /** 极简 cookie 容器（登录链路用）。 */
    private class CookieJar {
        private val values = LinkedHashMap<String, String>()
        fun set(k: String, v: String) { if (k.isNotEmpty() && v.isNotEmpty()) values[k] = v }
        fun value(k: String): String? = values[k]
        fun header(): String = values.entries.joinToString("; ") { "${it.key}=${it.value}" }
        fun mergeSetCookie(headers: List<String>) {
            for (raw in headers) {
                val pair = raw.split(";").first().trim()
                val idx = pair.indexOf('=')
                if (idx <= 0) continue
                set(pair.substring(0, idx).trim(), pair.substring(idx + 1).trim())
            }
        }
    }

    private fun httpGet(url: String, ua: String, cookie: String): Pair<String, List<String>> =
        request(url, "GET", null, ua, cookie, emptyMap())

    private fun httpPost(
        url: String, body: String, ua: String, cookie: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Pair<String, List<String>> =
        request(url, "POST", body, ua, cookie, extraHeaders)

    private fun request(
        url: String, method: String, body: String?, ua: String, cookie: String,
        extraHeaders: Map<String, String>,
    ): Pair<String, List<String>> {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 15000
                readTimeout = 20000
                setRequestProperty("User-Agent", ua)
                if (cookie.isNotEmpty()) setRequestProperty("Cookie", cookie)
                for ((k, v) in extraHeaders) setRequestProperty(k, v)
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                }
                instanceFollowRedirects = false
            }
            body?.let { conn.outputStream.use { os -> os.write(it.toByteArray(Charsets.UTF_8)) } }
            val status = conn.responseCode
            val setCookies = conn.headerFields?.get("Set-Cookie")
                ?: conn.headerFields?.get("set-cookie") ?: emptyList()
            val stream = if (status in 200..399) conn.inputStream else conn.errorStream ?: conn.inputStream
            val text = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            if (status !in 200..399) throw MiHttpException(status, "HTTP $status: ${text.take(200)}")
            return text to setCookies
        } finally {
            conn?.disconnect()
        }
    }

    /** RC4（drop-1024 变体，与小米账号 SDK 一致）。 */
    private class Rc4(key: ByteArray) {
        private val s = IntArray(256)
        private var i = 0
        private var j = 0

        init {
            for (n in 0 until 256) s[n] = n
            var jj = 0
            for (n in 0 until 256) {
                jj = (jj + s[n] + (key[n % key.size].toInt() and 0xff)) and 0xff
                val t = s[n]; s[n] = s[jj]; s[jj] = t
            }
        }

        fun drop(count: Int) { repeat(count) { next() } }

        fun crypt(data: ByteArray): ByteArray {
            val out = ByteArray(data.size)
            for (n in data.indices) out[n] = (data[n].toInt() xor next()).toByte()
            return out
        }

        private fun next(): Int {
            i = (i + 1) and 0xff
            j = (j + s[i]) and 0xff
            val t = s[i]; s[i] = s[j]; s[j] = t
            return s[(s[i] + s[j]) and 0xff]
        }
    }
}
