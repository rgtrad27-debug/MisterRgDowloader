package com.misterdownload.android

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * "Send downloads to: another Mister Download Manager (a server)".
 * Same API the extension speaks: POST api/pair, POST api/add, GET api/list, POST api/act, POST api/forget.
 * The server's certificate is self-signed: it is pinned by its SHA-256 fingerprint at pairing
 * (the user confirms it once), the way the extension asks the browser to accept it once.
 */
object Remote {
    class Result(val status: Int, val body: JSONObject?)

    private val JSON = "application/json".toMediaType()

    private fun fp(c: X509Certificate) = MessageDigest.getInstance("SHA-256").digest(c.encoded)
        .joinToString(":") { "%02X".format(it) }

    private fun client(pin: String?, trustAll: Boolean = false): OkHttpClient {
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, a: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, a: String) {
                if (!trustAll && (pin == null || fp(chain[0]) != pin)) throw CertificateException("certificate does not match the pinned one")
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), SecureRandom()) }
        return OkHttpClient.Builder().sslSocketFactory(ctx.socketFactory, tm).hostnameVerifier { _, _ -> true }
            .connectTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false).followSslRedirects(false).build()
    }

    /** Normalises to "https://host:port/"; null when it isn't an https:// address. */
    fun base(address: String): String? = try {
        val u = java.net.URI(address.trim())
        if (u.scheme != "https" || u.host == null) null else "https://${u.host}${if (u.port > 0) ":${u.port}" else ""}/"
    } catch (_: Exception) { null }

    /** The server certificate's fingerprint, to show the user before pairing; null if not reached. */
    fun fingerprint(base: String): String? = try {
        client(null, true).newCall(Request.Builder().url(base).build()).execute().use { r ->
            (r.handshake?.peerCertificates?.firstOrNull() as? X509Certificate)?.let { fp(it) }
        }
    } catch (_: Exception) { null }

    private fun call(r: Settings.Remote?, base: String, pin: String?, path: String, body: JSONObject?, get: Boolean = false): Result = try {
        val rb = Request.Builder().url(base + path)
        r?.let { rb.header("Authorization", "Bearer ${it.token}") }
        if (get) rb.get() else rb.post((body ?: JSONObject()).toString().toRequestBody(JSON))
        client(pin).newCall(rb.build()).execute().use { resp ->
            val json = try { JSONObject(resp.body?.string() ?: "") } catch (_: Exception) { null }
            Result(resp.code, json)
        }
    } catch (_: Exception) { Result(0, null) }

    /** why: unreachable, wrong-code, no-code, too-soon, failed. Returns null on success. */
    fun pair(base: String, pin: String, code: String): String? {
        val name = t("Mister Download Android", "Mister Download Android")
        val r = call(null, base, pin, "api/pair", JSONObject().put("code", code).put("name", name))
        val token = r.body?.optString("token") ?: ""
        if (r.status == 200 && token.isNotEmpty()) {
            val list = Settings.remotes().filter { it.url != base } + Settings.Remote(base, token, pin)
            Settings.saveRemotes(list); Settings.activeRemote = base
            return null
        }
        return mapOf(0 to "unreachable", 403 to "wrong-code", 410 to "no-code", 429 to "too-soon")[r.status] ?: "failed"
    }

    fun whyText(why: String) = when (why) {
        "unreachable" -> t("Not reached. Check the address and that the server is running.", "Não alcançado. Confira o endereço e se o servidor está ligado.")
        "wrong-code" -> t("Wrong code.", "Código errado.")
        "no-code" -> t("It shows no code now: click Pair a device there first.", "Ele não mostra código agora: clique em Pair a device lá primeiro.")
        "too-soon" -> t("Wait a moment, then try again.", "Espere um instante e tente de novo.")
        else -> t("It didn't work. Try again.", "Não funcionou. Tente de novo.")
    }

    fun add(r: Settings.Remote, url: String): Boolean {
        val x = call(r, r.url, r.pin, "api/add", JSONObject().put("url", url).put("start", true))
        return x.status == 200 && x.body != null && !x.body.has("error")
    }

    /** {downloads:[{id,file,url,status,...}], speed} or null (401 = not paired any more) */
    fun list(r: Settings.Remote): Result = call(r, r.url, r.pin, "api/list", null, get = true)

    fun act(r: Settings.Remote, action: String, id: Long): Boolean {
        val x = call(r, r.url, r.pin, "api/act", JSONObject().put("action", action).put("ids", org.json.JSONArray().put(id)))
        val done = x.body?.optJSONArray("done") ?: return false
        return (0 until done.length()).any { done.optLong(it) == id }
    }

    fun forget(r: Settings.Remote) {
        call(r, r.url, r.pin, "api/forget", JSONObject())
        Settings.saveRemotes(Settings.remotes().filter { it.url != r.url })
        if (Settings.activeRemote == r.url) Settings.activeRemote = ""
    }
}
