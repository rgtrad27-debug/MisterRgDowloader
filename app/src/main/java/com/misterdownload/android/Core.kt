package com.misterdownload.android

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.Locale

/** Two-language text: Portuguese on Portuguese devices, English elsewhere. */
fun t(en: String, pt: String): String = if (Locale.getDefault().language == "pt") pt else en

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        Settings.init(this)
        Store.init(this)
        Engine.app = this
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel("downloads", t("Downloads", "Downloads"), NotificationManager.IMPORTANCE_LOW)
        )
        // yt-dlp + FFmpeg (videos, streams, qualities) start in the background.
        Thread {
            try {
                YoutubeDL.getInstance().init(this)
                FFmpeg.getInstance().init(this)
                Engine.ytReady = true
            } catch (e: Exception) {
                Engine.ytError = e.message ?: e.toString()
            }
        }.start()
    }
}

// ---------------------------------------------------------------------------------------------
// Settings (what the extension keeps in storage + what the app's Options hold on a computer)
// ---------------------------------------------------------------------------------------------
object Settings {
    const val DEFAULT_TYPES =
        "*.zip *.rar *.7z *.tar *.gz *.bz2 *.xz *.iso *.img *.exe *.msi *.apk *.apks *.xapk *.dmg *.deb *.rpm " +
        "*.pdf *.doc *.docx *.xls *.xlsx *.ppt *.pptx *.epub *.mp3 *.m4a *.aac *.flac *.wav *.ogg *.opus " +
        "*.mp4 *.mkv *.avi *.mov *.wmv *.webm *.m4v *.flv *.mpg *.mpeg *.3gp *.weba *.mka *.aif *.aiff *.wma *.torrent"

    private lateinit var sp: SharedPreferences
    fun init(c: Context) { sp = c.getSharedPreferences("mdm", Context.MODE_PRIVATE) }

    private fun put(k: String, v: Any) {
        sp.edit().apply {
            when (v) {
                is Boolean -> putBoolean(k, v)
                is Int -> putInt(k, v)
                else -> putString(k, v.toString())
            }
        }.apply()
    }

    /** "Take downloads from this browser" */
    var take: Boolean
        get() = sp.getBoolean("take", true)
        set(v) = put("take", v)
    /** Options → File types */
    var types: String
        get() = sp.getString("types", DEFAULT_TYPES) ?: DEFAULT_TYPES
        set(v) = put("types", v)
    /** Options → minimum size (KB); 0 = off */
    var minKb: Int
        get() = sp.getInt("minKb", 0)
        set(v) = put("minKb", v)
    /** Options → sites left to the browser (one pattern per line or space) */
    var excludedSites: String
        get() = sp.getString("exSites", "") ?: ""
        set(v) = put("exSites", v)
    /** Options → addresses left to the browser */
    var excludedAddresses: String
        get() = sp.getString("exAddr", "") ?: ""
        set(v) = put("exAddr", v)
    /** Open magnet links and .torrent files with another app */
    var torrentsOut: Boolean
        get() = sp.getBoolean("torrentsOut", true)
        set(v) = put("torrentsOut", v)
    /** Send downloads through a proxy ("host:port"), for downloads and for the browser */
    var proxyOn: Boolean
        get() = sp.getBoolean("proxyOn", false)
        set(v) = put("proxyOn", v)
    var proxy: String
        get() = sp.getString("proxy", "") ?: ""
        set(v) = put("proxy", v)
    var mediaTitleName: Boolean
        get() = sp.getBoolean("mediaTitle", false)
        set(v) = put("mediaTitle", v)
    var videoHideFullscreen: Boolean
        get() = sp.getBoolean("vidHideFs", true)
        set(v) = put("vidHideFs", v)
    var videoMiniplayer: Boolean
        get() = sp.getBoolean("vidMini", false)
        set(v) = put("vidMini", v)
    var videoOffSites: String
        get() = sp.getString("vidOff", "") ?: ""
        set(v) = put("vidOff", v)
    /** where the user dragged the button: JSON {host: corner} */
    var videoCorners: String
        get() = sp.getString("vidPos", "{}") ?: "{}"
        set(v) = put("vidPos", v)
    var maxParallel: Int
        get() = sp.getInt("parallel", 3)
        set(v) = put("parallel", v.coerceIn(1, 8))
    var connections: Int
        get() = sp.getInt("conns", 4)
        set(v) = put("conns", v.coerceIn(1, 16))
    /** Music tab: the user's own AudD token for recognizing songs (kept only on this phone) */
    var auddToken: String
        get() = sp.getString("auddToken", "") ?: ""
        set(v) = put("auddToken", v)
    /** Music tab: last recognized songs, a JSON array (newest first) */
    var recognizedHistory: String
        get() = sp.getString("recognized", "[]") ?: "[]"
        set(v) = put("recognized", v)

    /** Sites paused for this run only ("Pause on <site>": until turned off or the app closes). */
    val pausedSites = mutableSetOf<String>()

    // ---- other Mister Download Managers (servers) the app is paired with ----
    data class Remote(val url: String, val token: String, val pin: String)

    fun remotes(): List<Remote> {
        val out = mutableListOf<Remote>()
        try {
            val a = JSONArray(sp.getString("remotes", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out += Remote(o.getString("url"), o.getString("token"), o.optString("pin"))
            }
        } catch (_: Exception) {}
        return out
    }
    fun saveRemotes(list: List<Remote>) {
        val a = JSONArray()
        list.forEach { a.put(JSONObject().put("url", it.url).put("token", it.token).put("pin", it.pin)) }
        put("remotes", a.toString())
    }
    /** URL of the active server; "" = this phone */
    var activeRemote: String
        get() = sp.getString("remote", "") ?: ""
        set(v) = put("remote", v)
    fun active(): Remote? = remotes().firstOrNull { it.url == activeRemote }

    fun resetVideoButton() { videoCorners = "{}"; videoOffSites = "" }
}

// ---------------------------------------------------------------------------------------------
// Rules: which downloads Mister Download takes, which it leaves to the browser (and why)
// ---------------------------------------------------------------------------------------------
object Rules {
    fun wildcard(p: String) =
        Regex("^" + p.split("*").joinToString(".*") { Regex.escape(it) } + "$", RegexOption.IGNORE_CASE)

    fun words(s: String) = s.split(Regex("[\\s,;]+")).filter { it.isNotBlank() }

    fun hostOf(url: String): String = try { URI(url).host?.lowercase() ?: "" } catch (_: Exception) { "" }

    fun siteListed(host: String, list: String) = words(list).any {
        val p = it.lowercase().removePrefix("*.")
        host == p || host.endsWith(".$p") || wildcard(it).matches(host)
    }

    fun addressListed(url: String, list: String) = words(list).any {
        wildcard(it).matches(url) || (!it.contains("*") && url.contains(it, true))
    }

    fun isTorrent(name: String, url: String, mime: String?): Boolean {
        val path = try { URI(url).path ?: "" } catch (_: Exception) { "" }
        return name.endsWith(".torrent", true) || path.endsWith(".torrent", true) ||
            Regex("^\\s*application/x-bittorrent\\s*(;|$)", RegexOption.IGNORE_CASE).containsMatchIn(mime ?: "")
    }

    fun extensionOf(name: String): String {
        val b = name.substringAfterLast('/').substringAfterLast('\\')
        val i = b.lastIndexOf('.')
        return if (i > 0) b.substring(i + 1).lowercase() else ""
    }

    fun typeListed(name: String) = words(Settings.types).any { wildcard(it).matches(name) }

    /**
     * null = Mister Download takes it. Otherwise the reason it stays with the browser:
     * paused, site-pause, site, address, file-type, small.
     */
    fun declined(url: String, name: String, size: Long, mime: String?): String? {
        if (!Settings.take) return "paused"
        val host = hostOf(url)
        if (host in Settings.pausedSites) return "site-pause"
        if (siteListed(host, Settings.excludedSites)) return "site"
        if (addressListed(url, Settings.excludedAddresses)) return "address"
        if (!typeListed(name)) return "file-type"
        if (Settings.minKb > 0 && size in 0 until Settings.minKb * 1024L) return "small"
        return null
    }

    fun declinedText(why: String): String = when (why) {
        "paused" -> t("Taking downloads from this browser is off.", "Receber downloads deste navegador está desligado.")
        "site-pause" -> t("Paused on this site.", "Pausado neste site.")
        "site" -> t("Its site is in Settings → sites left to the browser.", "O site está em Ajustes → sites deixados ao sistema.")
        "address" -> t("Its address is in Settings → addresses left to the browser.", "O endereço está em Ajustes → endereços deixados ao sistema.")
        "file-type" -> t("Its type isn't in Settings → File types.", "O tipo não está em Ajustes → Tipos de arquivo.")
        "small" -> t("It's smaller than the minimum size in Settings.", "É menor que o tamanho mínimo em Ajustes.")
        else -> why
    }
}

// ---------------------------------------------------------------------------------------------
// Downloads: model and storage
// ---------------------------------------------------------------------------------------------
enum class St { WAITING, RUNNING, PAUSED, DONE, FAILED }

class Dl(
    val id: Long,
    var url: String,
    var file: String,
    var size: Long = -1,
    var done: Long = 0,
    var status: St = St.WAITING,
    var error: String? = null,
    var referer: String? = null,
    var ua: String? = null,
    var cookies: String? = null,
    var uri: String? = null,
    var kind: String = "http",       // "http" (own multi-connection engine) | "ytdlp" (videos, streams)
    var fmt: String? = null,         // yt-dlp -f selector
    var extra: String? = null,       // JSON of yt-dlp options (merge, audio, subs, section)
    var seg: LongArray = LongArray(0),
    var mime: String? = null,
    var created: Long = System.currentTimeMillis(),
    var finished: Long = 0,
) {
    @Volatile var speed: Long = 0
    @Volatile var etaSec: Long = -1

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id); put("url", url); put("file", file); put("size", size); put("done", done)
        put("status", status.name); put("error", error); put("referer", referer); put("ua", ua)
        put("cookies", cookies); put("uri", uri); put("kind", kind); put("fmt", fmt); put("extra", extra)
        put("seg", JSONArray(seg.toList())); put("mime", mime); put("created", created); put("finished", finished)
    }

    companion object {
        fun fromJson(o: JSONObject): Dl {
            val a = o.optJSONArray("seg")
            val seg = LongArray(a?.length() ?: 0) { a!!.getLong(it) }
            fun s(k: String) = if (o.isNull(k)) null else o.getString(k)
            var st = St.valueOf(o.getString("status"))
            if (st == St.RUNNING) st = St.PAUSED   // the app was closed while it ran
            return Dl(
                o.getLong("id"), o.getString("url"), o.getString("file"), o.optLong("size", -1), o.optLong("done"),
                st, s("error"), s("referer"), s("ua"), s("cookies"), s("uri"), o.optString("kind", "http"),
                s("fmt"), s("extra"), seg, s("mime"), o.optLong("created"), o.optLong("finished")
            )
        }
    }
}

object Store {
    private lateinit var f: File
    private var next = 1L
    private val items = mutableListOf<Dl>()
    /** Counter the screens watch; bumps on every change. */
    val tick = MutableStateFlow(0)

    @Synchronized fun init(c: Context) {
        f = File(c.filesDir, "downloads.json")
        try {
            val a = JSONArray(f.readText())
            for (i in 0 until a.length()) items += Dl.fromJson(a.getJSONObject(i))
            next = (items.maxOfOrNull { it.id } ?: 0) + 1
        } catch (_: Exception) {}
    }
    @Synchronized fun nextId() = next++
    @Synchronized fun list(): List<Dl> = items.toList()
    @Synchronized fun get(id: Long) = items.firstOrNull { it.id == id }
    @Synchronized fun add(d: Dl) { items += d; changed() }
    @Synchronized fun remove(d: Dl) { items.remove(d); changed() }
    @Synchronized fun changed() {
        tick.value = tick.value + 1
        try {
            val a = JSONArray()
            items.forEach { a.put(it.toJson()) }
            f.writeText(a.toString())
        } catch (_: Exception) {}
    }
}
